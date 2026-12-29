package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.seedLegacyWrite
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.Mutations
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
import com.toptomcruise.missy.v2.data.FakeCloudApi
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
import kotlinx.coroutines.launch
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
 * 票 #87：待辦的完成、稍後、移除改成連網送出。
 * 只走 MissyRepository／DraftEditor 的對外函式與 Vault／假雲端的公開結果，不碰內部佇列表。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class TodoOnlineActionTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val tempDirs = mutableListOf<java.io.File>()
    private val network = FakeNetwork()
    private var todoChanges = 0

    private lateinit var vault: Vault
    private lateinit var cloud: OnlineCloud
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository

    private val workspace = "ws_test"
    private val draftId = "draft_online"
    private val todoId = "todo_online"
    private val otherTodoId = "todo_other"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        todoChanges = 0
        vault = testVault(clock, taipei)
        // 提醒重算的唯一訊號：待辦一寫進 Vault 就通知（正式路徑接到 AccountData）。
        vault.todosChangedListener = { todoChanges++ }
        cloud = OnlineCloud()
        editor = DraftEditor(vault, cloud, clock, schedule = {})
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

    // ------------------------------------------------------------ 行為 1

    @Test
    fun `有網路按完成卡片立刻是完成，4 秒內復原什麼都不送也不進佇列`() = runBlocking {
        seed()
        assertEquals(TodoState.TODO_STATE_ADDED, repository.due(todoId).first()!!.state)

        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        // 畫面：卡片就是完成；資料庫：一個字都沒動；佇列：沒有這一筆。
        assertEquals(TodoState.TODO_STATE_DONE, repository.due(todoId).first()!!.state)
        assertEquals("不先寫本機卡片", TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
        assertEquals("首頁今天到期立刻收起", emptyList<String>(), repository.home().first().dueTodos.map { it.todoId })

        assertTrue(repository.undo(id))
        assertEquals(TodoState.TODO_STATE_ADDED, repository.due(todoId).first()!!.state)
        // 過了 4 秒也不會送：復原等於沒有按過。
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineTodoActions())
        assertTrue(cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `稍後與移除在 4 秒內也什麼都不送，復原後卡片回到原本狀態`() = runBlocking {
        seed()
        val wakeAt = clock.nowMs() + 60 * 60_000
        val snooze = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = wakeAt),
        )
        val due = repository.due(todoId).first()!!
        assertEquals("已加入的稍後仍是已加入", TodoState.TODO_STATE_ADDED, due.state)
        assertEquals(wakeAt, due.snoozedUntilMs)
        assertTrue(repository.undo(snooze))
        assertEquals(TodoState.TODO_STATE_ADDED, repository.due(todoId).first()!!.state)

        val remove = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE))
        assertEquals(TodoState.TODO_STATE_DISMISSED, repository.due(todoId).first()!!.state)
        assertTrue(repository.undo(remove))
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineTodoActions())
        assertTrue(cloud.sentIds.isEmpty())
    }

    // ------------------------------------------------------------ 4 秒到時 App 自己送（票 #98）

    @Test
    fun `4 秒到時沒網路也在 App 內試送：回原狀態留重試，連回網路不自己補送`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        cloud.offline = true
        network.setOnline(false)
        clock.now += UndoWindow.WINDOW_MS
        // 這裡不呼叫任何 flush：系統排程要有網路才醒，斷網時只剩 App 自己試。
        waitUntil(15_000) { runBlocking { repository.due(todoId).first()!!.sync.state } == MutationSyncState.REJECTED }
        assertEquals(TodoState.TODO_STATE_ADDED, repository.due(todoId).first()!!.state)
        // 連回網路、背景工作這時才醒：不補送。
        cloud.offline = false
        network.setOnline(true)
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id), cloud.sentIds)
        // 按重試才送，同一個 id。
        assertTrue(repository.retryOnlineTodoNow(id))
        assertEquals(listOf(id, id), cloud.sentIds)
    }

    @Test
    fun `4 秒到時 App 自己送出，背景工作同時到期也只送一次`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        cloud.gate = CompletableDeferred()
        clock.now += UndoWindow.WINDOW_MS
        waitUntil(15_000) { cloud.sentIds.isNotEmpty() }
        // App 內那一筆還卡在半路，背景工作醒來。
        val background = CoroutineScope(Dispatchers.Default).async { repository.flushOnlineTodoActions() }
        Thread.sleep(200)
        cloud.gate!!.complete(Unit)
        background.await()
        waitUntil { vault.todo(todoId)!!.state == TodoState.TODO_STATE_DONE }
        assertEquals(listOf(id), cloud.sentIds)
    }

    // ------------------------------------------------------------ 行為 2（成功）

    @Test
    fun `4 秒後送出成功，卡片換成雲端版號、提醒重算、佇列不起變化`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        clock.now += UndoWindow.WINDOW_MS

        val flush = repository.flushOnlineTodoActions()
        assertNull("沒有還要等的復原窗", flush)
        assertEquals(listOf(id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals("雲端送出的就是同一筆 client_mutation_id", id, cloud.attempts.single().clientMutationId)
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(todoId)!!.state)
        assertEquals("版號照雲端回執前進", 2L, vault.todo(todoId)!!.revision)
        assertTrue("提醒要重算（Vault 一換卡就通知）", todoChanges > 0)
        val due = repository.due(todoId).first()!!
        assertEquals(TodoState.TODO_STATE_DONE, due.state)
        assertEquals(MutationSyncState.SYNCED, due.sync.state)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(emptyList<String>(), repository.home().first().dueTodos.map { it.todoId })
    }

    // ------------------------------------------------------------ 行為 2（失敗與重試）

    @Test
    fun `斷線送出回到原狀態留重試，重試同一個 id 雲端只生效一次`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE))
        clock.now += UndoWindow.WINDOW_MS

        // 回應遺失：雲端已套用，手機只看到斷線。
        cloud.loseNextResponse = true
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id), cloud.appliedIds)
        assertEquals(TodoState.TODO_STATE_ADDED, repository.due(todoId).first()!!.state)
        val failed = repository.due(todoId).first()!!
        assertEquals(MutationSyncState.REJECTED, failed.sync.state)
        assertTrue("卡上只給重試圖示", failed.sync.onlineAction)

        // 重試用同一個 id：雲端只生效一次，卡片最後是移除。
        assertTrue(repository.retryOnlineTodoNow(id))
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        val done = repository.due(todoId).first()!!
        assertEquals(TodoState.TODO_STATE_DISMISSED, done.state)
        assertEquals(MutationSyncState.SYNCED, done.sync.state)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `被拒回到原狀態並以雲端最新內容為準，重試同一個 id 不會蓋掉雲端內容`() = runBlocking {
        seed()
        // 別台先改了同一件（文字），手機手上還是第 1 版：送出會被判衝突。
        cloud.advanceExternally(newText = "別台改過的文字")
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()

        val rejected = repository.due(todoId).first()!!
        assertEquals("被拒要先回到原本狀態", TodoState.TODO_STATE_ADDED, rejected.state)
        assertEquals(MutationSyncState.REJECTED, rejected.sync.state)
        assertEquals(MutationRejection.VERSION_CONFLICT, rejected.sync.rejection)
        assertTrue(rejected.sync.onlineAction)
        assertEquals("回原狀態後以雲端最新內容為準", "別台改過的文字", rejected.text)
        assertEquals("補拉後的版號", 2L, rejected.revision)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())

        // 重試用同一個 id；雲端把同一張拒絕回執存起來了，所以這次不會生效，也不再留重試圖示。
        assertFalse(repository.retryOnlineTodoNow(id))
        assertEquals("同一個 id 重送", listOf(id, id), cloud.sentIds)
        val settled = repository.due(todoId).first()!!
        assertEquals(TodoState.TODO_STATE_ADDED, settled.state)
        assertEquals(MutationSyncState.SYNCED, settled.sync.state)
        assertEquals(2L, vault.todo(todoId)!!.revision)
        assertEquals("別台改的文字不能被舊版蓋掉", "別台改過的文字", vault.todo(todoId)!!.text)
    }

    /**
     * 票 #164：同一個 client_mutation_id 在雲端還在處理時，手機不能把它當成被拒絕，
     * 也不能換一個 id 重送（那會白白多做一次）。等雲端說的時間，用同一個 id 再送。
     */
    @Test
    fun `雲端說還在處理時不是被拒絕：時間到自動用同一個 id 再送，卡片維持送出中`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        clock.now += UndoWindow.WINDOW_MS
        cloud.busyOnceMs = 3_000L

        repository.flushOnlineTodoActions()

        // 卡片照使用者的動作（完成），而且還說「送出中」——不是被拒絕。
        val waiting = repository.due(todoId).first()!!
        assertEquals(MutationSyncState.WAITING, waiting.sync.state)
        assertEquals(TodoState.TODO_STATE_DONE, waiting.state)
        val action = requireNotNull(editor.onlineTodoAction(todoId))
        assertEquals(OnlineTodoPhase.WAITING_RETRY, action.phase)
        // 還在處理不是被拒絕：不該留下拒絕原因。
        assertNull(action.rejection)
        assertEquals(3_000L, action.notBefore - clock.nowMs())
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
        // 資料庫從頭到尾沒被改過（連網送出成功才寫）。
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)!!.state)

        // 時間還沒到：不打雲端。
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id), cloud.sentIds)

        // 時間到了：同一個 id 再送，雲端這次收下。
        clock.now += 3_000
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals("同一個 id 只生效一次", listOf(id), cloud.appliedIds)
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(todoId)!!.state)
        assertEquals(MutationSyncState.SYNCED, repository.due(todoId).first()!!.sync.state)
    }

    @Test
    fun `改期限回覆遇到還在處理：按鈕不變被拒絕，打的字留著，時間到用同一個 id 再送`() = runBlocking {
        seed()
        val id = requireNotNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週三"),
        )
        clock.now += UndoWindow.WINDOW_MS
        cloud.busyOnceMs = 2_000L

        repository.flushOnlineTodoActions()

        // 打的字還在、畫面是等待（不是被拒絕那顆重試）。
        assertEquals(DueReplyState.Waiting("下週三"), repository.dueReplyState(todoId))
        val waiting = repository.due(todoId).first()!!
        assertEquals(MutationSyncState.WAITING, waiting.sync.state)
        assertEquals(OnlineTodoPhase.WAITING_RETRY, editor.onlineTodoAction(todoId)?.phase)

        // 時間到了用同一個 id 再送；雲端收下後才是真的送出。
        clock.now += 2_000
        repository.flushOnlineTodoActions()
        assertEquals(listOf(id, id), cloud.sentIds)
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 行為 3

    @Test
    fun `送出中卡片顯示送出中，同一張不能再排第二個動作，其他卡照常`() = runBlocking {
        seed(secondTodo = true)
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()

        val job = async(Dispatchers.IO) { repository.flushOnlineTodoActions() }
        waitUntil { editor.onlineTodoAction(todoId)?.phase == OnlineTodoPhase.SENDING }
        val sending = repository.due(todoId).first()!!
        assertEquals(MutationSyncState.WAITING, sending.sync.state)
        assertTrue(sending.sync.onlineAction)
        assertEquals(TodoState.TODO_STATE_DONE, sending.state)

        assertNull(
            "送出中不能再排第二個動作",
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE),
        )
        // 其他卡照常：另一張可以移除，4 秒後真的送出去。
        val other = requireNotNull(repository.todoActionOnline(otherTodoId, TodoActionKind.TODO_ACTION_KIND_REMOVE))

        cloud.gate?.complete(Unit)
        job.await()
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(todoId)!!.state)
        assertEquals(listOf(id), cloud.sentIds.filter { it == id })

        // 第一張送完，第二張的 4 秒也到了：其他卡照樣自己送出去。
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()
        assertTrue(cloud.appliedIds.contains(other))
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(otherTodoId)!!.state)
    }

    // ------------------------------------------------------------ 行為 4

    @Test
    fun `沒網路按不下去，不進佇列也不動卡片`() = runBlocking {
        seed()
        network.setOnline(false)
        assertNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        assertNull(
            repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000),
        )
        assertNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE))
        assertEquals(TodoState.TODO_STATE_ADDED, repository.due(todoId).first()!!.state)
        assertTrue(vault.legacyWrites().isEmpty())
        clock.now += UndoWindow.WINDOW_MS
        assertNull(repository.flushOnlineTodoActions())
        assertTrue(cloud.sentIds.isEmpty())
    }

    // ------------------------------------------------------------ 行為 5

    @Test
    fun `4 秒內 App 被關，這次動作不算數，重開也不送`() = runBlocking {
        seed()
        requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        // 4 秒窗內被關：重開是同一個資料庫、全新的編輯器與資料入口，記憶體裡的動作都沒了。
        val reopened = reopen()
        assertEquals(TodoState.TODO_STATE_ADDED, reopened.due(todoId).first()!!.state)
        clock.now += UndoWindow.WINDOW_MS
        assertNull(reopened.flushOnlineTodoActions())
        assertTrue(cloud.sentIds.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `送出中 App 被關，重開後卡片以雲端的狀態為準，不會只做一半`() = runBlocking {
        seed()
        cloud.gate = CompletableDeferred()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE))
        clock.now += UndoWindow.WINDOW_MS
        // 雲端套用完了、回應還沒回來，這個程序被關掉。
        cloud.dropResponseFor = id
        val job = async(Dispatchers.IO) { runCatching { repository.flushOnlineTodoActions() } }
        waitUntil { editor.onlineTodoAction(todoId)?.phase == OnlineTodoPhase.SENDING }
        cloud.gate?.complete(Unit)
        job.await()
        assertTrue(cloud.appliedIds.contains(id))
        // 等同程序被殺：新的編輯器只看資料庫；待補拉記號讓開稿時再補一次。
        val reopened = reopen()
        assertEquals("本機沒有留下半套狀態", TodoState.TODO_STATE_ADDED, reopened.due(todoId).first()!!.state)
        reopened.refreshDraft(draftId)
        assertEquals("重開後卡片是雲端的狀態", TodoState.TODO_STATE_DISMISSED, reopened.due(todoId).first()!!.state)
        job.cancel()
    }

    // ------------------------------------------------------------ 背景補拉碰到送出中

    @Test
    fun `背景補拉剛好碰到送出中，卡片以動作為準，回覆後換成雲端內容`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineTodoActions() }
        waitUntil { editor.onlineTodoAction(todoId)?.phase == OnlineTodoPhase.SENDING }

        // 同時背景補拉：雲端這一刻還是原本狀態，但畫面上那張卡要以使用者的動作為準。
        // 補拉拿到的是同一版（雲端還沒套用這一個動作），文字換了但版號不動：不算衝突。
        cloud.advanceExternally(newText = "補拉回來的新文字", newState = TodoState.TODO_STATE_ADDED, bumpRevision = false)
        repository.refreshDraft(draftId)
        val during = repository.due(todoId).first()!!
        assertEquals("送出中的卡以畫面上的動作為準", TodoState.TODO_STATE_DONE, during.state)
        assertEquals(MutationSyncState.WAITING, during.sync.state)

        cloud.gate?.complete(Unit)
        job.await()
        val after = repository.due(todoId).first()!!
        assertEquals("回覆後換成雲端內容", "補拉回來的新文字", after.text)
        assertEquals(TodoState.TODO_STATE_DONE, after.state)
        assertEquals(2L, after.revision)
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 換帳號

    @Test
    fun `做到一半換帳號，回覆晚到不寫進新帳號`() = runBlocking {
        seed()
        val id = requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        clock.now += UndoWindow.WINDOW_MS
        cloud.gate = CompletableDeferred()
        val job = async(Dispatchers.IO) { repository.flushOnlineTodoActions() }
        waitUntil { editor.onlineTodoAction(todoId)?.phase == OnlineTodoPhase.SENDING }

        // 另一組帳號：自己的資料庫、自己的資料入口與雲端。
        val vaultB = testVault(clock, taipei)
        val apiB = OnlineCloud()
        val editorB = DraftEditor(vaultB, apiB, clock, schedule = {})
        val repositoryB = buildRepository(vaultB, apiB, editorB, "ws_b", "draft_b")
        apiB.seed(listOf(todo("todo_b", "draft_b", "ws_b", "乙的待辦")), "ws_b", "draft_b")
        vaultB.saveDraft(apiB.draft!!)

        cloud.gate?.complete(Unit)
        job.await()
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(todoId)!!.state)
        // 新帳號什麼都沒變、也沒收到舊帳號的回覆。
        assertEquals(TodoState.TODO_STATE_ADDED, vaultB.todo("todo_b")!!.state)
        assertEquals(MutationSyncState.SYNCED, repositoryB.due("todo_b").first()!!.sync.state)
        assertTrue(apiB.sentIds.isEmpty())
        assertEquals(listOf(id), cloud.appliedIds)
    }

    // ------------------------------------------------------------ 行為 6（升級前的舊筆）

    @Test
    fun `升級前留在佇列的完成稍後移除照舊送完`() = runBlocking {
        seed(secondTodo = true, thirdTodo = true)
        // 升級前留在資料庫裡的舊筆；正式程式沒有新增入口，只有測試會直接寫這一張表（票 #112）。
        val complete = legacyTodo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        val remove = legacyTodo(otherTodoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
        val snooze = legacyTodo("todo_snooze", TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.nowMs() + 60_000)
        assertEquals(3, vault.legacyWrites().count { it.status == LegacyWriteStatus.PENDING })
        clock.now += UndoWindow.WINDOW_MS

        val flushed = sender.drain()
        assertEquals(3, flushed.sent)
        assertEquals(setOf(complete, remove, snooze), cloud.appliedIds.toSet())
        assertTrue("舊筆送完就離開佇列", vault.legacyWrites().isEmpty())
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(todoId)!!.state)
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(otherTodoId)!!.state)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_snooze")!!.state)
        assertTrue(vault.todo("todo_snooze")!!.hasSnoozedUntil())
    }

    /** 升級前那一筆待辦動作：帶著當時的卡片快照，送出的版本照快照。 */
    private fun legacyTodo(id: String, kind: TodoActionKind, snoozeUntilMs: Long? = null, replyText: String = ""): String {
        val todo = requireNotNull(vault.todo(id))
        val clientId = "cm_legacy_${id}_${kind.name}"
        val body = Mutations.todoAction(
            Mutations.ref(workspace, clientId, id, todo.revision),
            kind,
            snoozeUntilEpochMs = snoozeUntilMs,
            replyText = replyText,
            removalReason = null,
        )
        vault.seedLegacyWrite(
            PendingMutation(clientId, id, MutationRoute.TODO_ACTION, ProtoJson.write(body)),
            preImageJson = ProtoJson.write(todo),
            field = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) "due" else "state",
        )
        return clientId
    }

    // ------------------------------------------------------------ 測試資料

    @Test
    fun reviewCatalogRename() = runBlocking {
        seed()
        val deal = com.toptomcruise.missy.v2.Deal.newBuilder()
            .setWorkspaceId(workspace).setDealId("deal_a").setBrandId("brand_a")
            .setShortName("雙北加盟").setRevision(1).build()
        vault.saveDeal(deal)
        val action = com.toptomcruise.missy.v2.DraftAutoAction.newBuilder()
            .setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_DEAL)
            .setState(com.toptomcruise.missy.v2.DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
            .setDraftId(draftId).setDealId(deal.dealId).setItemId(deal.brandId).setText(deal.shortName)
        vault.saveDraft(vault.draft(draftId).toBuilder().setAutoActionsEnabled(true)
            .setBrandId(deal.brandId).setDealId(deal.dealId).setDealShortName(deal.shortName)
            .addAutoActions(action).build())
        vault.saveDeal(deal.toBuilder().setShortName("台北加盟").setRevision(2).build())
        val ui = repository.draft(draftId).first()!!
        assertEquals("台北加盟", ui.draft.dealShortName)
        assertEquals("台北加盟", ui.autoActions.single().text)
    }

    @Test
    fun reviewUnavailableDeal() = runBlocking {
        seed()
        val failed = object : CloudApi by cloud {
            override suspend fun dealSnapshot(dealId: String): com.toptomcruise.missy.v2.DealSnapshot =
                throw ApiException.network(IOException("逾時"))
        }
        val repo = buildRepository(vault, failed, editor, workspace, draftId)
        val notices = mutableListOf<String>()
        val controller = com.toptomcruise.missy.v2.ui.DraftAutoActionsController(
            { repo }, { true }, { block -> launch { block() } }, {}, { notices += it })
        controller.renameDeal(draftId, "deal_new", "台北加盟")
        kotlinx.coroutines.yield()
        assertFalse(controller.busy)
        assertTrue(notices.isNotEmpty())
    }

    @Test
    fun reviewCatalogBrandRename() = runBlocking {
        seed()
        val action = com.toptomcruise.missy.v2.DraftAutoAction.newBuilder()
            .setKind(com.toptomcruise.missy.v2.DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND)
            .setState(com.toptomcruise.missy.v2.DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
            .setDraftId(draftId).setItemId("brand_a").setText("星河咖啡")
        vault.saveDraft(vault.draft(draftId).toBuilder().setAutoActionsEnabled(true)
            .setBrandId("brand_a").setBrandDisplayName("星河咖啡").addAutoActions(action).build())
        vault.applyBrandRenameLocally("brand_a", "星河精品咖啡")
        val ui = repository.draft(draftId).first()!!
        assertEquals("星河精品咖啡", ui.draft.brandDisplayName)
        assertEquals("星河精品咖啡", ui.autoActions.single().text)
    }

    @Test
    @org.junit.Ignore("票 #555：回應交錯的少見情況，另一張票處理")
    fun reviewLateSnapshotAfterUndo() = runBlocking {
        seed()
        val deal = com.toptomcruise.missy.v2.Deal.newBuilder().setWorkspaceId(workspace)
            .setDealId("deal_auto").setBrandId("brand_auto").setShortName("雙北加盟").setRevision(1).build()
        vault.saveDeal(deal)
        val old = vault.draft(draftId).toBuilder().setBrandId(deal.brandId).setDealId(deal.dealId).build()
        vault.saveDraft(old)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val api = object : CloudApi by cloud {
            override suspend fun dealSnapshot(dealId: String): com.toptomcruise.missy.v2.DealSnapshot {
                started.complete(Unit)
                release.await()
                return com.toptomcruise.missy.v2.DealSnapshot.newBuilder()
                    .setWorkspaceId(workspace).setDeal(deal).build()
            }
            override suspend fun undoDraftAutoActions(draftId: String, bodyJson: String) =
                com.toptomcruise.missy.v2.UndoDraftAutoActionsResult.newBuilder()
                    .setReceipt(Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED))
                    .setDraft(old.toBuilder().setRevision(2).setBrandId("brand_fallback").clearDealId())
                    .setRemovedBrandId(deal.brandId).setRemovedDealId(deal.dealId).build()
        }
        val repo = buildRepository(vault, api, editor, workspace, draftId)
        val refresh = async { repo.refreshDealSnapshot(deal.dealId) }
        started.await()
        val result = repo.undoDraftAutoAction(draftId,
            com.toptomcruise.missy.v2.DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL, "", "cm_undo")
        assertTrue(result is DraftAutoUndoOutcome.Applied)
        assertNull(vault.deal(deal.dealId))
        release.complete(Unit)
        refresh.await()
        assertNull(vault.deal(deal.dealId))
        assertNull(vault.dealSnapshot(deal.dealId))
    }

    @Test
    @org.junit.Ignore("票 #555：回應交錯的少見情況，另一張票處理")
    fun reviewPickAndReopen() = runBlocking {
        seed()
        val candidate = com.toptomcruise.missy.v2.DraftSimilarCandidate.newBuilder()
            .setEntityId("brand_picked").setDisplayName("星河咖啡")
        vault.saveDraft(vault.draft(draftId).toBuilder().setBrandId("brand_fallback")
            .addSimilarBrands(candidate).build())
        val notices = mutableListOf<String>()
        val controller = com.toptomcruise.missy.v2.ui.DraftAutoActionsController(
            { repository }, { true }, { block -> launch { block() } }, {}, { notices += it })
        controller.pickSimilarBrand(draftId, candidate.entityId)
        assertTrue(notices.any { it.contains("已歸到") })
        val restarted = reopen()
        clock.now += UndoWindow.WINDOW_MS
        assertEquals("brand_picked", restarted.draft(draftId).first()!!.draft.brandId)
    }

    /** 審查 #554 第 9 項的情境：改名不再回抓整份草稿，晚到的舊草稿就沒有路可以蓋掉較新歸屬。 */
    @Test
    fun 改名不會用舊草稿蓋掉較新歸屬() = runBlocking {
        seed()
        val old = vault.draft(draftId)
        cloud.draft = old.toBuilder().setBrandId("brand_a").setBrandDisplayName("星河").build()
        vault.saveDraft(old.toBuilder().setRevision(2).setBrandId("brand_other").setBrandDisplayName("另一家").build())
        seedBrand("brand_a", "星河")

        renameController().first.renameBrand(draftId, "brand_a", "星河精品")
        kotlinx.coroutines.yield()

        assertEquals("brand_other", vault.draft(draftId).brandId)
    }

    @Test
    fun 改名連不上雲端_留在失敗狀態可以再按_成功才算存好() = runBlocking {
        seed()
        seedBrand("brand_a", "星河咖啡")
        val (controller, notices) = renameController()
        cloud.fake.renameBrandFailure = ApiException.network(IOException("斷線"))

        controller.renameBrand(draftId, "brand_a", "星河精品咖啡")
        kotlinx.coroutines.yield()

        val failed = controller.rename!!
        assertFalse(failed.saved)
        assertEquals("沒有網路，連上後再試", failed.error)
        assertFalse(controller.busy)
        assertTrue(notices.contains("沒有網路，連上後再試"))

        controller.renameBrand(draftId, "brand_a", "星河精品咖啡")
        kotlinx.coroutines.yield()

        val saved = controller.rename!!
        assertTrue(saved.saved)
        assertNull(saved.error)
        assertTrue(saved.attempt > failed.attempt)
        assertEquals("星河精品咖啡", vault.brandNameOf("brand_a"))
    }

    @Test
    fun 商機改名送出時斷線_有原因_按鈕恢復() = runBlocking {
        seed()
        vault.saveDeal(
            com.toptomcruise.missy.v2.Deal.newBuilder().setWorkspaceId(workspace).setDealId("deal_a")
                .setBrandId("brand_a").setShortName("雙北加盟").setRevision(1).build(),
        )
        val failed = object : CloudApi by cloud {
            override suspend fun renameDeal(dealId: String, bodyJson: String): com.toptomcruise.missy.v2.DealMutationResult =
                throw ApiException.network(IOException("逾時"))
        }
        val repo = buildRepository(vault, failed, editor, workspace, draftId)
        val controller = com.toptomcruise.missy.v2.ui.DraftAutoActionsController(
            { repo }, { true }, { block -> launch { block() } }, {}, {})

        controller.renameDeal(draftId, "deal_a", "台北加盟")
        kotlinx.coroutines.yield()

        assertFalse(controller.busy)
        assertEquals("改名沒有成功，請再試一次", controller.rename!!.error)
    }

    private fun seedBrand(brandId: String, name: String) {
        val brand = com.toptomcruise.missy.v2.Brand.newBuilder().setWorkspaceId(workspace)
            .setBrandId(brandId).setDisplayName(name).setRevision(1).build()
        cloud.fake.brands[brandId] = brand
        vault.upsertBrandCache(brand)
    }

    private fun kotlinx.coroutines.CoroutineScope.renameController():
        Pair<com.toptomcruise.missy.v2.ui.DraftAutoActionsController, List<String>> {
        val notices = mutableListOf<String>()
        val controller = com.toptomcruise.missy.v2.ui.DraftAutoActionsController(
            { repository }, { true }, { block -> launch { block() } }, {}, { notices += it })
        return controller to notices
    }

    /** 模擬 App 重開：同一個資料庫、全新的編輯器與資料入口（記憶體裡的連網動作不存在）。 */
    private fun reopen(): MissyRepository {
        val reopenedEditor = DraftEditor(vault, cloud, clock, schedule = {})
        return buildRepository(vault, cloud, reopenedEditor, workspace, draftId)
    }

    private fun seed(secondTodo: Boolean = false, thirdTodo: Boolean = false) {
        val todos = buildList {
            add(todo(todoId, draftId, workspace))
            if (secondTodo) add(todo(otherTodoId, draftId, workspace, "第二件事"))
            if (thirdTodo) add(todo("todo_snooze", draftId, workspace, "舊稍後"))
        }
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "客戶有興趣" })
            .addAllTodos(todos)
            .build()
        vault.saveDraft(draft)
        cloud.draft = draft
        todos.forEach { cloud.revisions[it.todoId] = 1 }
    }

    private fun todo(todoId: String, draftId: String, workspaceId: String, text: String = "整理 POS 欄位對照表"): TodoCard = todoCard {
        this.workspaceId = workspaceId
        this.todoId = todoId
        this.draftId = draftId
        this.text = text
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
        editor: DraftEditor,
        workspaceId: String,
        draftId: String,
    ): MissyRepository {
        val dir = TestDatabaseDirs.newDir("todo-online-")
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
            cloudApi = cloud,
            deals = com.toptomcruise.missy.v2.data.deal.DealCoordinator(vault, cloud, clock),
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
        )
    }

    private fun waitUntil(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(5)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    /**
     * 假雲端：待辦狀態動作有版本鎖、同一個 client_mutation_id 回同一張回執（只生效一次），
     * 可指定下一次先套用再把回應丟掉、先卡住送出、或讓別台先改一版。
     */
    private class OnlineCloud(val fake: FakeCloudApi = FakeCloudApi()) : CloudApi by fake {
        var draft: Draft? = null
        val revisions = mutableMapOf<String, Long>()
        val receipts = mutableMapOf<String, Receipt>()
        val sentIds = mutableListOf<String>()
        val appliedIds = mutableListOf<String>()
        val attempts = mutableListOf<PendingMutation>()
        var gate: CompletableDeferred<Unit>? = null
        var loseNextResponse = false
        var offline = false
        var dropResponseFor: String? = null
        /** 下一次送出時雲端回「還在處理」的等待毫秒；用過就清掉（票 #164）。 */
        var busyOnceMs: Long? = null

        fun seed(todos: List<TodoCard>, workspaceId: String, draftId: String) {
            draft = Draft.newBuilder()
                .setWorkspaceId(workspaceId)
                .setDraftId(draftId)
                .setRecordingId("rec_$draftId")
                .setRevision(1)
                .addAllTodos(todos)
                .build()
            todos.forEach { revisions[it.todoId] = it.revision }
        }

        fun advanceExternally(newText: String, newState: TodoState = TodoState.TODO_STATE_ADDED, bumpRevision: Boolean = true) {
            val current = draft ?: return
            val index = current.todosList.indexOfFirst { it.text == "整理 POS 欄位對照表" }
            if (index < 0) return
            val todo = current.getTodos(index)
            val revision = if (bumpRevision) (revisions[todo.todoId] ?: todo.revision) + 1 else (revisions[todo.todoId] ?: todo.revision)
            revisions[todo.todoId] = revision
            draft = current.toBuilder()
                .setTodos(index, todo.toBuilder().setText(newText).setState(newState).setRevision(revision).build())
                .build()
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            attempts += mutation
            sentIds += mutation.clientMutationId
            gate?.await()
            if (offline) throw ApiException.network(IOException("沒有網路"))
            busyOnceMs?.let { wait ->
                busyOnceMs = null
                throw ApiException(ApiException.CODE_IN_PROGRESS, 409, "這個動作還在處理", null, wait)
            }
            receipts[mutation.clientMutationId]?.let {
                if (dropResponseFor == mutation.clientMutationId) throw ApiException.network(IOException("回應遺失"))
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
                TodoActionKind.TODO_ACTION_KIND_COMPLETE ->
                    before.toBuilder().setState(TodoState.TODO_STATE_DONE).clearSnoozedUntil()
                TodoActionKind.TODO_ACTION_KIND_SNOOZE ->
                    before.toBuilder()
                        .setState(if (before.state == TodoState.TODO_STATE_ADDED) before.state else TodoState.TODO_STATE_SNOOZED)
                        .setSnoozedUntil(action.snoozeUntil)
                TodoActionKind.TODO_ACTION_KIND_REMOVE ->
                    before.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).clearSnoozedUntil()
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
            if (dropResponseFor == mutation.clientMutationId) throw ApiException.network(IOException("回應遺失"))
            return applied
        }

        override suspend fun getDraft(draftId: String): Draft = draft ?: error("沒有設定草稿")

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
