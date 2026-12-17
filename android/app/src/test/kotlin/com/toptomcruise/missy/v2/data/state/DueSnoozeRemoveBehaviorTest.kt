package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.MutationSender
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 從提醒點進來的那一件待辦按稍後／移除：本機立刻收起、4 秒內復原不送、逾時才送一次、
 * 離線照樣收起可復原、雲端拒絕回來等重試或放棄、程序被關掉改動照送、換帳號不混帳。
 * 只走 MissyRepository／DraftEditor 的對外函式與 Vault／雲端的公開結果。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DueSnoozeRemoveBehaviorTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tempDirs = mutableListOf<java.io.File>()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var cloud: CloudApi
    private var failNextSend: ApiException? = null
    private lateinit var editor: DraftEditor
    private lateinit var sender: MutationSender
    private lateinit var repository: MissyRepository
    private val network = FakeNetwork()

    private val workspace = "ws_test"
    private val draftId = "draft_reference"
    private val todoId = "todo_reference"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        failNextSend = null
        vault = testVault(clock, taipei)
        api = FakeCloudApi().apply { revision = 1 }
        cloud = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                failNextSend?.let {
                    failNextSend = null
                    throw it
                }
                val receipt = api.sendMutation(mutation)
                mirrorTodoAction(mutation, receipt)
                return receipt
            }
        }
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val auth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        repository = buildRepository(vault, cloud, auth, workspace, editor)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDirs.forEach { it.deleteRecursively() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun `按稍後立刻從今天到期收起，4 秒內復原回到原本且什麼都不送`() = runBlocking {
        seed()
        val wakeAt = clock.nowMs() + 60 * 60_000
        assertEquals(listOf(todoId), repository.home().first().dueTodos.map { it.todoId })

        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = wakeAt)
        assertNotNull(id)
        val snoozed = vault.todo(todoId)!!
        assertEquals(TodoState.TODO_STATE_SNOOZED, snoozed.state)
        assertTrue(snoozed.hasSnoozedUntil())
        assertEquals(wakeAt, snoozed.snoozedUntil.toEpochMs())
        assertTrue("稍後沿用既有 4 秒復原窗", vault.legacyWrite(id!!)!!.notBefore == clock.nowMs() + UndoWindow.WINDOW_MS)
        assertTrue("今天到期清單立刻收起", repository.home().first().dueTodos.isEmpty())
        val due = repository.due(todoId).first()!!
        assertEquals(TodoState.TODO_STATE_SNOOZED, due.state)
        assertEquals(wakeAt, due.snoozedUntilMs)

        assertTrue(repository.undo(id))
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertFalse(vault.todo(todoId)!!.hasSnoozedUntil())
        assertTrue("4 秒內復原等於沒有痕跡", vault.legacyWrites().isEmpty())
        assertEquals(listOf(todoId), repository.home().first().dueTodos.map { it.todoId })
        assertEquals(0, sender.flush().sent)
        assertTrue(api.sentMutations.isEmpty())
    }

    @Test
    fun `按移除立刻從今天到期收起，4 秒內復原回到原本且什麼都不送`() = runBlocking {
        seed()
        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        assertNotNull(id)
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)
        assertTrue("今天到期清單立刻收起", repository.home().first().dueTodos.isEmpty())
        val due = repository.due(todoId).first()!!
        assertEquals(TodoState.TODO_STATE_DISMISSED, due.state)
        assertEquals("4 秒復原窗內還在等送出", MutationSyncState.WAITING, due.sync.state)

        assertTrue(repository.undo(id!!))
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(listOf(todoId), repository.home().first().dueTodos.map { it.todoId })
        assertTrue(api.sentMutations.isEmpty())
    }

    @Test
    fun `稍後與移除超過 4 秒才各送一次到雲端`() = runBlocking {
        seed()
        val snoozeId = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000)!!
        clock.now += UndoWindow.WINDOW_MS
        assertFalse("4 秒後不能再復原", repository.undo(snoozeId))
        assertEquals(1, sender.flush().sent)
        assertEquals(1, api.appliedIds.size)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(TodoState.TODO_STATE_SNOOZED, vault.todo(todoId)!!.state)

        seed(draftId = "draft_second", todoId = "todo_second")
        val removeId = repository.todoAction("todo_second", TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        clock.now += UndoWindow.WINDOW_MS
        assertFalse(repository.undo(removeId))
        assertEquals(1, sender.flush().sent)
        assertEquals(2, api.appliedIds.toSet().size)
        assertEquals(listOf(removeId), api.appliedIds.filter { it != snoozeId })
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo("todo_second")!!.state)
    }

    @Test
    fun `移除送出後回應遺失，重送同一個 id 雲端只生效一次`() = runBlocking {
        seed()
        var lose = true
        val lostCloud = object : CloudApi by cloud {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                val receipt = cloud.sendMutation(mutation)
                if (lose) {
                    lose = false
                    throw ApiException.network(IOException("回應在途中遺失"))
                }
                return receipt
            }
        }
        val lostSender = MutationSender(
            vault = vault,
            api = lostCloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        clock.now += UndoWindow.WINDOW_MS
        lostSender.flush()
        assertEquals("雲端已套用但回應遺失", listOf(id), api.appliedIds)
        assertNotNull("同一筆留在手機等同 id 重送", vault.legacyWrite(id))

        val retry = lostSender.flush()
        assertEquals(1, retry.sent)
        assertEquals("重送回同一個 id 只生效一次", listOf(id), api.appliedIds)
        assertEquals(1, api.sentMutations.map { it.clientMutationId }.distinct().size)
        assertEquals(listOf(id, id), api.sentMutations.map { it.clientMutationId })
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)
    }

    @Test
    fun `離線按下去照樣收起，送出前復原就什麼都不送，連上網才送`() = runBlocking {
        seed()
        network.setOnline(false)
        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)
        assertTrue("今天到期清單立刻收起", repository.home().first().dueTodos.isEmpty())
        assertTrue(repository.undo(id))
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue("復原的那一筆不會送", api.sentMutations.isEmpty())

        val snoozeId = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000)!!
        clock.now += UndoWindow.WINDOW_MS
        assertTrue("離線時不連網不送", api.sentMutations.isEmpty())
        network.setOnline(true)
        assertEquals(1, sender.flush().sent)
        assertEquals(listOf(snoozeId), api.appliedIds)
    }

    @Test
    fun `雲端版本衝突時移除被拒絕，卡片回來標沒送出，重試只生效一次`() = runBlocking {
        seed()
        // 別台已經把同一件改期限並推進到第 4 版；手機手上還是第 1 版。
        val original = api.draft!!
        val moved = original.todosList[0].toBuilder()
            .setRevision(4)
            .setDue(original.todosList[0].due.toBuilder().setDueDate("2026-12-20"))
            .build()
        api.draft = original.toBuilder().clearTodos().addTodos(moved).build()
        api.revision = 4
        api.conflictEveryThing = true

        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        clock.now += UndoWindow.WINDOW_MS
        sender.flush()

        val rejected = vault.legacyWrite(id)!!
        assertEquals(LegacyWriteStatus.REJECTED, rejected.status)
        assertEquals(MutationRejection.CODE_CONFLICT, rejected.lastError)
        val due = repository.due(todoId).first()!!
        assertEquals(MutationSyncState.REJECTED, due.sync.state)
        assertEquals(MutationRejection.VERSION_CONFLICT, due.sync.rejection)
        assertEquals(TodoState.TODO_STATE_DISMISSED, due.state)
        val home = repository.home().first()
        assertEquals("被拒絕要回到今天到期清單才有入口", listOf(todoId), home.dueTodos.map { it.todoId })
        assertTrue(home.dueTodos.single().notSent)

        api.conflictEveryThing = false
        val retried = repository.retryRejected(id)
        assertTrue(retried is RetryOutcome.Retried)
        assertNotNull("重試不沿用舊 id", vault.legacyWrite((retried as RetryOutcome.Retried).clientMutationId))
        sender.flush()
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)
        assertEquals("別台改的新期限不能被舊版蓋掉", "2026-12-20", vault.todo(todoId)!!.due.dueDate)
        assertEquals(1, api.appliedIds.size)
        assertTrue(repository.home().first().dueTodos.isEmpty())
    }

    @Test
    fun `雲端其他原因拒絕稍後，卡片回來標沒送出，放棄回到原本那一件`() = runBlocking {
        seed()
        failNextSend = ApiException("unexpected_4xx", 400, "其他拒絕")
        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000)!!
        clock.now += UndoWindow.WINDOW_MS
        sender.flush()

        val due = repository.due(todoId).first()!!
        assertEquals(MutationSyncState.REJECTED, due.sync.state)
        assertEquals(MutationRejection.OTHER, due.sync.rejection)
        assertEquals(TodoState.TODO_STATE_SNOOZED, due.state)
        val home = repository.home().first()
        assertEquals(listOf(todoId), home.dueTodos.map { it.todoId })
        assertTrue(home.dueTodos.single().notSent)

        assertTrue(repository.discardRejected(id))
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertFalse(vault.todo(todoId)!!.hasSnoozedUntil())
        assertTrue(vault.legacyWrites().isEmpty())
        // 放棄後背景補拉雲端版本，補完前清單可能短暫空著；等下一次快照回來再驗。
        val restored = repository.home().first { it.dueTodos.isNotEmpty() }.dueTodos.single()
        assertEquals(todoId, restored.todoId)
        assertFalse(restored.notSent)
        assertTrue(api.sentMutations.none { it.clientMutationId in api.appliedIds })
    }

    @Test
    fun `4 秒內程序被關掉，復原機會結束但改動照送，重開後狀態一致`() = runBlocking {
        seed()
        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)

        // 程序被關掉：畫面與 presenter 都沒了，只剩同一個本機資料庫與佇列；重開後是一個新的 editor／sender。
        val reopenedEditor = DraftEditor(vault, cloud, clock, schedule = {})
        val reopenedSender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> reopenedEditor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> reopenedEditor.onMutationRejected(mutation, revision) },
        )
        assertEquals(0, reopenedSender.flush().sent)
        clock.now += UndoWindow.WINDOW_MS
        assertFalse("復原機會已經結束", reopenedEditor.undo(id))
        assertEquals(1, reopenedSender.flush().sent)
        assertTrue(vault.legacyWrites().isEmpty())

        val reopenedAuth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val reopenedRepo = buildRepository(vault, cloud, reopenedAuth, workspace, reopenedEditor)
        val due = reopenedRepo.due(todoId).first()!!
        assertEquals(TodoState.TODO_STATE_DISMISSED, due.state)
        assertEquals(MutationSyncState.SYNCED, due.sync.state)
        assertTrue(reopenedRepo.home().first().dueTodos.isEmpty())
        assertEquals(1, api.appliedIds.size)
    }

    /** PR #55 審查 repro3：DraftEditor 資料層連點兩下移除／稍後只排一筆，4 秒復原後不送。 */
    @Test
    fun `DraftEditor連點兩下移除或稍後只排一筆，復原後不送`() = runBlocking {
        seed()
        val firstRemove = editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        val secondRemove = editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        val queuedAfterRemove = vault.legacyWritesForEntity(todoId).size
        val undoRemove = editor.undo(secondRemove ?: firstRemove)
        val stateAfterRemoveUndo = vault.todo(todoId)!!.state
        clock.now += UndoWindow.WINDOW_MS
        val flushedAfterRemove = sender.flush().sent
        assertTrue(
            "連點兩下移除再復原應只排 1 筆且回到 ADDED 不送（second=$secondRemove, queued=$queuedAfterRemove, undo=$undoRemove, state=$stateAfterRemoveUndo, flushed=$flushedAfterRemove）",
            secondRemove == null && queuedAfterRemove == 1 && undoRemove &&
                stateAfterRemoveUndo == TodoState.TODO_STATE_ADDED && flushedAfterRemove == 0,
        )

        val wakeAt = clock.nowMs() + 60_000
        val firstSnooze = editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = wakeAt)!!
        val secondSnooze = editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = wakeAt)
        val queuedAfterSnooze = vault.legacyWritesForEntity(todoId).size
        val undoSnooze = editor.undo(secondSnooze ?: firstSnooze)
        val stateAfterSnoozeUndo = vault.todo(todoId)!!.state
        clock.now += UndoWindow.WINDOW_MS
        val flushedAfterSnooze = sender.flush().sent
        assertTrue(
            "連點兩下稍後再復原應只排 1 筆且回到 ADDED 不送（second=$secondSnooze, queued=$queuedAfterSnooze, undo=$undoSnooze, state=$stateAfterSnoozeUndo, flushed=$flushedAfterSnooze）",
            secondSnooze == null && queuedAfterSnooze == 1 && undoSnooze &&
                stateAfterSnoozeUndo == TodoState.TODO_STATE_ADDED && flushedAfterSnooze == 0,
        )
    }

    @Test
    fun `換帳號不會把 A 的稍後或移除送到 B 帳號`() = runBlocking {
        seed()
        val id = repository.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!

        val vaultB = testVault(clock, taipei)
        val apiB = FakeCloudApi().apply { revision = 7 }
        val cloudB: CloudApi = apiB
        val editorB = DraftEditor(vaultB, cloudB, clock, schedule = {})
        val senderB = MutationSender(
            vault = vaultB,
            api = cloudB,
            clock = clock,
            onReceipt = { mutation, receipt -> editorB.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editorB.onMutationRejected(mutation, revision) },
        )
        val authB = AuthRepository(cloudB, FakeSession("ws_b"), { _, _ -> "id-b" }, "client-id")
        val repoB = buildRepository(vaultB, cloudB, authB, "ws_b", editorB)
        val draftB = Draft.newBuilder()
            .setWorkspaceId("ws_b")
            .setDraftId("draft_b")
            .setRecordingId("rec_b")
            .setRevision(1)
            .addTodos(todo(todoId = "todo_b", draftId = "draft_b", workspaceId = "ws_b"))
            .build()
        vaultB.saveDraft(draftB)
        apiB.draft = draftB

        clock.now += UndoWindow.WINDOW_MS
        // 切到 B 後背景工作送的是 B 自己的佇列：A 的那一筆還在 A 的手機資料庫裡，沒被送進 B 的雲端。
        senderB.flush()
        assertTrue("B 的雲端沒有收到 A 的動作", apiB.sentMutations.isEmpty())
        assertTrue("B 的佇列也沒有 A 的動作", vaultB.legacyWrites().isEmpty())
        assertEquals(listOf(id), vault.legacyWrites().map { it.clientMutationId })
        assertTrue("A 的雲端在使用者回到 A 之前也還沒收到", api.sentMutations.isEmpty())
        assertTrue(repoB.due("todo_b").first() != null)

        // 回到 A 才用 A 自己的帳號送出，且只送進 A 的雲端。
        assertEquals(1, sender.flush().sent)
        assertEquals(listOf(id), api.appliedIds)
        assertTrue(apiB.sentMutations.isEmpty())
        assertTrue(apiB.appliedIds.isEmpty())
    }

    // ---------------------------------------------------------------- 測試資料

    /** 假雲端套用待辦動作後，補拉拿到的草稿也要是新狀態（跟真雲端一樣）。 */
    private fun mirrorTodoAction(mutation: PendingMutation, receipt: Receipt) {
        if (mutation.kind != MutationRoute.TODO_ACTION || receipt.status != ReceiptStatus.RECEIPT_STATUS_APPLIED) return
        val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val current = api.draft ?: return
        val index = current.todosList.indexOfFirst { it.todoId == mutation.entityId }
        if (index < 0) return
        val before = current.getTodos(index)
        val after = when (action.kind) {
            TodoActionKind.TODO_ACTION_KIND_SNOOZE ->
                before.toBuilder().setState(TodoState.TODO_STATE_SNOOZED).setSnoozedUntil(action.snoozeUntil).build()
            TodoActionKind.TODO_ACTION_KIND_REMOVE ->
                before.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).clearSnoozedUntil().build()
            TodoActionKind.TODO_ACTION_KIND_COMPLETE ->
                before.toBuilder().setState(TodoState.TODO_STATE_DONE).clearSnoozedUntil().build()
            TodoActionKind.TODO_ACTION_KIND_ADD ->
                before.toBuilder().setState(TodoState.TODO_STATE_ADDED).clearSnoozedUntil().build()
            else -> before
        }
        api.draft = current.toBuilder().setTodos(index, after).build()
    }

    private fun seed(draftId: String = this.draftId, todoId: String = this.todoId): Draft {
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "客戶有興趣" })
            .addTodos(todo(todoId, draftId, workspace))
            .build()
        vault.saveDraft(draft)
        api.draft = draft
        return draft
    }

    private fun todo(todoId: String, draftId: String, workspaceId: String): TodoCard = todoCard {
        this.workspaceId = workspaceId
        this.todoId = todoId
        this.draftId = draftId
        text = "整理 POS 欄位對照表"
        state = TodoState.TODO_STATE_ADDED
        revision = 1
        due = todoDue {
            state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate = "2026-12-14"
        }
    }

    private fun buildRepository(
        vault: Vault,
        cloud: CloudApi,
        auth: AuthRepository,
        workspaceId: String,
        editor: DraftEditor,
    ): MissyRepository {
        val dir = TestDatabaseDirs.newDir("due-snooze-")
        tempDirs += dir
        return MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = cloud,
                uploader = SegmentUploader(cloud) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
        )
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
