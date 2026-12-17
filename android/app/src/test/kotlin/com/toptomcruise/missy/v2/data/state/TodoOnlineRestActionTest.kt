package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.Mutations
import com.toptomcruise.missy.v2.data.field
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.todoAction
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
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
 * 票 #108：待辦剩下的兩種動作——加入與改期限回覆——照 PR #93 的連網送出。
 * 只走 MissyRepository／DraftEditor 的對外函式與 Vault／假雲端的公開結果，不碰內部佇列表。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class TodoOnlineRestActionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tempDirs = mutableListOf<java.io.File>()
    private val network = FakeNetwork()
    private var todoChanges = 0

    private lateinit var vault: Vault
    private lateinit var cloud: RestCloud
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository

    private val workspace = "ws_test"
    private val draftId = "draft_rest"
    private val todoId = "todo_rest"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        todoChanges = 0
        vault = testVault(clock, taipei)
        vault.todosChangedListener = { todoChanges++ }
        cloud = RestCloud()
        editor = DraftEditor(vault, cloud, clock, schedule = {}, timezone = { taipei.id })
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        repository = buildRepository(vault, cloud, editor, workspace, draftId)
    }

    @After
    fun tearDown() {
        scope.cancel()
        tempDirs.forEach { it.deleteRecursively() }
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 加入待辦

    @Test
    fun `有網路加入待辦卡片立刻變已加入，4 秒內復原什麼都不送`() = runBlocking {
        seed(state = TodoState.TODO_STATE_SUGGESTED)

        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_ADD))

        // 畫面立刻是已加入；資料庫與佇列一個字都沒動。
        assertEquals(TodoState.TODO_STATE_ADDED, card().state)
        assertEquals("不先寫本機卡片", TodoState.TODO_STATE_SUGGESTED, vault.todo(todoId)!!.state)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())

        assertTrue(repository.undo(id))
        assertEquals(TodoState.TODO_STATE_SUGGESTED, card().state)
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineTodoActions())
        assertTrue(cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `4 秒後加入待辦送出一次，雲端收下才換本機版號，不進佇列`() = runBlocking {
        seed(state = TodoState.TODO_STATE_SUGGESTED)

        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_ADD))
        clock.now += UndoWindow.WINDOW_MS

        assertNull("沒有還要等的復原窗", repository.flushOnlineTodoActions())
        assertEquals(listOf(id), cloud.sentIds)
        assertEquals("同一個 client_mutation_id", id, cloud.attempts.single().clientMutationId)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertEquals("版號照雲端回執前進", 2L, vault.todo(todoId)!!.revision)
        assertTrue("提醒要重算（Vault 一換卡就通知）", todoChanges > 0)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, card().state)
    }

    // ---------------------------------------------------------------- 改期限回覆

    @Test
    fun `有網路回覆按下就進等待，4 秒後送出，雲端讀懂才換新期限`() = runBlocking {
        seed(state = TodoState.TODO_STATE_ADDED)

        val id = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        // 按下立刻是等待；期限還沒換，資料庫與佇列一個字都沒動。
        assertEquals(DueReplyState.Waiting("下週三"), repository.dueReplyState(todoId))
        assertEquals("2026-12-14", vault.todo(todoId)!!.due.dueDate)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
        assertTrue(cloud.sentIds.isEmpty())

        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineTodoActions())

        assertEquals(listOf(id), cloud.sentIds)
        val sent = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(cloud.attempts.single().bodyJson, it) }
            .build()
        assertEquals("送出的是使用者打的那句", "下週三", sent.replyText)
        assertEquals("期限回覆走出 due 欄位", "due", cloud.attempts.single().field)
        assertEquals("雲端讀成的新日期", "2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertEquals(
            TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY,
            vault.todo(todoId)!!.due.source,
        )
        assertEquals("卡片版號前進", 2L, vault.todo(todoId)!!.revision)
        assertEquals(DueReplyState.Settled("下週三", confirmed = true), repository.dueReplyState(todoId))
        assertTrue(vault.legacyWrites().isEmpty())
    }

    // ---------------------------------------------------------------- 沒網路

    @Test
    fun `沒網路時加入與回覆都按不下去，不進佇列也不動卡片`() = runBlocking {
        seed(state = TodoState.TODO_STATE_SUGGESTED)
        network.setOnline(false)

        assertNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_ADD))
        assertNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        assertEquals(TodoState.TODO_STATE_SUGGESTED, card().state)
        assertEquals("2026-12-14", vault.todo(todoId)!!.due.dueDate)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineTodoActions())
        assertTrue(cloud.sentIds.isEmpty())
    }

    // ---------------------------------------------------------------- 斷線、重試

    @Test
    fun `加入待辦斷線回到原本狀態，重試同一個 id 雲端只生效一次`() = runBlocking {
        seed(state = TodoState.TODO_STATE_SUGGESTED)
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_ADD))
        clock.now += UndoWindow.WINDOW_MS

        // 回應遺失：雲端已套用，手機只看到斷線。
        cloud.loseNextResponse = true
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(TodoState.TODO_STATE_SUGGESTED, card().state)
        val failed = card()
        assertEquals(MutationSyncState.REJECTED, failed.sync.state)
        // 加入被拒照原本的說明（再送一次會用你的內容、放棄就換成最新的），不是只給一顆重試圖示。
        assertFalse(failed.sync.onlineAction)
        assertTrue(vault.legacyWrites().isEmpty())

        assertTrue(repository.retryOnlineTodoNow(id))
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertEquals(MutationSyncState.SYNCED, card().sync.state)
    }

    @Test
    fun `回覆斷線回到原本期限，重試同一個 id 雲端只生效一次`() = runBlocking {
        seed(state = TodoState.TODO_STATE_ADDED)
        val id = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        clock.now += UndoWindow.WINDOW_MS

        cloud.loseNextResponse = true
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("畫面回到原本期限，不冒充已改好", "2026-12-14", vault.todo(todoId)!!.due.dueDate)
        assertEquals(
            DueReplyState.Rejected("下週三", MutationRejection.OTHER, id),
            repository.dueReplyState(todoId),
        )

        assertTrue(repository.retryOnlineTodoNow(id))
        assertEquals("同一個 id 重送", listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        assertEquals("回應遺失那一筆拿回來了", "2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertEquals(DueReplyState.Settled("下週三", confirmed = true), repository.dueReplyState(todoId))
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `回覆看不懂時原文留著，改字重送用新的一筆`() = runBlocking {
        seed(state = TodoState.TODO_STATE_ADDED)
        cloud.replyDue = { null }
        val id = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "看不出"),
        )
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()

        assertEquals("期限不變", "2026-12-14", vault.todo(todoId)!!.due.dueDate)
        assertEquals(
            DueReplyState.Rejected("看不出", MutationRejection.INVALID_INPUT, id),
            repository.dueReplyState(todoId),
        )

        cloud.replyDue = { "2026-12-23" }
        val next = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        assertTrue("改字重送是新的一筆", next != id)
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()

        assertEquals("2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertEquals(DueReplyState.Settled("下週三", confirmed = true), repository.dueReplyState(todoId))
    }

    @Test
    fun `回覆版本衝突先補拉再用新的 base 重送，別台那一版不被蓋掉`() = runBlocking {
        seed(state = TodoState.TODO_STATE_ADDED)
        // 別台先改了期限（版號 2）：手機手上的第 1 版送出去一定衝突。
        cloud.advanceDue("2026-12-20")
        val id = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()

        // 被拒：回到雲端最新內容（別台那一版），原文與原因留著。
        assertEquals("2026-12-20", vault.todo(todoId)!!.due.dueDate)
        assertEquals(2L, vault.todo(todoId)!!.revision)
        val rejected = repository.dueReplyState(todoId)
        assertTrue("被拒要給原文與原因：$rejected", rejected is DueReplyState.Rejected)
        rejected as DueReplyState.Rejected
        assertEquals(MutationRejection.VERSION_CONFLICT, rejected.rejection)
        assertEquals("下週三", rejected.text)

        // 重試同一句：新的 id、新的 base，雲端收下。
        assertTrue(repository.retryOnlineTodoNow(rejected.clientMutationId))
        assertTrue("重試不拿同一個 id 撞同一張拒絕回執", cloud.sentIds.last() != rejected.clientMutationId)
        assertEquals("衝突那一次沒有套用，重試才生效", listOf(cloud.sentIds.last()), cloud.appliedIds)
        assertEquals("2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertEquals(3L, vault.todo(todoId)!!.revision)
        assertEquals(DueReplyState.Settled("下週三", confirmed = true), repository.dueReplyState(todoId))
        assertTrue(vault.legacyWrites().isEmpty())
    }

    // ---------------------------------------------------------------- 背景補拉剛好拉到舊期限

    @Test
    fun `回覆送出中背景補拉拿到舊期限，畫面以動作為準，回覆後才換雲端內容`() = runBlocking {
        seed(state = TodoState.TODO_STATE_ADDED)
        val id = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineTodoActions() }
        waitUntil { editor.onlineTodoAction(todoId)?.phase == OnlineTodoPhase.SENDING }

        // 送出中的這一張：背景補拉拿到的是雲端套用前的舊期限，畫面還是以動作為準。
        repository.refreshDraft(draftId)
        val during = repository.due(todoId).first()!!
        assertEquals("畫面仍以送出中的動作為準", "2026-12-14", during.dueDate)
        assertEquals(MutationSyncState.WAITING, during.sync.state)
        assertEquals(DueReplyState.Waiting("下週三"), repository.dueReplyState(todoId))

        cloud.gate?.complete(Unit)
        job.await()
        val after = repository.due(todoId).first()!!
        assertEquals("回覆後換成雲端內容", "2026-12-23", after.dueDate)
        assertEquals(2L, after.revision)
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ---------------------------------------------------------------- 升級前的舊列

    @Test
    fun `升級前留在佇列的加入與回覆舊列照舊送完`() = runBlocking {
        seed(state = TodoState.TODO_STATE_SUGGESTED)
        // 升級前留在資料庫裡的舊筆；正式程式沒有新增入口，只有測試會直接寫這一張表（票 #112）。
        val add = legacyTodo(TodoActionKind.TODO_ACTION_KIND_ADD)
        val reply = legacyTodo(TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三")
        assertEquals(2, vault.legacyWrites().count { it.status == LegacyWriteStatus.PENDING })
        clock.now += UndoWindow.WINDOW_MS

        val flushed = sender.drain()
        assertEquals(2, flushed.sent)
        assertEquals(setOf(add, reply), cloud.appliedIds.toSet())
        assertTrue("舊筆送完就離開佇列", vault.legacyWrites().isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertEquals("2026-12-23", vault.todo(todoId)!!.due.dueDate)
    }

    // ---------------------------------------------------------------- 退修

    /**
     * 票 #108 退修（第 2 條）：升級前佇列裡「看不懂」的舊回覆列，被升級後的連網回覆
     * 成功取代時要一起收掉。不然 dueReplyState 收完連網那一筆又撈到舊列，畫面永遠停在
     * 「看不出是哪一天」，只留放棄那一條路。
     */
    @Test
    fun `升級前看不懂的舊回覆被新的連網回覆取代後_不能再顯示舊的拒絕`() = runBlocking {
        seed(state = TodoState.TODO_STATE_ADDED)
        cloud.replyDue = { null }
        legacyTodo(TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "再看看")
        sender.drain()
        assertTrue(
            "前置：升級前的舊列停在看不懂",
            repository.dueReplyState(todoId) is DueReplyState.Rejected,
        )

        // 升級後改成「下週三」：雲端讀懂並換新期限。
        cloud.replyDue = { "2026-12-23" }
        requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"))
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()
        sender.drain()

        assertEquals("雲端已讀懂新的一句", "2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertEquals(
            "新回覆成功後不能再顯示升級前那句的拒絕",
            DueReplyState.Settled("下週三", confirmed = true),
            repository.dueReplyState(todoId),
        )
        assertTrue("被取代的舊列要一起收掉", vault.legacyWritesForEntity(todoId).isEmpty())
    }

    /**
     * 票 #108 退修（第 3 條）：回覆被拒停著時按「加入待辦」，4 秒內復原只退回加入那一步；
     * 之前打的字與那一筆拒絕都要還在（common.md「連續做好幾個動作再復原」）。
     */
    @Test
    fun `回覆被拒停著時按加入再復原_原文與拒絕都還在`() = runBlocking {
        seed(state = TodoState.TODO_STATE_SUGGESTED)
        cloud.replyDue = { null }
        val reply = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "再看看"),
        )
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()
        val rejected = repository.dueReplyState(todoId)
        assertEquals(DueReplyState.Rejected("再看看", MutationRejection.INVALID_INPUT, reply), rejected)
        assertTrue("前置：被拒的那一筆停著", repository.hasOnlineTodoAction(reply))

        val add = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_ADD))
        assertTrue("加入在 4 秒內可以復原", repository.undo(add))

        assertEquals("復原只退回加入那一步，被打的字與拒絕要還在", rejected, repository.dueReplyState(todoId))
        assertTrue("被拒的那一筆還在，可以重試或放棄", repository.hasOnlineTodoAction(reply))
    }

    /** 單件頁看到的這一張（displayTodo）：畫面狀態與同步狀態都在這裡，不另開草稿頁的補拉。 */
    private suspend fun card(): DueUi = requireNotNull(repository.due(todoId).first())

    private fun waitUntil(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    /** 升級前那一筆待辦動作：帶著當時的卡片快照，送出的版本照快照。 */
    private fun legacyTodo(kind: TodoActionKind, replyText: String = ""): String {
        val todo = requireNotNull(vault.todo(todoId))
        val clientId = "cm_legacy_${todoId}_${kind.name}"
        val body = Mutations.todoAction(
            Mutations.ref(workspace, clientId, todoId, todo.revision),
            kind,
            snoozeUntilEpochMs = null,
            replyText = replyText,
            removalReason = null,
        )
        vault.seedLegacyWrite(
            PendingMutation(clientId, todoId, MutationRoute.TODO_ACTION, ProtoJson.write(body)),
            preImageJson = ProtoJson.write(todo),
            // 舊列記的是它改哪個伺服器欄位：回覆走 due，其餘狀態動作走 state。
            field = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) "due" else "state",
        )
        return clientId
    }

    private fun seed(state: TodoState) {
        val todo = todoCard {
            workspaceId = this@TodoOnlineRestActionTest.workspace
            todoId = this@TodoOnlineRestActionTest.todoId
            draftId = this@TodoOnlineRestActionTest.draftId
            text = "整理 POS 欄位對照表"
            this.state = state
            revision = 1
            due = todoDue {
                this.state = TodoDueState.TODO_DUE_STATE_PENDING
                source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                dueDate = "2026-12-14"
            }
        }
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "客戶有興趣" })
            .addTodos(todo)
            .build()
        vault.saveDraft(draft)
        cloud.draft = draft
        cloud.revisions[todo.todoId] = 1
    }

    private fun buildRepository(
        vault: Vault,
        cloud: CloudApi,
        editor: DraftEditor,
        workspaceId: String,
        draftId: String,
    ): MissyRepository {
        val dir = TestDatabaseDirs.newDir("todo-online-rest-")
        tempDirs += dir
        val auth = AuthRepository(cloud, FakeSession(workspaceId), { _, _ -> "id-token" }, "client-id")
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

    /**
     * 假雲端：待辦動作有版本鎖、同一個 client_mutation_id 回同一張回執（只生效一次），
     * 加入與回覆都照真雲端的語義套進草稿（回覆由 [replyDue] 讀成日期，讀不懂回 4xx）。
     */
    private class RestCloud : CloudApi by com.toptomcruise.missy.v2.data.FakeCloudApi() {
        var draft: Draft? = null
        val revisions = mutableMapOf<String, Long>()
        val receipts = mutableMapOf<String, Receipt>()
        val sentIds = mutableListOf<String>()
        val appliedIds = mutableListOf<String>()
        val attempts = mutableListOf<PendingMutation>()
        var gate: CompletableDeferred<Unit>? = null
        var loseNextResponse = false

        /** 回覆文字讀成的日期；回 null 代表讀不懂（4xx，不改期限）。 */
        var replyDue: (String) -> String? = { "2026-12-23" }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            attempts += mutation
            sentIds += mutation.clientMutationId
            gate?.await()
            receipts[mutation.clientMutationId]?.let {
                if (loseNextResponse) {
                    loseNextResponse = false
                    throw ApiException.network(IOException("回應遺失"))
                }
                return it
            }
            val revision = revisions[mutation.entityId] ?: mutation.baseRevision
            if (mutation.baseRevision != revision) {
                val conflict = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, revision)
                receipts[mutation.clientMutationId] = conflict
                return conflict
            }
            val current = draft ?: error("沒有設定草稿")
            val index = current.todosList.indexOfFirst { it.todoId == mutation.entityId }
            val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
                .also { ProtoJson.parseInto(mutation.bodyJson, it) }
                .build()
            val before = current.getTodos(index)
            val after = when (action.kind) {
                TodoActionKind.TODO_ACTION_KIND_ADD ->
                    before.toBuilder().setState(TodoState.TODO_STATE_ADDED)
                TodoActionKind.TODO_ACTION_KIND_REPLY -> {
                    val date = replyDue(action.replyText)
                        ?: throw ApiException("bad_request", 400, "看不出回覆裡的期限")
                    before.toBuilder().setDue(
                        before.due.toBuilder()
                            .setState(TodoDueState.TODO_DUE_STATE_FIXED)
                            .setSource(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
                            .setDueDate(date),
                    )
                }
                else -> before.toBuilder()
            }.setRevision(revision + 1).build()
            revisions[mutation.entityId] = revision + 1
            draft = current.toBuilder().setTodos(index, after).build()
            appliedIds += mutation.clientMutationId
            val applied = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, revision + 1)
            receipts[mutation.clientMutationId] = applied
            if (loseNextResponse) {
                loseNextResponse = false
                throw ApiException.network(IOException("回應在網路途中遺失"))
            }
            return applied
        }

        override suspend fun getDraft(draftId: String): Draft = draft ?: error("沒有設定草稿")

        /** 別台先改了期限：版號前進一版，手機手上的舊版送出去一定衝突。 */
        fun advanceDue(date: String, state: TodoState = TodoState.TODO_STATE_ADDED) {
            val current = draft ?: return
            val index = current.todosList.indexOfFirst { it.todoId in revisions.keys }
            if (index < 0) return
            val todo = current.getTodos(index)
            val revision = (revisions[todo.todoId] ?: todo.revision) + 1
            revisions[todo.todoId] = revision
            draft = current.toBuilder().setTodos(
                index,
                todo.toBuilder()
                    .setState(state)
                    .setDue(todo.due.toBuilder().setDueDate(date))
                    .setRevision(revision)
                    .build(),
            ).build()
        }

        private fun receipt(mutation: PendingMutation, status: ReceiptStatus, revision: Long): Receipt =
            Receipt.newBuilder().apply {
                workspaceId = mutation.entityId
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = mutation.entityId
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                this.status = status
                this.revision = revision
            }.build()
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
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
}
