package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.field
import com.toptomcruise.missy.v2.data.todoAction
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import com.toptomcruise.missy.v2.data.domain.DueReminderRecord
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.domain.DueReminderKey
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.mutationRef
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import com.toptomcruise.missy.v2.ui.DueEditPhase
import com.toptomcruise.missy.v2.ui.MutationRejectionUi
import com.toptomcruise.missy.v2.ui.MutationSyncStateUi
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1Screen
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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

/**
 * 從提醒改期限：等待、讀懂、看不懂、沒網路、被拒絕與重開後看到什麼。
 * 走真的資料層（ReferenceCloud 會把 REPLY 讀成日期或回 4xx），畫面只讀 T1Presenter 的結果。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DueEditBehaviorTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val todoId = "todo_reference"

    /** 2026-12-14（一）06:00 台北；期限就是今天。 */
    private val clock = FixedClock(Instant.parse("2026-12-13T22:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var allowNotifications = true
    private var reschedules = 0
    private var onBeforeGetDraft: (() -> Unit)? = null
    /** 補拉閘門：第 [gatedPull] 趟 getDraft 停在 [draftGate] 上，等測試觀察完再放行。 */
    private var gatedPull = -1
    private var draftGate: CompletableDeferred<Unit>? = null
    private var draftPulls = AtomicInteger(0)
    /** 送出之後的每一趟補拉都停在閘門上＝送出比畫面先跑完的那一刻。 */
    private var sendGate: CompletableDeferred<Unit>? = null
    private var gatePullsAfterSend = false
    /** 有幾趟補拉真的停在閘門上：測試用它確認情境真的被製造出來。 */
    private var gateEnters = 0
    private var sendOverride: (suspend (PendingMutation) -> Receipt?)? = null
    /** 資料層排好一筆要送出的那一刻會呼叫一次（送出比畫面先跑完的情境要靠它卡住協程）。 */
    private var onSchedule: (() -> Unit)? = null

    private lateinit var vault: Vault
    private lateinit var cloud: ReferenceCloud
    private lateinit var api: CloudApi
    private lateinit var auth: AuthRepository
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private val network = FakeNetwork()

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        allowNotifications = true
        reschedules = 0
        onBeforeGetDraft = null
        sendOverride = null
        onSchedule = null
        gatedPull = -1
        draftGate = null
        draftPulls = AtomicInteger(0)
        sendGate = null
        gatePullsAfterSend = false
        gateEnters = 0

        vault = com.toptomcruise.missy.v2.data.testVault(clock, taipei)
        vault.todosChangedListener = { reschedules++ }
        cloud = ReferenceCloud().apply {
            todoId = "todo_reference"
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2026-12-14"
            todoRevision = 3
            replyDueDate = "2026-12-23"
        }
        api = object : CloudApi by cloud {
            override suspend fun getDraft(draftId: String): Draft {
                val pull = draftPulls.incrementAndGet()
                onBeforeGetDraft?.invoke()
                val stop = (pull == gatedPull) || gatePullsAfterSend
                if (stop) {
                    gateEnters++
                    draftGate?.await()
                }
                return cloud.getDraft(draftId)
            }

            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                sendOverride?.invoke(mutation)?.let { return it }
                return cloud.sendMutation(mutation)
            }
        }
        editor = DraftEditor(
            vault,
            api,
            clock,
            schedule = {
                onSchedule?.let { hook ->
                    onSchedule = null
                    hook()
                }
            },
        )
        auth = AuthRepository(
            api = api,
            session = FakeSession("ws_test"),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { "Asia/Taipei" },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(TestDatabaseDirs.newDir("due-edit-"), vault),
            scope = scope,
            zone = { taipei },
            notificationsAllowed = { allowNotifications },
        )
        presenter = T1Presenter(repository, auth, context, presenterScope)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 改期限

    @Test
    fun `按改期限只是打開編輯區，什麼都還沒送`() = runBlocking {
        seed()
        openDuePage()

        presenter.openDueEdit()

        assertEquals(DueEditPhase.Editing, presenter.ui.value.dueEdit?.phase)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals("2026-12-14", presenter.ui.value.due?.dueDateIso)
    }

    @Test
    fun `送出後在雲端讀懂前不改本機期限`() = runBlocking {
        seed()
        openDuePage()

        submit("下週三")

        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)
        assertEquals("下週三", presenter.ui.value.dueEdit?.text)
        assertEquals("2026-12-14", vault.todo(todoId)!!.due.dueDate)
        // 連網送出：不進佇列，路上就是這一筆（畫面與資料層同一個答案）。
        assertEquals(emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
        assertEquals(DueReplyState.Waiting("下週三"), repository.dueReplyState(todoId))
        assertTrue("還沒送出就不算已送", cloud.attempts.isEmpty())
    }

    @Test
    fun `送出鍵連點只排一筆`() = runBlocking {
        seed()
        openDuePage()
        presenter.openDueEdit()
        presenter.setDueText("下週三")

        presenter.submitDue()
        presenter.submitDue()
        presenter.submitDue()

        // 連點不會多排：路上只有一筆，雲端也只會收到一筆。
        assertEquals(DueReplyState.Waiting("下週三"), repository.dueReplyState(todoId))
        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)
        flushAll()
        awaitEdit(DueEditPhase.Done)
        assertEquals("連點只送一筆", 1, cloud.attempts.count { it.field == "due" })
    }

    @Test
    fun `讀懂後換上新日期、標已改好並說哪天再提醒`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()

        submit("下週三")
        flushAll()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-23" }

        val edit = presenter.ui.value.dueEdit!!
        assertEquals(DueEditPhase.Done, edit.phase)
        assertEquals("2026-12-23", presenter.ui.value.due?.dueDateIso)
        assertTrue("未來的新期限那天會再響一次", presenter.ui.value.due!!.remindAgain)
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue("補拉後本機期限真的換了", reschedules > 0)
    }

    @Test
    fun `讀成同一天而且那天已經響過，不再寫再提醒一次`() = runBlocking {
        clock.now = at(8, 0)
        seed(replyDue = "2026-12-14")
        vault.putDueReminder(todoId, "2026-12-14", DueReminderState.SHOWN)
        openDuePage()

        submit("今天")
        flushAll()
        awaitEdit(DueEditPhase.Done)

        assertEquals("2026-12-14", presenter.ui.value.due?.dueDateIso)
        assertFalse(presenter.ui.value.due!!.remindAgain)
    }

    @Test
    fun `改成今天但已過 07_30 不補響也不寫再提醒`() = runBlocking {
        clock.now = at(8, 0)
        seed(replyDue = "2026-12-14")
        openDuePage()

        submit("今天")
        flushAll()
        awaitEdit(DueEditPhase.Done)

        assertFalse(presenter.ui.value.due!!.remindAgain)
    }

    @Test
    fun `改成過去不補響`() = runBlocking {
        clock.now = at(8, 0)
        seed(replyDue = "2026-12-13")
        openDuePage()

        submit("昨天")
        flushAll()
        awaitEdit(DueEditPhase.Done)

        val plan = DueReminder.plan(listOf(vault.todo(todoId)!!), vault.dueReminders(), clock.nowMs(), taipei)
        assertTrue("改成過去不能排提醒", plan.start.isEmpty() && plan.fire.isEmpty())
        assertFalse(presenter.ui.value.due!!.remindAgain)
    }

    @Test
    fun `沒開通知權限照樣能改期限但不寫再提醒`() = runBlocking {
        allowNotifications = false
        seed(replyDue = "2026-12-23")
        openDuePage()

        submit("下週三")
        flushAll()
        awaitEdit(DueEditPhase.Done)

        assertEquals("2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertFalse(presenter.ui.value.due!!.remindAgain)
    }

    @Test
    fun `看不懂時原地保留文字，期限不變`() = runBlocking {
        seed(replyDue = null)
        openDuePage()

        submit("再看看")
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        val edit = presenter.ui.value.dueEdit!!
        assertEquals("再看看", edit.text)
        assertEquals(MutationRejectionUi.INVALID_INPUT, edit.rejection)
        assertNotNull(edit.rejectedMutationId)
        assertEquals("2026-12-14", presenter.ui.value.due?.dueDateIso)
        assertEquals(emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
        assertTrue("被拒的那一筆還在，可以重試或放棄", repository.hasOnlineTodoAction(edit.rejectedMutationId!!))
    }

    @Test
    fun `看不懂後改字再送會用新的字並成功`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        cloud.replyDueDate = "2026-12-21"
        presenter.setDueText("下週一")
        presenter.submitDue()
        flushAll()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-21" }

        assertEquals("2026-12-21", presenter.ui.value.due?.dueDateIso)
        assertEquals(
            listOf("再看看", "下週一"),
            cloud.attempts.filter { it.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.TODO_ACTION }
                .mapNotNull { row ->
                    com.toptomcruise.missy.v2.TodoAction.newBuilder()
                        .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(row.bodyJson, it) }
                        .build().replyText
                },
        )
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `按送出時沒有網路不排待送、字留著，連上網再按就送`() = runBlocking {
        seed()
        openDuePage()
        presenter.openDueEdit()
        presenter.setDueText("下週三")
        network.setOnline(false)
        awaitCondition { !presenter.ui.value.sync.online }

        presenter.submitDue()
        composeIdle()
        assertEquals(DueEditPhase.Offline, presenter.ui.value.dueEdit?.phase)
        assertEquals("下週三", presenter.ui.value.dueEdit?.text)
        assertTrue(vault.legacyWrites().isEmpty())

        network.setOnline(true)
        presenter.submitDue()
        awaitEdit(DueEditPhase.Waiting)
        assertEquals(emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
        assertEquals(DueReplyState.Waiting("下週三"), repository.dueReplyState(todoId))
    }

    // ---------------------------------------------------------------- 佇列與拒絕

    @Test
    fun `等待改期限時不能再排完成`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")

        // 一張卡同一時間只讓一筆改動在路上：等待中被拒絕前，完成都先不排。
        assertNull("等待改期限時完成要收起", presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        assertEquals(emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
        assertEquals(DueReplyState.Waiting("再看看"), repository.dueReplyState(todoId))

        flushAll()
        awaitEdit(DueEditPhase.Rejected)
        assertNull("被拒絕時先處理那一筆，不能另外排完成", presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        assertEquals(emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
        val rejectedId = presenter.ui.value.dueEdit!!.rejectedMutationId!!
        assertTrue("被拒的那一筆還在路上，只是停住了", repository.hasOnlineTodoAction(rejectedId))
        assertTrue(repository.dueReplyState(todoId) is DueReplyState.Rejected)
        assertEquals("文字還在", "再看看", presenter.ui.value.dueEdit?.text)
    }

    @Test
    fun `版本衝突時不能改字送出重送原本那句`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)
        assertEquals(MutationRejectionUi.VERSION_CONFLICT, presenter.ui.value.dueEdit?.rejection)

        // 版本衝突不能改字：唯讀顯示被拒絕的那一句。
        presenter.setDueText("下週一")
        assertEquals("下週三", presenter.ui.value.dueEdit?.text)

        // 送出鍵就是現有的重試：補拉最新版後用同一句再送一次。
        cloud.replyDueDate = "2026-12-24"
        presenter.submitDue()
        // 重試用新的 id 與補拉後的新 base 立刻送出；路上只有這一筆。
        composeIdle()
        flushAll()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-24" }

        assertEquals("2026-12-24", presenter.ui.value.due?.dueDateIso)
        assertEquals("送出的是原本那句", "下週三", replyTextOf(cloud.attempts.last()))
        assertEquals("只生效一次", 1, cloud.appliedIds.size)
    }

    @Test
    fun `版本衝突按叉等於放棄回到最新內容後可以重新打字`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        presenter.closeDueEdit()
        awaitCondition {
            presenter.ui.value.dueEdit == null &&
                presenter.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED &&
                presenter.ui.value.due?.dueDateIso == "2026-12-20"
        }
        assertTrue(vault.legacyWrites().isEmpty())

        // 放棄後回到最新內容，重新打開就可以打新的字。
        presenter.openDueEdit()
        presenter.setDueText("下週一")
        assertEquals("下週一", presenter.ui.value.dueEdit?.text)
        cloud.replyDueDate = "2026-12-21"
        presenter.submitDue()
        awaitCondition { repository.dueReplyState(todoId) is DueReplyState.Waiting }
        composeIdle()
        flushAll()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-21" }
        assertEquals("2026-12-21", presenter.ui.value.due?.dueDateIso)
    }

    @Test
    fun `別台在補拉前改成更新版本不標已改好也不說Missy讀成`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        submit("明天")
        awaitEdit(DueEditPhase.Waiting)

        // 回執回 revision=4，但補拉前別台改成 2026-12-30（revision=5）。
        var injected = false
        onBeforeGetDraft = {
            if (!injected && cloud.todoRevision == 4L) {
                injected = true
                cloud.todoDueDate = "2026-12-30"
                cloud.todoRevision = 5L
            }
        }
        flushAll()
        awaitCondition {
            vault.legacyWritesForEntity(todoId).isEmpty() && presenter.ui.value.due?.dueDateIso == "2026-12-30"
        }

        assertNull("不是這次回覆的那一版，就要回到一般顯示", presenter.ui.value.dueEdit)
    }

    @Test
    fun `版本衝突重送後雲端回同一版不標已改好`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        submit("明天")
        awaitEdit(DueEditPhase.Waiting)

        cloud.todoDueDate = "2026-12-20"
        cloud.todoRevision = 4L
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        // 衝突不能改字；送出鍵重送原本那句「明天」，補拉後的 base 是 4。
        presenter.setDueText("下週一")
        assertEquals("不能改字", "明天", presenter.ui.value.dueEdit?.text)
        // 重送後雲端沒有再前進（receipt.revision == 補拉後的 4）：重試按下就送出，先裝好回執再按。
        sendOverride = { mutation ->
            Receipt.newBuilder().apply {
                workspaceId = "ws_test"
                this.mutation = mutationRef {
                    workspaceId = "ws_test"
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = ReceiptStatus.RECEIPT_STATUS_APPLIED
                revision = 4L
            }.build()
        }

        presenter.submitDue()
        // 在同一畫面等：重送回同一版，卡片回到一般顯示，不能標成「已改好」把別台的 2026-12-20 說成 Missy 讀成。
        awaitCondition {
            presenter.ui.value.dueEdit == null &&
                presenter.ui.value.due?.dueDateIso == "2026-12-20"
        }
        composeIdle()
        assertNull("版號沒有前進，就不是這次改期限改成的那一版", presenter.ui.value.dueEdit)
        assertEquals("2026-12-20", presenter.ui.value.due?.dueDateIso)
        assertEquals("沒有佇列列", emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
    }

    @Test
    fun `已改好之後別台再改期限會回到一般顯示`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        submit("明天")
        flushAll()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-15" }
        assertEquals("2026-12-15", presenter.ui.value.due?.dueDateIso)

        cloud.todoDueDate = "2026-12-30"
        cloud.todoRevision = 5L
        repository.refreshDraft(cloud.draftId)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-30" }

        assertNull("版本再變就回到一般顯示", presenter.ui.value.dueEdit)
    }

    @Test
    fun `完成被拒絕時不能打開改期限區`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        clock.now += UndoWindow.WINDOW_MS
        cloud.todoRevision = 4L
        repository.flushOnlineTodoActions()
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.REJECTED }

        presenter.openDueEdit()

        assertNull("完成停住時只能處理那一筆，不該打開改期限區", presenter.ui.value.dueEdit)
    }

    @Test
    fun `完成被拒絕時送不出改期限也不會把完成的拒絕算在改期限上`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        val completeId = presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)!!
        clock.now += UndoWindow.WINDOW_MS
        cloud.todoRevision = 4L
        repository.flushOnlineTodoActions()
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.REJECTED }

        presenter.openDueEdit()
        presenter.setDueText("明天")
        presenter.submitDue()
        composeIdle()

        assertEquals("完成被拒時不能多排一筆改期限", 0, vault.legacyWritesForEntity(todoId).size)
        assertNull(presenter.ui.value.dueEdit)
        assertEquals(completeId, presenter.ui.value.due?.sync?.clientMutationId)
    }

    @Test
    fun `被拒絕後按叉等於放棄這次修改，原本期限與提醒都回來`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        presenter.closeDueEdit()

        awaitCondition {
            presenter.ui.value.dueEdit == null && presenter.ui.value.due?.dueDateIso == "2026-12-14"
        }
        assertEquals("2026-12-14", presenter.ui.value.due?.dueDateIso)
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue("原本那天的提醒照樣響", presenter.ui.value.due?.remindAgain == true)
    }

    // ---------------------------------------------------------------- 重開與換件

    @Test
    fun `送出後離開這頁再進來，等待中還是等待、打的字還在`() = runBlocking {
        seed()
        openDuePage()
        submit("下週三")
        awaitEdit(DueEditPhase.Waiting)

        presenter = reopen()
        openDuePage()

        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)
        assertEquals("下週三", presenter.ui.value.dueEdit?.text)
    }

    @Test
    fun `送出後離開這頁再進來，被拒絕還是被拒絕、打的字還在`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        presenter = reopen()
        openDuePage()

        assertEquals(DueEditPhase.Rejected, presenter.ui.value.dueEdit?.phase)
        assertEquals("再看看", presenter.ui.value.dueEdit?.text)
        assertEquals(MutationRejectionUi.INVALID_INPUT, presenter.ui.value.dueEdit?.rejection)
    }

    @Test
    fun `已經改好之後再點進來，照一般期限標籤顯示`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        flushAll()
        awaitEdit(DueEditPhase.Done)

        presenter = reopen()
        openDuePage()

        assertNull("已改好只屬於當時那一次打開", presenter.ui.value.dueEdit)
        assertEquals("2026-12-23", presenter.ui.value.due?.dueDateIso)
    }

    @Test
    fun `已改好後可以再改一次`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        flushAll()
        awaitEdit(DueEditPhase.Done)

        presenter.openDueEdit()

        assertEquals(DueEditPhase.Editing, presenter.ui.value.dueEdit?.phase)
        assertEquals("", presenter.ui.value.dueEdit?.text)
    }

    @Test
    fun `已改好當下按改期限，快照還寫著等待中也開得起來`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        // 送出後這一頁停在「等待中」的快照上。
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.WAITING }

        // 雲端讀懂、佇列清空、卡片換新版號，但畫面還沒收到新的快照。
        flushAll()

        // 使用者看得到的那一頁就是剛才那一頁，直接再按改期限。
        presenter.openDueEdit()

        assertEquals(DueEditPhase.Editing, presenter.ui.value.dueEdit?.phase)
    }

    @Test
    fun `版本衝突重送時送出比畫面先跑完，改期限區不會被收掉、已改好會出現`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        cloud.replyDueDate = "2026-12-24"
        val sendsBefore = cloud.attempts.count { it.field == "due" }
        // ① 換新 base、② 讀回期限照常；③ 用 suspend 閘門停住＝送完了，重試協程還沒回到畫面。
        val hold = gatePull(ahead = 3)
        presenter.submitDue()
        try {
            awaitCondition { gateEnters > 0 }
            // 扣住期間就是 main 版那兩條：畫面已經標已改好、改期限區沒有被收掉。
            awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-24" }
            awaitCondition { presenter.ui.value.dueEdit?.phase == DueEditPhase.Done }
            assertNotNull("扣住期間不能把改期限區收掉", presenter.ui.value.dueEdit)
            assertFalse("斷言當下重試協程要還停著", hold.isCompleted)
            assertEquals("重試只送一筆，不會多送", sendsBefore + 1, cloud.attempts.count { it.field == "due" })
        } finally {
            hold.complete(Unit)
        }
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-24" }
        assertEquals("2026-12-24", presenter.ui.value.due?.dueDateIso)
    }

    @Test
    fun `換帳號時改期限區與打的字不會帶到別的帳號`() = runBlocking {
        seed()
        openDuePage()
        presenter.openDueEdit()
        presenter.setDueText("下週三")
        assertEquals("下週三", presenter.ui.value.dueEdit?.text)

        // 帳號 B：另一個資料庫與雲端。
        val vaultB = com.toptomcruise.missy.v2.data.testVault(clock, taipei)
        val cloudB = ReferenceCloud(draftId = "draft_b").apply {
            todoId = "todo_b"
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2026-12-14"
            todoRevision = 1
        }
        vaultB.saveDraft(cloudB.serverDraft())
        val editorB = DraftEditor(vaultB, cloudB, clock, schedule = {})
        val authB = AuthRepository(cloudB, FakeSession("ws_b"), { _, _ -> "id-b" }, "client-id")
        val repoB = MissyRepository(
            vault = vaultB,
            editor = editorB,
            processor = ProcessingCoordinator(vaultB, cloudB, SegmentUploader(cloudB) { emptyList() }, clock, { "Asia/Taipei" }, {}),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_b",
            deviceId = { "dev_test" },
            auth = authB,
            recovery = RecordingRecovery(TestDatabaseDirs.newDir("due-edit-b-"), vaultB),
            scope = scope,
            zone = { taipei },
            notificationsAllowed = { true },
        )

        presenter.bind(repoB)

        assertNull("換帳號後 dueEdit 必須立刻清掉", presenter.ui.value.dueEdit)
        assertNull("換帳號後 due 必須立刻清掉", presenter.ui.value.due)
        presenter.openTodoById("todo_b")
        awaitCondition { presenter.ui.value.due?.todoId == "todo_b" }
        assertNull("進到帳號 B 的待辦時，帳號 A 打的字與改期限區不能帶過來", presenter.ui.value.dueEdit)
    }

    @Test
    fun `換成另一件待辦，改期限區與打的字不帶過去`() = runBlocking {
        seed()
        val second = "todo_second"
        vault.saveDraft(
            cloud.serverDraft().toBuilder().addTodos(
                todoCard {
                    workspaceId = "ws_test"
                    todoId = second
                    draftId = cloud.draftId
                    text = "另一件待辦"
                    state = TodoState.TODO_STATE_ADDED
                    revision = 1
                    due = todoDue {
                        state = TodoDueState.TODO_DUE_STATE_FIXED
                        dueDate = "2026-12-14"
                    }
                },
            ).build(),
        )
        openDuePage()
        presenter.openDueEdit()
        presenter.setDueText("下週三")

        presenter.openTodoById(second)
        awaitCondition { presenter.ui.value.due?.todoId == second }

        assertNull(presenter.ui.value.dueEdit)
    }

    @Test
    fun `改期成功後提醒改成新日期，舊日期的不再排`() = runBlocking {
        seed(replyDue = "2026-12-15")
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { taipei }, { true })
        coordinator.run()
        assertEquals("原本今天 07:30 排著", reminderAt(14), alarms.at)

        openDuePage()
        submit("明天")
        flushAll()
        awaitEdit(DueEditPhase.Done)
        coordinator.run()

        assertEquals("鬧鐘改到新期限", reminderAt(15), alarms.at)
        assertEquals(
            listOf(DueReminderRecord(todoId, "2026-12-15", DueReminderState.PENDING)),
            vault.dueReminders(),
        )
        assertTrue(notifier.visible.values.none { notice -> notice.due.any { it.dueDate == "2026-12-14" } })
    }

    @Test
    fun `07_30 前送出、還沒讀懂時原本期限照樣響一次`() = runBlocking {
        seed(replyDue = "2026-12-23")
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { taipei }, { true })
        coordinator.run()

        openDuePage()
        submit("下週三")
        clock.now = at(7, 30)
        coordinator.run()

        assertEquals(listOf(todoId), notifier.delivered)
    }

    // ---------------------------------------------------------------- 版本衝突、離線與重試

    @Test
    fun `版本衝突後離線按送出再連線，只能重試原本那一筆，不能排第二筆`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)
        assertEquals(MutationRejectionUi.VERSION_CONFLICT, presenter.ui.value.dueEdit?.rejection)

        // 離線按送出，再連上網按送出：要重試原本衝突那一筆，不能在衝突後面多排第二筆。
        network.setOnline(false)
        awaitCondition { !presenter.ui.value.sync.online }
        presenter.submitDue()
        composeIdle()

        // 離線按送出：什麼都沒送出去，也沒有多一筆。
        val sentBefore = cloud.attempts.count { it.field == "due" }
        assertEquals(
            "離線按送出不能送出任何東西（目前送過 ${cloud.attempts.map { it.field to it.clientMutationId }}）",
            1,
            sentBefore,
        )
        assertEquals("連網送出沒有佇列列", emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))

        network.setOnline(true)
        awaitCondition { presenter.ui.value.sync.online }
        cloud.replyDueDate = "2026-12-24"
        presenter.submitDue()
        composeIdle()

        // 連線後按送出：重試原本那一筆（同一句、新 id），不是另外多送一筆。
        awaitCondition { cloud.attempts.count { it.field == "due" } == 2 }
        awaitEdit(DueEditPhase.Done)
        assertEquals("重試送的是同一句", "下週三", replyTextOf(cloud.attempts.last()))
        assertTrue(
            "重試要換新 id（雲端把拒絕回執存在舊 id 上）",
            cloud.attempts[0].clientMutationId != cloud.attempts[1].clientMutationId,
        )
        assertEquals("重試只換 id 重送同一句，雲端只收下一筆", 1, cloud.appliedIds.size)
        assertEquals("2026-12-24", vault.todo(todoId)?.due?.dueDate)
    }

    @Test
    fun `版本衝突後離線按送出，還是不能改字`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        network.setOnline(false)
        awaitCondition { !presenter.ui.value.sync.online }
        presenter.submitDue()
        composeIdle()

        presenter.setDueText("下週一")
        composeIdle()

        assertEquals("版本衝突離線後仍不可改字", "下週三", presenter.ui.value.dueEdit?.text)
    }

    @Test
    fun `被拒絕後離線按送出再按叉，還是要放棄那一筆`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        network.setOnline(false)
        awaitCondition { !presenter.ui.value.sync.online }
        presenter.submitDue()
        composeIdle()

        presenter.closeDueEdit()
        composeIdle()

        assertTrue(
            "按叉放棄必須刪掉被拒絕的修改，不能留孤兒在佇列裡（rows=${vault.legacyWritesForEntity(todoId).size}）",
            vault.legacyWritesForEntity(todoId).isEmpty(),
        )
    }

    @Test
    fun `已改好當下按完成，快照還寫著等待中也要按得下去`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.WAITING }

        // 雲端已讀懂、佇列已清空、卡片換到新版號，但畫面快照還沒換過來。
        flushAll()

        val completeId = presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        assertNotNull("佇列已清空時按完成不能被舊快照吃掉", completeId)
        // 票 #87：按下去只先動畫面，滿 4 秒才送；按得下去就是資料層收下了。
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)?.state)
        assertTrue("連網送出不寫佇列", vault.legacyWritesForEntity(todoId).isEmpty())
    }

    @Test
    fun `版本衝突重試被回看不懂後改字再送，舊重試晚回來不會蓋掉新一筆`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        // 重試先補拉（別台推進到 rev 5），送出還是看不懂；接著送達後那趟補拉停在閘門上，
        // 重試協程還沒回到畫面。
        cloud.replyDueDate = null
        onBeforeGetDraft = {
            onBeforeGetDraft = null
            cloud.todoRevision = 5
            cloud.todoDueDate = "2026-12-22"
        }
        val lateRetry = gatePullAfterSend()
        sendOverride = { mutation ->
            armSendGate()
            cloud.sendMutation(mutation)
        }
        presenter.submitDue()

        awaitCondition {
            presenter.ui.value.dueEdit?.phase == DueEditPhase.Rejected &&
                presenter.ui.value.dueEdit?.rejection == MutationRejectionUi.INVALID_INPUT &&
                presenter.ui.value.due?.dueDateIso == "2026-12-22"
        }

        // 使用者改字再送新的一筆（base 是補拉後的 5）。先確認舊的重試真的還停在補拉上。
        cloud.replyDueDate = "2026-12-25"
        presenter.setDueText("下週一")
        presenter.submitDue()
        awaitCondition {
            presenter.ui.value.dueEdit?.phase == DueEditPhase.Waiting &&
                presenter.ui.value.dueEdit?.text == "下週一"
        }
        assertTrue("舊的重試要真的還停在補拉上，新一筆才是在它前面送出的", gateEnters > 0)

        // 舊的重試協程現在才回到畫面，帶著舊的 base 5：不能蓋掉新一筆。
        lateRetry.complete(Unit)
        composeIdle()

        flushAll()
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-25" }
        composeIdle()

        assertEquals(
            "新一筆改期限成功後要標已改好，不能被舊重試的 base 蓋掉",
            DueEditPhase.Done,
            presenter.ui.value.dueEdit?.phase,
        )
    }

    @Test
    fun `版本衝突重試途中離開再重進，雲端回同一版不標已改好`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        submit("明天")
        cloud.todoDueDate = "2026-12-20"
        cloud.todoRevision = 4L
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        // 讓重送回同一版（rev 4）。
        sendOverride = { mutation ->
            Receipt.newBuilder().apply {
                workspaceId = "ws_test"
                this.mutation = mutationRef {
                    workspaceId = "ws_test"
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = ReceiptStatus.RECEIPT_STATUS_APPLIED
                revision = 4L
            }.build()
        }
        val pulling = gatePull(ahead = 1)
        presenter.submitDue()
        // 重試真的進到補拉才繼續（否則下面的「等待中」是空的）。
        awaitCondition { draftPulls.get() >= gatedPull }

        // 重試還在補拉途中，使用者離開再重新打開同一件待辦。
        presenter.backHome()
        openDuePage()
        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)

        // 放行補拉：重試拿到的仍是同一版（rev 4），不能把別台的 2026-12-20 說成這次改期限讀懂的。
        pulling.complete(Unit)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-20" }
        composeIdle()
        assertNull("雲端回同一版（rev 4）不能拿舊版號當 base 誤標成已改好", presenter.ui.value.dueEdit)
        assertEquals("沒有佇列列", emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
    }

    @Test
    fun `版本衝突重試送出後補拉失敗，改期限區不會卡在等待`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        cloud.replyDueDate = "2026-12-24"
        // ① 換新 base、② 回執後讀回期限照常；③（補拉記號）用 suspend 閘門停住。
        // 不能用阻塞 latch：重試跑在 Main.immediate，會把測試執行緒一起卡住，斷言等於空的。
        val hold = gatePull(ahead = 3)
        presenter.submitDue()
        try {
            awaitCondition { gateEnters > 0 }
            // 第三趟補拉還沒回來，回執已經讀回來了：這一刻就要標成已送達。
            awaitCondition {
                presenter.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED &&
                    presenter.ui.value.due?.dueDateIso == "2026-12-24"
            }
            assertFalse("斷言當下第三趟補拉要還沒回來", hold.isCompleted)
        } finally {
            hold.completeExceptionally(ApiException.network(java.io.IOException("補拉暫時斷線")))
        }
        composeIdle()
        assertEquals(
            "回執已送達、後來那趟補拉失敗，畫面也不能卡在等待",
            DueEditPhase.Done,
            presenter.ui.value.dueEdit?.phase,
        )
    }

    @Test
    fun `背景送出在補拉途中被取消，重進這件待辦不會卡在等待`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        cloud.replyDueDate = "2026-12-24"
        // 第③趟（送達後的補拉記號）被系統停掉：回執早已在收掉那一筆的同一個交易記下。
        val getCount = AtomicInteger(0)
        onBeforeGetDraft = {
            if (getCount.incrementAndGet() == 3) throw CancellationException("Worker 被系統停掉")
        }

        presenter.submitDue()
        awaitCondition { repository.dueReplyState(todoId) is DueReplyState.Settled }
        composeIdle()

        assertEquals("沒有佇列列", emptyList<PendingMutation>(), vault.legacyWritesForEntity(todoId))
        assertEquals("2026-12-24", vault.todo(todoId)?.due?.dueDate)

        // 使用者離開再重進：資料層已經記下這一筆，不能再鎖在等待。
        presenter.backHome()
        openDuePage()
        composeIdle()

        assertNotEquals(
            "佇列已空且期限已更新，重開這頁不該卡在等待",
            DueEditPhase.Waiting,
            presenter.ui.value.dueEdit?.phase,
        )
    }

    @Test
    fun `另一件待辦的重試晚回來，不會蓋掉這件的已改好`() = runBlocking {
        val rig = TwoTodoRig()
        vault = rig.vault
        editor = rig.editor
        sender = rig.sender
        auth = rig.auth
        repository = rig.repository
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        presenter = T1Presenter(rig.repository, rig.auth, context, presenterScope)

        // 待辦 A 先撞版本衝突，停在被拒絕。
        openDuePage()
        submit("下週三")
        rig.conflict(rig.first)
        flushAll()
        awaitEdit(DueEditPhase.Rejected)

        // 使用者切到待辦 B 送出「後天」：B 在佇列上等。
        presenter.openTodoById(rig.second)
        awaitCondition { presenter.ui.value.due?.todoId == rig.second }
        // 雲端把「後天」讀成 2026-12-16。
        rig.secondReplyDue = "2026-12-16"
        submit("後天")
        awaitEdit(DueEditPhase.Waiting)

        // A 的重試換了新 id 排進佇列：它的收尾不得把 B 的紀錄蓋掉。
        val rejectedA = (rig.repository.dueReplyState(rig.first) as DueReplyState.Rejected).clientMutationId
        val outcome = rig.repository.retryRejected(rejectedA)
        assertTrue("A 的重試要排得進去", outcome is RetryOutcome.Retried)

        flushAll()
        awaitCondition {
            rig.repository.dueReplyState(rig.first) is DueReplyState.Settled &&
                rig.repository.dueReplyState(rig.second) is DueReplyState.Settled
        }
        composeIdle()

        assertEquals("B 的期限要換成雲端讀懂的", "2026-12-16", presenter.ui.value.due?.dueDateIso)
        assertEquals(
            "A 的重試收尾不得蓋掉 B，B 送出成功後要顯示已改好",
            DueEditPhase.Done,
            presenter.ui.value.dueEdit?.phase,
        )
        rig.close()
    }

    @Test
    fun `兩件待辦隨機交錯送出衝突重試與切換，佇列清空後已收下的那件不會停在等待`() = runBlocking {
        val sequences = 200
        val firstSeed = 20_261_215L
        val texts = listOf("後天", "下週三", "看不出")
        val violations = mutableListOf<String>()

        for (index in 0 until sequences) {
            val seed = firstSeed + index
            val log = mutableListOf<String>()
            val rig = TwoTodoRig()
            try {
                val random = Random(seed)
                repeat(8 + random.nextInt(5)) {
                    when (random.nextInt(12)) {
                        0 -> { log += "submitA"; rig.submit(rig.first, texts[random.nextInt(texts.size)]) }
                        1 -> { log += "submitB"; rig.submit(rig.second, texts[random.nextInt(texts.size)]) }
                        2 -> { log += "conflictA"; rig.conflict(rig.first) }
                        3 -> { log += "conflictB"; rig.conflict(rig.second) }
                        4 -> log += "retry=" + (rig.retryOne()?.let { it::class.simpleName } ?: "none")
                        5 -> { rig.failGetOnce = true; log += "pullFail" }
                        6 -> { rig.cancelGetOnce = true; log += "pullCancel" }
                        7 -> { log += "switch=" + if (random.nextBoolean()) "A" else "B"; rig.switchTo(if (log.last().endsWith("A")) rig.first else rig.second) }
                        8 -> { log += "leave"; rig.leave() }
                        // 刪列之後的那一趟補拉才失敗／被取消：回執必須在這之前就記下。
                        9 -> { rig.failAfterResolve = true; log += "pullFailAfterResolve" }
                        10 -> { rig.cancelAfterResolve = true; log += "pullCancelAfterResolve" }
                        else -> { log += "flush"; rig.pump() }
                    }
                    rig.pump()
                }

                // 收尾前先看「雲端明確拒絕、那一筆還停著等使用者按重試」：畫面要說被拒，
                // 而且是被雲端那一個原因拒絕。收尾會把這一筆解掉（再送一次或收成 None），之後就看不到這一種。
                for ((todo, name) in listOf(rig.first to "A", rig.second to "B")) {
                    val action = rig.editor.onlineTodoAction(todo) ?: continue
                    if (action.phase != OnlineActionPhase.FAILED) continue
                    val failed = rig.sent.lastOrNull { it.todoId == todo } ?: continue
                    if (failed.applied || failed.rejection == null) continue
                    val state = rig.repository.dueReplyState(todo)
                    if (state !is DueReplyState.Rejected ||
                        state.text != failed.text ||
                        state.rejection != failed.rejection
                    ) {
                        violations += "序列 $index（seed $seed）$name 明確被拒（${failed.text}／${failed.rejection}）" +
                            "畫面卻是 $state last=$failed：${log.joinToString(" ")}"
                    }
                }
                rig.settle()

                for ((todo, name) in listOf(rig.first to "A", rig.second to "B")) {
                    // 佇列已空＝沒有等送的舊列，也沒有還在路上的連網動作。
                    if (rig.vault.legacyWritesForEntity(todo).isNotEmpty()) continue
                    if (rig.editor.onlineTodoAction(todo) != null) continue
                    val submitted = if (todo == rig.first) rig.submittedFirst else rig.submittedSecond
                    val state = rig.repository.dueReplyState(todo)
                    if (submitted == 0 && state != DueReplyState.None) {
                        violations += "序列 $index（seed $seed）$name 沒送出過卻是 $state：${log.joinToString(" ")}"
                    }
                    if (submitted == 0) continue
                    // 送出去過、而且沒有任何東西還在路上：狀態要跟「雲端真的收到什麼」對得上。
                    // 不是只排除 Waiting——那會同時放過「成功卻不是已改好」與「被拒卻沒有被拒」。
                    val last = rig.sent.lastOrNull { it.todoId == todo }
                    val where = "序列 $index（seed $seed）$name 佇列已空 state=$state" +
                        " 最後一次送出=$last record=${rig.repository.dueReplies.value[todo]}" +
                        " rev=${rig.vault.todo(todo)?.revision}：${log.joinToString(" ")}"
                    when {
                        last == null -> violations += "$where（送出去過卻沒有送出紀錄）"
                        // 雲端收下了：只能是已改好，而且標的是雲端讀成的那一句。
                        last.applied -> {
                            if (state !is DueReplyState.Settled || state.text != last.text) {
                                violations += "$where（雲端收下了，畫面要是 Settled(${last.text})）"
                            }
                        }
                        // 沒有被收下、又沒有東西留在路上（收尾把它解掉了）：這一筆到此為止。
                        // 只留 None 是合法的；Rejected／Settled 都代表畫面還有一筆已經不存在的結果。
                        else -> {
                            if (state != DueReplyState.None) {
                                violations += "$where（沒有被收下、也沒有動作了，只會是 None）"
                            }
                        }
                    }
                }
            } finally {
                rig.close()
            }
        }

        assertTrue(violations.joinToString("\n"), violations.isEmpty())
    }

    // ---------------------------------------------------------------- 測試資料

    private fun replyTextOf(row: PendingMutation): String? = runCatching {
        com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(row.bodyJson, it) }
            .build().replyText
    }.getOrNull()

    private fun seed(dueDate: String = "2026-12-14", replyDue: String? = "2026-12-23") {
        cloud.todoDueDate = dueDate
        cloud.replyDueDate = replyDue
        vault.saveDraft(cloud.serverDraft())
    }

    private fun openDuePage() {
        presenter.openTodoById(todoId)
        awaitCondition { presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.due?.todoId == todoId }
    }

    private fun submit(text: String) {
        presenter.openDueEdit()
        presenter.setDueText(text)
        presenter.submitDue()
    }

    /**
     * 票 #108：改期限回覆是連網送出，按下先放 4 秒復原窗。送出的順序照 Worker：
     * 先送連網動作（回覆），再送升級前留在佇列的舊列。
     */
    /**
     * 讓「從現在算起第 [ahead] 趟」的 getDraft 停在閘門上，回傳放行用的 Deferred。
     * 重試與送出都跑在協程裡，用 suspend 閘門停住它，才不會把主執行緒一起卡住。
     */
    private fun gatePull(ahead: Int = 1): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        gatedPull = draftPulls.get() + ahead
        draftGate = gate
        return gate
    }

    /** 送出之後的每一趟補拉都停在閘門上（＝送出比畫面先跑完）；回傳放行用的 Deferred。 */
    private fun gatePullAfterSend(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        sendGate = gate
        return gate
    }

    /** 送出的那一刻才開閘門：這之前的那趟補拉（換新 base）照常跑完。 */
    private fun armSendGate() {
        sendGate?.let { gate ->
            draftGate = gate
            gatePullsAfterSend = true
            sendGate = null
        }
    }

    private suspend fun flushAll() {
        clock.now += UndoWindow.WINDOW_MS
        repository.flushOnlineTodoActions()
        sender.drain()
    }

    private fun reopen(): T1Presenter {
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        return T1Presenter(repository, auth, context, presenterScope)
    }

    private fun awaitEdit(phase: DueEditPhase) = awaitCondition { presenter.ui.value.dueEdit?.phase == phase }

    private fun composeIdle() {
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun awaitCondition(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun at(hour: Int, minute: Int, day: Int = 14): Long =
        java.time.ZonedDateTime.of(
            java.time.LocalDate.of(2026, 12, day),
            java.time.LocalTime.of(hour, minute),
            taipei,
        ).toInstant().toEpochMilli()

    private fun reminderAt(day: Int): Long = at(DueReminder.HOUR, DueReminder.MINUTE, day)

    /**
     * 兩件待辦的資料層：待辦 A 走 ReferenceCloud 真正的讀懂邏輯，待辦 B 由這裡維護版號與期限。
     * 每個情境一份（含自己的 scope），結束時 [close] 收掉。
     */
    private inner class TwoTodoRig {
        val first = todoId
        val second = "todo_second"
        val vault = com.toptomcruise.missy.v2.data.testVault(clock, taipei)
        val cloud = ReferenceCloud().apply {
            todoId = first
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2026-12-14"
            todoRevision = 3
            replyDueDate = "2026-12-23"
        }
        var secondRevision = 1L
        var secondDue = "2026-12-14"
        var secondReplyDue: String? = "2026-12-23"
        var failGetOnce = false
        var cancelGetOnce = false
        /** 收下回執後第二趟 getDraft（第一趟是刪列前的補拉，第二趟是刪列後的 refreshIfMarkedAndIdle）。 */
        var failAfterResolve = false
        var cancelAfterResolve = false
        private var getsSinceSend = 0
        var submittedFirst = 0
        var submittedSecond = 0

        /** 假雲端真的收到什麼：每一次送出的結果（外部系統收到什麼就是行為，不看內部佇列）。 */
        val sent = mutableListOf<SentMutation>()
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        fun draft(): Draft = cloud.serverDraft().toBuilder().addTodos(secondCard()).build()

        private fun secondCard(): TodoCard = todoCard {
            workspaceId = "ws_test"
            todoId = second
            draftId = cloud.draftId
            text = "第二件待辦"
            state = TodoState.TODO_STATE_ADDED
            revision = secondRevision
            due = todoDue {
                state = TodoDueState.TODO_DUE_STATE_FIXED
                dueDate = secondDue
            }
        }

        val api: CloudApi = object : CloudApi by cloud {
            override suspend fun getDraft(draftId: String): Draft {
                getsSinceSend += 1
                if (getsSinceSend == 2 && failAfterResolve) {
                    failAfterResolve = false
                    throw java.io.IOException("刪列後補拉失敗")
                }
                if (getsSinceSend == 2 && cancelAfterResolve) {
                    cancelAfterResolve = false
                    throw CancellationException("刪列後補拉途中 Worker 被系統停掉")
                }
                if (failGetOnce) {
                    failGetOnce = false
                    throw java.io.IOException("補拉失敗")
                }
                if (cancelGetOnce) {
                    cancelGetOnce = false
                    throw CancellationException("Worker 被系統停掉")
                }
                return draft()
            }

            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                getsSinceSend = 0
                val text = com.toptomcruise.missy.v2.TodoAction.newBuilder()
                    .also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().replyText
                val retried = sent.any { it.id == mutation.clientMutationId }
                val receipt = try {
                    if (mutation.entityId != second) cloud.sendMutation(mutation) else sendSecond(mutation)
                } catch (error: ApiException) {
                    sent += SentMutation(
                        todoId = mutation.entityId,
                        id = mutation.clientMutationId,
                        text = text,
                        applied = false,
                        rejection = if (error.retryable) null else MutationRejection.of(error.code),
                        retried = retried,
                    )
                    throw error
                }
                sent += SentMutation(
                    todoId = mutation.entityId,
                    id = mutation.clientMutationId,
                    text = text,
                    applied = receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED,
                    rejection = if (receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
                        MutationRejection.VERSION_CONFLICT
                    } else {
                        null
                    },
                    retried = retried,
                )
                return receipt
            }
        }

        private fun sendSecond(mutation: PendingMutation): Receipt {
            val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            if (mutation.baseRevision != secondRevision) {
                return receiptOf(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, secondRevision)
            }
            check(action.kind == TodoActionKind.TODO_ACTION_KIND_REPLY) { "第二件只做改期限" }
            val due = secondReplyDue ?: throw ApiException("bad_request", 400, "看不出回覆裡的期限")
            secondDue = due
            secondRevision += 1
            return receiptOf(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, secondRevision)
        }

        private fun receiptOf(mutation: PendingMutation, status: ReceiptStatus, revision: Long): Receipt = Receipt.newBuilder().apply {
            workspaceId = "ws_test"
            this.mutation = mutationRef {
                workspaceId = "ws_test"
                clientMutationId = mutation.clientMutationId
                entityId = mutation.entityId
                baseRevision = mutation.baseRevision
            }
            this.status = status
            this.revision = revision
        }.build()

        val editor = DraftEditor(vault, api, clock, schedule = {})
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onUnknown = { mutation -> editor.onUnknown(mutation) },
        )
        val auth = AuthRepository(api, FakeSession("ws_test"), { _, _ -> "id-token" }, "client-id")
        val repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(vault, api, SegmentUploader(api) { emptyList() }, clock, { "Asia/Taipei" }, {}),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(TestDatabaseDirs.newDir("due-edit-prop-"), vault),
            scope = scope,
            zone = { taipei },
            notificationsAllowed = { true },
        )

        val presenter = T1Presenter(repository, auth, context, presenterScope)

        init {
            vault.saveDraft(draft())
        }

        /** 使用者切到另一件待辦：只是換一頁看，資料層不能因此改變。 */
        fun switchTo(todo: String) {
            presenter.openTodoById(todo)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        /** 使用者離開這頁再回來。 */
        fun leave() {
            presenter.backHome()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        }

        fun submit(todo: String, text: String) {
            if (todo == second) {
                secondReplyDue = if (text == "看不出") {
                    null
                } else {
                    when (text) {
                        "後天" -> "2026-12-16"
                        "下週三" -> "2026-12-23"
                        else -> "2026-12-24"
                    }
                }
            }
            repository.todoAction(todo, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = text)
            if (todo == first) submittedFirst += 1 else submittedSecond += 1
        }

        fun conflict(todo: String) {
            if (todo == first) {
                cloud.todoRevision += 1
                cloud.todoDueDate = "2026-12-20"
            } else {
                secondRevision += 1
                secondDue = "2026-12-20"
            }
        }

        suspend fun retryOne(): RetryOutcome? {
            val row = vault.legacyWrites().firstOrNull { it.status == LegacyWriteStatus.REJECTED }
            if (row != null) return runCatching { repository.retryRejected(row.clientMutationId) }.getOrNull()
            val online = listOf(first, second)
                .mapNotNull { editor.onlineTodoAction(it) }
                .firstOrNull { it.phase == OnlineActionPhase.FAILED }
                ?: return null
            return runCatching { repository.retryRejected(online.clientMutationId) }.getOrNull()
        }

        /** 這個 rig 自己的資料入口：連網動作只存在這一組 editor 的記憶體，別組的 flush 看不到。 */
        suspend fun pump() {
            clock.now += UndoWindow.WINDOW_MS
            runCatching { repository.flushOnlineTodoActions() }
            runCatching { sender.drain() }
        }

        /** 收尾：能送就送、被拒絕就重試一次，還送不出去就放棄，讓每個序列都在佇列清空後受檢。 */
        suspend fun settle() {
            repeat(3) { pump() }
            for (row in vault.legacyWrites().filter { it.status == LegacyWriteStatus.REJECTED }) {
                if (runCatching { repository.retryRejected(row.clientMutationId) }.getOrNull() is RetryOutcome.Retried) {
                    pump()
                }
            }
            for (action in listOf(first, second).mapNotNull { editor.onlineTodoAction(it) }
                .filter { it.phase == OnlineActionPhase.FAILED }) {
                if (runCatching { repository.retryRejected(action.clientMutationId) }.getOrNull() is RetryOutcome.Retried) {
                    pump()
                }
            }
            repeat(3) { pump() }
        }

        fun close() {
            presenterScope.cancel()
            scope.cancel()
        }
    }

/** 假的雲端真的收到哪一筆、結果是什麼：屬性測試用它把畫面狀態釘在外部世界的結果上。 */
private data class SentMutation(
    val todoId: String,
    val id: String,
    val text: String,
    val applied: Boolean,
    val rejection: MutationRejection?,
    val retried: Boolean,
)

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

    private class FakeNotifier : DueReminderNotifier {
        val delivered = mutableListOf<String>()
        val visible = mutableMapOf<String, MorningNotice>()
        override fun notify(notice: MorningNotice) {
            delivered += notice.due.map { it.todoId } - visible[notice.day]?.due?.map { it.todoId }.orEmpty().toSet()
            visible.clear()
            visible[notice.day] = notice
        }

        override fun showing(day: String): Boolean = day in visible

        override fun dismiss(day: String) {
            visible.remove(day)
        }
    }

    private class FakeAlarms : DueReminderAlarms {
        var at: Long? = null
        override fun scheduleAt(epochMs: Long) {
            at = epochMs
        }

        override fun cancel() {
            at = null
        }
    }
}
