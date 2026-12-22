package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.guardingLockOrder
import com.toptomcruise.missy.v2.data.registerTestDriver
import com.toptomcruise.missy.v2.data.rememberTestDatabase
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.seedLegacyWrite
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.ui.MutationSyncStateUi
import com.toptomcruise.missy.v2.ui.MutationSyncView
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1Screen
import com.toptomcruise.missy.v2.ui.TodoView
import com.toptomcruise.missy.v2.ui.stoppedTodoActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * PR #37 退修的正式測試：看單件不標已讀、壞待辦不誤判已處理、連點完成只排一筆、
 * 單件頁重試不靠草稿快照、完成被拒的共用說明、錄音中點舊通知不跳頁、通知亂序只留最後一則。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DueNotificationBehaviorTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 08:00 Taipei
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val delayTodoId = AtomicReference<String?>(null)
    private val delayEntered = AtomicReference<CountDownLatch?>(null)
    private val delayRelease = AtomicReference<CountDownLatch?>(null)
    private val blockDueQuery = AtomicBoolean(false)
    private val dueQueryBlocked = AtomicReference<CountDownLatch?>(null)
    private val dueQueryRelease = AtomicReference<CountDownLatch?>(null)
    private val getDraftGate = AtomicReference<CompletableDeferred<Unit>?>(null)

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var gatedApi: CloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        delayTodoId.set(null)
        delayEntered.set(null)
        delayRelease.set(null)
        blockDueQuery.set(false)
        dueQueryBlocked.set(null)
        dueQueryRelease.set(null)
        getDraftGate.set(null)

        Class.forName("org.sqlite.JDBC")
        val raw = JdbcSqliteDriver("jdbc:sqlite:")
        MissyDatabase.Schema.create(raw).value
        // 測試閘門一：指定某一件時，第一次查那一件會停在 IO，讓「先點的那則晚回來」可控。
        // 測試閘門二：只擋 due 快照的查詢，讓 draft 先刷新、due 晚到。
        val type = app.cash.sqldelight.db.SqlDriver::class.java
        val proxy = java.lang.reflect.Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            val target = delayTodoId.get()
            if (target != null && method.name == "executeQuery" &&
                args?.any { it is String && it.contains("FROM todo_card WHERE todo_id = ?") } == true
            ) {
                val result = method.invoke(raw, *(args ?: emptyArray()))
                delayEntered.getAndSet(null)?.countDown()
                delayRelease.get()?.await(5, TimeUnit.SECONDS)
                return@newProxyInstance result
            }
            if (blockDueQuery.get() && method.name == "executeQuery" &&
                args?.any { it is String && it.contains("FROM todo_card WHERE todo_id = ?") } == true &&
                Thread.currentThread().stackTrace.any { it.methodName == "snapshotDue" }
            ) {
                dueQueryBlocked.getAndSet(null)?.countDown()
                dueQueryRelease.get()?.await(5, TimeUnit.SECONDS)
            }
            method.invoke(raw, *(args ?: emptyArray()))
        } as app.cash.sqldelight.db.SqlDriver

        val database = MissyDatabase(proxy.guardingLockOrder())
        // 舊列測試要直接寫資料庫：把這一條 Proxy 連線登記給測試輔助（main 沒有這種入口）。
        database.registerTestDriver(proxy)
        vault = Vault(database, clock, { taipei }).also { it.rememberTestDatabase(database) }
        api = FakeCloudApi()
        gatedApi = object : CloudApi by api {
            override suspend fun getDraft(draftId: String): Draft {
                getDraftGate.getAndSet(null)?.await()
                return api.getDraft(draftId)
            }
        }
        val auth = AuthRepository(
            api = gatedApi,
            session = FakeSession("ws_test"),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        editor = DraftEditor(vault, gatedApi, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = gatedApi,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val temp = TestDatabaseDirs.newDir("due-behavior-")
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = gatedApi,
                uploader = SegmentUploader(gatedApi) { emptyList() },
                clock = clock,
                timezone = { "Asia/Taipei" },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = AlwaysOnline,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
        )
        presenter = T1Presenter(repository, auth, context, scope)
    }

    @After
    fun tearDown() {
        dueQueryRelease.get()?.countDown()
        getDraftGate.get()?.complete(Unit)
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun `看單件待辦不會把未讀草稿標成已讀或讓首頁的卡消失`() = runBlocking {
        seedDraft("draft_unread", "todo_1")
        awaitCondition { presenter.ui.value.home.drafts.map { it.draftId } == listOf("draft_unread") }
        assertNull("開通知前草稿未讀", vault.draftRow("draft_unread")!!.read_at)

        presenter.openTodoById("todo_1")
        awaitCondition { presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.due?.todoId == "todo_1" }

        assertNull("只看一件待辦，不該把整份草稿標成已讀", vault.draftRow("draft_unread")!!.read_at)
        val home = repository.home().first()
        assertEquals(
            "未看過的草稿不能因為看了一件待辦就從首頁待處理消失",
            listOf("draft_unread"),
            home.drafts.map { it.draftId },
        )
        assertTrue("未看過的草稿不該進已處理收據", home.handledToday.isEmpty())
    }

    @Test
    fun `一筆待辦壞掉不會把沒處理完的草稿算成已處理`() = runBlocking {
        seedUndecidedDraft("draft_bad_todo", "todo_undecided")
        vault.queries.updateTodoCard(TodoState.TODO_STATE_SUGGESTED.name, null, 1, "{ broken", "todo_undecided")

        val home = repository.home().first()
        assertTrue(
            "待辦壞掉時不能把未處理完的草稿誤判成已處理收據：${home.handledToday.map { it.draftId }}",
            home.handledToday.none { it.draftId == "draft_bad_todo" },
        )
        assertFalse("待辦壞掉時不能無提示放行成 0 件待辦", repository.canOpenDraft("draft_bad_todo"))
    }

    @Test
    fun `連點兩次完成只記一筆而且復原真的回得去`() = runBlocking {
        seedDraft("draft_double", "todo_double")
        presenter.openTodoById("todo_double")
        awaitCondition { presenter.ui.value.screen == T1Screen.Due }

        val firstId = presenter.todo("todo_double", TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        val firstNotice = presenter.ui.value.notice
        assertNotNull(firstId)
        assertNotNull("第一次完成應顯示已完成＋復原提示", firstNotice)
        assertEquals(firstId, firstNotice!!.undo?.clientMutationId)

        val secondId = presenter.todo("todo_double", TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        assertNull("已經完成的待辦第二次呼叫完成是 no-op", secondId)
        assertEquals("重複完成被擋下後，第一次的提示不能被蓋掉", firstNotice, presenter.ui.value.notice)
        assertTrue("連網送出不寫佇列", vault.legacyWritesForEntity("todo_double").isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_double")!!.state)

        presenter.undo(firstId!!)
        assertNull(presenter.ui.value.notice)
        assertEquals("4 秒內按復原要回到 ADDED", TodoState.TODO_STATE_ADDED, vault.todo("todo_double")!!.state)
        assertTrue("復原後不能殘留任何一筆", vault.legacyWritesForEntity("todo_double").isEmpty())

        val thirdId = presenter.todo("todo_double", TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        assertNotNull("復原後再完成要能正常記住", thirdId)
        assertNotEquals(firstId, thirdId)
        assertEquals(thirdId, presenter.ui.value.notice?.undo?.clientMutationId)
        assertTrue(vault.legacyWritesForEntity("todo_double").isEmpty())

        clock.now += 4_000
        repository.flushOnlineTodoActions()
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo("todo_double")!!.state)
        assertEquals(
            "同一個動作只送一次，連點不會多送",
            listOf(thirdId),
            api.sentMutations.filter {
                it.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.TODO_ACTION
            }.map { it.clientMutationId },
        )
    }

    @Test
    fun `重試用同一個id送出，補拉被擋住也不倒退成別的樣子`() = runBlocking {
        val seeded = seedDraft("draft_early", "todo_early")
        api.draft = seeded
        presenter.openTodoById("todo_early")
        awaitCondition {
            presenter.ui.value.screen == T1Screen.Due &&
                presenter.ui.value.due?.todoId == "todo_early" &&
                presenter.ui.value.draft?.draftId == "draft_early"
        }

        api.todoReject = ApiException("bad_request", 400, "內容被拒")
        presenter.todo("todo_early", TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        clock.now += 4_000
        repository.flushOnlineTodoActions()
        awaitCondition {
            presenter.ui.value.due?.sync?.state == MutationSyncStateUi.REJECTED &&
                presenter.ui.value.draft?.todoSync?.get("todo_early")?.state == MutationSyncStateUi.REJECTED
        }
        val oldId = presenter.ui.value.due!!.sync.clientMutationId!!
        assertTrue("被拒不寫佇列", vault.legacyWritesForEntity("todo_early").isEmpty())

        // 重試同一個 id：雲端這次收下，單件頁立刻換成完成，補拉晚到也不會倒退。
        assertTrue(presenter.retryPendingTodo(oldId))
        awaitCondition { presenter.ui.value.due?.done == true }
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo("todo_early")!!.state)
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED }
        assertFalse(presenter.ui.value.due!!.sync.retrying)
        assertEquals(
            "重試要用同一個 id",
            listOf(oldId, oldId),
            api.sentMutations.filter {
                it.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.TODO_ACTION
            }.map { it.clientMutationId },
        )
        assertTrue(vault.legacyWritesForEntity("todo_early").isEmpty())
    }

    /**
     * 舊佇列列的重試（升級前留下的完成、REPLY）仍然走 retryRejected：
     * 補拉先過、due 快照還沒換新時，不能因為 draft 先刷新就提早解鎖。
     */
    @Test
    fun `草稿讀得到時單件頁重試不會在due快照換新前提早解鎖`() = runBlocking {
        val seeded = seedDraft("draft_early", "todo_early")
        api.draft = seeded
        presenter.openTodoById("todo_early")
        awaitCondition {
            presenter.ui.value.screen == T1Screen.Due &&
                presenter.ui.value.due?.todoId == "todo_early" &&
                presenter.ui.value.draft?.draftId == "draft_early"
        }

        // 升級前留下的那一筆完成動作（舊版寫進佇列）：現在只有舊列會走這條路。
        vault.seedLegacyWrite(
            LegacyWrite(
                clientMutationId = "cm_early_legacy",
                entityId = "todo_early",
                route = MutationRoute.TODO_ACTION,
                field = "state",
                bodyJson = ProtoJson.write(
                    TodoAction.newBuilder().setKind(TodoActionKind.TODO_ACTION_KIND_COMPLETE).build(),
                ),
                status = LegacyWriteStatus.PENDING,
                attempts = 0,
                lastError = null,
                preImageJson = ProtoJson.write(vault.todo("todo_early")!!),
                createdAt = clock.nowMs(),
            ),
        )
        api.conflictEveryThing = true
        clock.now += 4_000
        sender.drain()
        awaitCondition {
            presenter.ui.value.due?.sync?.state == MutationSyncStateUi.REJECTED &&
                presenter.ui.value.draft?.todoSync?.get("todo_early")?.state == MutationSyncStateUi.REJECTED
        }
        val oldId = presenter.ui.value.due!!.sync.clientMutationId!!

        // 重試的補拉先過，但在 due 的下一次 IO 快照前擋住 due 查詢；draft 在主執行緒先刷新。
        api.conflictEveryThing = false
        val gate = CompletableDeferred<Unit>()
        getDraftGate.set(gate)
        presenter.retryRejected(oldId)
        assertTrue("重試中單件頁應顯示 retrying", presenter.ui.value.due!!.sync.retrying)

        val dueBlocked = CountDownLatch(1)
        val dueRelease = CountDownLatch(1)
        dueQueryBlocked.set(dueBlocked)
        dueQueryRelease.set(dueRelease)
        blockDueQuery.set(true)

        gate.complete(Unit)
        awaitCondition(timeoutMs = 3_000) {
            presenter.ui.value.draft?.todoSync?.get("todo_early")?.clientMutationId != oldId
        }
        repeat(20) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        val dueSyncBeforeDueRefresh = presenter.ui.value.due!!.sync
        try {
            assertEquals(
                "due 快照還沒更新時，仍要拿著舊的 clientMutationId",
                oldId,
                dueSyncBeforeDueRefresh.clientMutationId,
            )
            assertEquals(
                "due 快照還沒更新時，仍要是被拒絕的狀態",
                MutationSyncStateUi.REJECTED,
                dueSyncBeforeDueRefresh.state,
            )
            assertTrue(
                "due 快照還沒更新（仍拿著舊 id=$oldId）時，不能因為 draft 先刷新就提早解鎖！實際=$dueSyncBeforeDueRefresh",
                dueSyncBeforeDueRefresh.retrying,
            )
        } finally {
            blockDueQuery.set(false)
            dueRelease.countDown()
        }

        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.WAITING }
        assertFalse(presenter.ui.value.due!!.sync.retrying)
    }

    @Test
    fun `按下去時那一筆已經不是被拒絕之後同一個id再被拒絕仍能再按`() = runBlocking {
        val seeded = seedDraft("draft_not_rejected", "todo_not_rejected")
        api.draft = seeded
        val todo = vault.todo("todo_not_rejected")!!
        val id = "cm_not_rejected_yet"
        vault.seedLegacyWrite(
            LegacyWrite(
                clientMutationId = id,
                entityId = "todo_not_rejected",
                route = MutationRoute.TODO_ACTION,
                field = "state",
                bodyJson = ProtoJson.write(
                    TodoAction.newBuilder().setKind(TodoActionKind.TODO_ACTION_KIND_COMPLETE).build(),
                ),
                status = LegacyWriteStatus.PENDING,
                attempts = 0,
                lastError = null,
                preImageJson = ProtoJson.write(todo),
                createdAt = clock.nowMs(),
            ),
        )
        presenter.openTodoById("todo_not_rejected")
        awaitCondition { presenter.ui.value.due?.todoId == "todo_not_rejected" }

        // 按下去時那一筆已經是 PENDING（不是被拒絕）：id 沒有換，要解鎖。
        presenter.retryRejected(id)
        repeat(20) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        // 同一個 id 之後真的被拒絕（雲端明確回版本衝突）：還能再按，而且會換成新 id 重排。
        // 拒絕回執綁在原 id 上，沿用同一個 id 只會拿回同一張衝突、永遠送不出去。
        vault.rejectLegacyWrite(id, "conflict")
        presenter.retryRejected(id)
        awaitCondition(timeoutMs = 2_000) {
            vault.legacyWritesForEntity("todo_not_rejected").any {
                it.status == LegacyWriteStatus.PENDING && it.clientMutationId != id
            }
        }
        assertTrue(
            "明確衝突後的重試要換新 id，否則重送只會撞同一張拒絕回執",
            vault.legacyWritesForEntity("todo_not_rejected").any { it.clientMutationId != id },
        )
    }

    @Test
    fun `草稿讀不到時單件頁的再送一次仍然有效`() = runBlocking {
        val seeded = seedDraft("draft_bad_letter", "todo_retry")
        api.draft = seeded
        // 同份草稿的信稿 payload 壞掉：草稿快照失敗，但單件待辦頁照常打開。
        vault.queries.updateLetter(1, "", "{ broken letter", "letter_1")

        presenter.openTodoById("todo_retry")
        awaitCondition { presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.due?.todoId == "todo_retry" }

        api.todoReject = ApiException("bad_request", 400, "內容被拒")
        presenter.todo("todo_retry", TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        clock.now += 4_000
        repository.flushOnlineTodoActions()
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.REJECTED }
        val rejectedId = presenter.ui.value.due!!.sync.clientMutationId!!
        assertTrue(vault.legacyWritesForEntity("todo_retry").isEmpty())

        assertTrue(presenter.retryPendingTodo(rejectedId))
        awaitCondition { presenter.ui.value.due?.done == true }
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo("todo_retry")!!.state)
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED }
        assertEquals(
            "重試要用同一個 id，且只送一次",
            listOf(rejectedId, rejectedId),
            api.sentMutations.filter {
                it.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.TODO_ACTION
            }.map { it.clientMutationId },
        )
        assertTrue(vault.legacyWritesForEntity("todo_retry").isEmpty())
    }

    @Test
    fun `完成被拒時單件頁和草稿頁都說是完成沒送出`() {
        val sync = MutationSyncView(MutationSyncStateUi.REJECTED, clientMutationId = "cm_complete")
        val view = TodoView(
            id = "todo_1",
            text = "整理欄位對照表",
            dueLabel = "12月14日（一）",
            dueState = TodoDueState.TODO_DUE_STATE_FIXED,
            dueSource = TodoDueSource.TODO_DUE_SOURCE_AGENT,
            timecode = null,
            quote = "",
            state = TodoState.TODO_STATE_DONE,
            snoozedUntil = null,
            acceptsInput = false,
            quickReplies = emptyList(),
            sourceRef = null,
        )
        val expected = "你完成了這件待辦，還沒送出。"
        assertEquals(expected, stoppedTodoActivity(TodoState.TODO_STATE_DONE, sync, hasWakeTime = false))
        assertEquals(expected, stoppedTodoActivity(view, sync))
    }

    @Test
    fun `正在錄音時點到打不開的通知留在錄音頁`() = runBlocking {
        RecordingRuntime.begin("rec_live")
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = "rec_live",
                workspaceId = "ws_test",
                startedAtMs = clock.nowMs(),
                elapsedMs = 1_000,
                segmentsSaved = 0,
                silencedSinceMs = null,
                levels = emptyList(),
                autoStopAtMs = clock.nowMs() + 3_600_000,
            ),
        )
        awaitCondition { presenter.ui.value.screen == T1Screen.Recording }

        presenter.openTodoById("todo_missing_from_old_account")
        awaitCondition { presenter.ui.value.notice?.message == "這件待辦暫時打不開" }
        assertEquals("正在錄音時不應被踢離錄音頁", T1Screen.Recording, presenter.ui.value.screen)
    }

    @Test
    fun `第一則通知晚回來不會蓋掉第二則`() = runBlocking {
        seedTwoDueTodos("draft_order", "todo_first", "todo_second")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        delayTodoId.set("todo_first")
        delayEntered.set(entered)
        delayRelease.set(release)

        presenter.openTodoById("todo_first")
        assertTrue("第一則應進入 IO 查詢", entered.await(3, TimeUnit.SECONDS))

        delayTodoId.set(null)
        presenter.openTodoById("todo_second")
        awaitCondition { presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.due?.todoId == "todo_second" }

        release.countDown()
        repeat(30) {
            Thread.sleep(10)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        assertEquals("第一則晚到不能覆蓋第二則", "todo_second", presenter.ui.value.due?.todoId)
    }

    // ---------------------------------------------------------------- 測試資料

    private fun seedDraft(draftId: String, todoId: String): Draft {
        seedSession(draftId)
        val draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "客戶有興趣" })
            .addLetters(
                letter {
                    workspaceId = "ws_test"
                    letterId = "letter_1"
                    this.draftId = draftId
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    subject = "會後追蹤"
                    revision = 1
                },
            )
            .addTodos(dueTodo(draftId, todoId))
            .build()
        vault.saveDraft(draft)
        return draft
    }

    private fun seedUndecidedDraft(draftId: String, todoId: String) {
        seedSession(draftId)
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(draftId)
                .setRecordingId("rec_$draftId")
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "待辦壞掉測試" })
                .addTodos(
                    todoCard {
                        workspaceId = "ws_test"
                        this.todoId = todoId
                        this.draftId = draftId
                        text = "尚未決定的待辦"
                        state = TodoState.TODO_STATE_SUGGESTED
                        revision = 1
                    },
                )
                .build(),
        )
        vault.markDraftRead(draftId, Instant.ofEpochMilli(clock.nowMs()).toString())
    }

    private fun seedTwoDueTodos(draftId: String, first: String, second: String) {
        seedSession(draftId)
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(draftId)
                .setRecordingId("rec_$draftId")
                .setRevision(1)
                .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "兩件到期" })
                .addTodos(dueTodo(draftId, first))
                .addTodos(dueTodo(draftId, second))
                .build(),
        )
    }

    private fun dueTodo(draftId: String, todoId: String) = todoCard {
        workspaceId = "ws_test"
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

    private fun seedSession(draftId: String) {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = "ws_test",
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = now - 60_000,
                ended_at = now,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = now + 7L * 86_400_000,
                transcript_expires_at = now + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
    }

    private fun awaitCondition(timeoutMs: Long = 3_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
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

    private object AlwaysOnline : NetworkMonitor {
        override val online: Flow<Boolean> = MutableStateFlow(true)
        override fun isOnlineNow(): Boolean = true
    }
}
