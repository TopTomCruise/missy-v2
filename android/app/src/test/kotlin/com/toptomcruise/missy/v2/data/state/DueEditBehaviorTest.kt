package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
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
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.domain.DueReminderRecord
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.domain.DueReminderKey
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationSender
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.CloudApi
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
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
    private var sendOverride: (suspend (PendingMutation) -> Receipt?)? = null
    /** 資料層排好一筆要送出的那一刻會呼叫一次（送出比畫面先跑完的情境要靠它卡住協程）。 */
    private var onSchedule: (() -> Unit)? = null

    private lateinit var vault: Vault
    private lateinit var cloud: ReferenceCloud
    private lateinit var api: CloudApi
    private lateinit var auth: AuthRepository
    private lateinit var editor: DraftEditor
    private lateinit var sender: MutationSender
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
                onBeforeGetDraft?.invoke()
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
        sender = MutationSender(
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
        assertTrue(vault.mutations().isEmpty())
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
        assertEquals(1, vault.mutationsForEntity(todoId).size)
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

        assertEquals(1, vault.mutationsForEntity(todoId).size)
        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)
    }

    @Test
    fun `讀懂後換上新日期、標已改好並說哪天再提醒`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()

        submit("下週三")
        sender.flush()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-23" }

        val edit = presenter.ui.value.dueEdit!!
        assertEquals(DueEditPhase.Done, edit.phase)
        assertEquals("2026-12-23", presenter.ui.value.due?.dueDateIso)
        assertTrue("未來的新期限那天會再響一次", presenter.ui.value.due!!.remindAgain)
        assertTrue(vault.mutations().isEmpty())
        assertTrue("補拉後本機期限真的換了", reschedules > 0)
    }

    @Test
    fun `讀成同一天而且那天已經響過，不再寫再提醒一次`() = runBlocking {
        clock.now = at(8, 0)
        seed(replyDue = "2026-12-14")
        vault.putDueReminder(todoId, "2026-12-14", DueReminderState.SHOWN)
        openDuePage()

        submit("今天")
        sender.flush()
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
        sender.flush()
        awaitEdit(DueEditPhase.Done)

        assertFalse(presenter.ui.value.due!!.remindAgain)
    }

    @Test
    fun `改成過去不補響`() = runBlocking {
        clock.now = at(8, 0)
        seed(replyDue = "2026-12-13")
        openDuePage()

        submit("昨天")
        sender.flush()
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
        sender.flush()
        awaitEdit(DueEditPhase.Done)

        assertEquals("2026-12-23", vault.todo(todoId)!!.due.dueDate)
        assertFalse(presenter.ui.value.due!!.remindAgain)
    }

    @Test
    fun `看不懂時原地保留文字，期限不變`() = runBlocking {
        seed(replyDue = null)
        openDuePage()

        submit("再看看")
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        val edit = presenter.ui.value.dueEdit!!
        assertEquals("再看看", edit.text)
        assertEquals(MutationRejectionUi.INVALID_INPUT, edit.rejection)
        assertNotNull(edit.rejectedMutationId)
        assertEquals("2026-12-14", presenter.ui.value.due?.dueDateIso)
        assertEquals(1, vault.mutationsForEntity(todoId).count { it.status == MutationStatus.REJECTED })
    }

    @Test
    fun `看不懂後改字再送會用新的字並成功`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        cloud.replyDueDate = "2026-12-21"
        presenter.setDueText("下週一")
        presenter.submitDue()
        sender.flush()
        awaitEdit(DueEditPhase.Done)
        awaitCondition { presenter.ui.value.due?.dueDateIso == "2026-12-21" }

        assertEquals("2026-12-21", presenter.ui.value.due?.dueDateIso)
        assertEquals(
            listOf("再看看", "下週一"),
            cloud.attempts.filter { it.kind == com.toptomcruise.missy.v2.data.draft.MutationKind.TODO_ACTION }
                .mapNotNull { row ->
                    com.toptomcruise.missy.v2.TodoAction.newBuilder()
                        .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(row.bodyJson, it) }
                        .build().replyText
                },
        )
        assertTrue(vault.mutations().isEmpty())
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
        assertTrue(vault.mutations().isEmpty())

        network.setOnline(true)
        presenter.submitDue()
        awaitEdit(DueEditPhase.Waiting)
        assertEquals(1, vault.mutationsForEntity(todoId).size)
    }

    // ---------------------------------------------------------------- 佇列與拒絕

    @Test
    fun `等待改期限時不能再排完成`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")

        // 一張卡同一時間只讓一筆改動在路上：等待中被拒絕前，完成都先不排。
        assertNull("等待改期限時完成要收起", presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        assertEquals(1, vault.mutationsForEntity(todoId).size)

        sender.flush()
        awaitEdit(DueEditPhase.Rejected)
        assertNull("被拒絕時先處理那一筆，不能另外排完成", presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
        assertEquals(1, vault.mutationsForEntity(todoId).size)
        assertEquals("文字還在", "再看看", presenter.ui.value.dueEdit?.text)
    }

    @Test
    fun `版本衝突時不能改字送出重送原本那句`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)
        assertEquals(MutationRejectionUi.VERSION_CONFLICT, presenter.ui.value.dueEdit?.rejection)

        // 版本衝突不能改字：唯讀顯示被拒絕的那一句。
        presenter.setDueText("下週一")
        assertEquals("下週三", presenter.ui.value.dueEdit?.text)

        // 送出鍵就是現有的重試：補拉最新版後用同一句再送一次。
        cloud.replyDueDate = "2026-12-24"
        presenter.submitDue()
        awaitCondition {
            vault.mutationsForEntity(todoId).any { it.status == MutationStatus.PENDING && replyTextOf(it) == "下週三" }
        }
        composeIdle()
        sender.flush()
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
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        presenter.closeDueEdit()
        awaitCondition {
            presenter.ui.value.dueEdit == null &&
                presenter.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED &&
                presenter.ui.value.due?.dueDateIso == "2026-12-20"
        }
        assertTrue(vault.mutations().isEmpty())

        // 放棄後回到最新內容，重新打開就可以打新的字。
        presenter.openDueEdit()
        presenter.setDueText("下週一")
        assertEquals("下週一", presenter.ui.value.dueEdit?.text)
        cloud.replyDueDate = "2026-12-21"
        presenter.submitDue()
        awaitCondition {
            vault.mutationsForEntity(todoId).any { it.status == MutationStatus.PENDING && replyTextOf(it) == "下週一" }
        }
        composeIdle()
        sender.flush()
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
        sender.flush()
        awaitCondition {
            vault.mutationsForEntity(todoId).isEmpty() && presenter.ui.value.due?.dueDateIso == "2026-12-30"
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
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        // 衝突不能改字；送出鍵重送原本那句「明天」，補拉後的 base 是 4。
        presenter.setDueText("下週一")
        assertEquals("不能改字", "明天", presenter.ui.value.dueEdit?.text)
        presenter.submitDue()
        awaitCondition {
            vault.mutationsForEntity(todoId).any { it.status == MutationStatus.PENDING && replyTextOf(it) == "明天" }
        }
        composeIdle()
        // 重送後雲端沒有再前進（receipt.revision == 補拉後的 4）。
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

        sender.flush()
        // 在同一畫面等：重送回同一版，卡片回到一般顯示，不能標成「已改好」把別台的 2026-12-20 說成 Missy 讀成。
        awaitCondition {
            vault.mutationsForEntity(todoId).isEmpty() &&
                presenter.ui.value.dueEdit == null &&
                presenter.ui.value.due?.dueDateIso == "2026-12-20"
        }
        composeIdle()
        assertNull("版號沒有前進，就不是這次改期限改成的那一版", presenter.ui.value.dueEdit)
        assertEquals("2026-12-20", presenter.ui.value.due?.dueDateIso)
    }

    @Test
    fun `已改好之後別台再改期限會回到一般顯示`() = runBlocking {
        seed(dueDate = "2026-12-14", replyDue = "2026-12-15")
        openDuePage()
        submit("明天")
        sender.flush()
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
        sender.flush()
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
        sender.flush()
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.REJECTED }

        presenter.openDueEdit()
        presenter.setDueText("明天")
        presenter.submitDue()
        composeIdle()

        assertEquals("不能多排一筆改期限", 1, vault.mutationsForEntity(todoId).size)
        assertEquals(completeId, vault.mutationsForEntity(todoId).single().clientMutationId)
        assertNull(presenter.ui.value.dueEdit)
        assertEquals(completeId, presenter.ui.value.due?.sync?.clientMutationId)
    }

    @Test
    fun `被拒絕後按叉等於放棄這次修改，原本期限與提醒都回來`() = runBlocking {
        seed(replyDue = null)
        openDuePage()
        submit("再看看")
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        presenter.closeDueEdit()

        awaitCondition {
            presenter.ui.value.dueEdit == null && presenter.ui.value.due?.dueDateIso == "2026-12-14"
        }
        assertEquals("2026-12-14", presenter.ui.value.due?.dueDateIso)
        assertTrue(vault.mutations().isEmpty())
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
        sender.flush()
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
        sender.flush()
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
        sender.flush()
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
        sender.flush()

        // 使用者看得到的那一頁就是剛才那一頁，直接再按改期限。
        presenter.openDueEdit()

        assertEquals(DueEditPhase.Editing, presenter.ui.value.dueEdit?.phase)
    }

    @Test
    fun `版本衝突重送時佇列先送掉，改期限區不會被收掉、已改好會出現`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        cloud.replyDueDate = "2026-12-24"
        // 重試一排進佇列就在同一條執行緒上送掉：送出比畫面先跑完，畫面只看到「佇列空了」。
        val queued = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        onSchedule = {
            queued.countDown()
            runBlocking { sender.flush() }
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        presenter.submitDue()
        assertTrue("重試要排進佇列", queued.await(5, java.util.concurrent.TimeUnit.SECONDS))
        // 佇列先空了（送出在 hook 裡就跑完），重試的協程還沒回到畫面：
        // 這一刻還沒有人知道雲端收下了，改期限區要留著、維持等待，不能先標已改好也不能收掉。
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.SYNCED }
        // 佇列先送掉也一樣：資料層看得到這一筆的回執就是已改好，不能停在等待、更不能把區塊收掉。
        awaitCondition { presenter.ui.value.dueEdit?.phase == DueEditPhase.Done }
        assertNotNull("佇列先清空時不能把改期限區收掉", presenter.ui.value.dueEdit)
        release.countDown()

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
        sender.flush()
        awaitEdit(DueEditPhase.Done)
        coordinator.run()

        assertEquals("鬧鐘改到新期限", reminderAt(15), alarms.at)
        assertEquals(
            listOf(DueReminderRecord(todoId, "2026-12-15", DueReminderState.PENDING)),
            vault.dueReminders(),
        )
        assertTrue(notifier.visible.keys.none { it.endsWith("2026-12-14") })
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
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)
        assertEquals(MutationRejectionUi.VERSION_CONFLICT, presenter.ui.value.dueEdit?.rejection)

        // 離線按送出，再連上網按送出：要重試原本衝突那一筆，不能在衝突後面多排第二筆。
        network.setOnline(false)
        awaitCondition { !presenter.ui.value.sync.online }
        presenter.submitDue()
        composeIdle()

        network.setOnline(true)
        awaitCondition { presenter.ui.value.sync.online }
        cloud.replyDueDate = "2026-12-24"
        presenter.submitDue()
        composeIdle()

        val rows = vault.mutationsForEntity(todoId)
        assertEquals(
            "衝突那一筆還沒解決前，佇列不能多一筆（目前 rows=${rows.map { it.status to it.lastError }}）",
            1,
            rows.size,
        )
        awaitCondition { vault.mutationsForEntity(todoId).singleOrNull()?.status == MutationStatus.PENDING }
        sender.flush()
        awaitEdit(DueEditPhase.Done)
        assertEquals("2026-12-24", vault.todo(todoId)?.due?.dueDate)
    }

    @Test
    fun `版本衝突後離線按送出，還是不能改字`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        sender.flush()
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
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        network.setOnline(false)
        awaitCondition { !presenter.ui.value.sync.online }
        presenter.submitDue()
        composeIdle()

        presenter.closeDueEdit()
        composeIdle()

        assertTrue(
            "按叉放棄必須刪掉被拒絕的修改，不能留孤兒在佇列裡（rows=${vault.mutationsForEntity(todoId).size}）",
            vault.mutationsForEntity(todoId).isEmpty(),
        )
    }

    @Test
    fun `已改好當下按完成，快照還寫著等待中也要按得下去`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        awaitCondition { presenter.ui.value.due?.sync?.state == MutationSyncStateUi.WAITING }

        // 雲端已讀懂、佇列已清空、卡片換到新版號，但畫面快照還沒換過來。
        sender.flush()

        val completeId = presenter.todo(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        assertNotNull("佇列已清空時按完成不能被舊快照吃掉", completeId)
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(todoId)?.state)
    }

    @Test
    fun `版本衝突重試被回看不懂後改字再送，舊重試晚回來不會蓋掉新一筆`() = runBlocking {
        seed(replyDue = "2026-12-23")
        openDuePage()
        submit("下週三")
        cloud.todoRevision = 4
        cloud.todoDueDate = "2026-12-20"
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        // 重試那一筆排進佇列後先送出，得到看不懂；接著別台推進到 rev 5 並補拉，
        // 這時 retryRejected 的協程還沒回到畫面。
        cloud.replyDueDate = null
        val queued = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        onSchedule = {
            runBlocking {
                sender.flush()
                cloud.todoRevision = 5
                cloud.todoDueDate = "2026-12-22"
                repository.refreshDraft(cloud.draftId)
            }
            queued.countDown()
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        presenter.submitDue()
        assertTrue(queued.await(5, java.util.concurrent.TimeUnit.SECONDS))

        awaitCondition {
            presenter.ui.value.dueEdit?.phase == DueEditPhase.Rejected &&
                presenter.ui.value.dueEdit?.rejection == MutationRejectionUi.INVALID_INPUT &&
                presenter.ui.value.due?.dueDateIso == "2026-12-22"
        }

        // 使用者改字再送新的一筆（base 是補拉後的 5）。
        cloud.replyDueDate = "2026-12-25"
        presenter.setDueText("下週一")
        presenter.submitDue()
        awaitCondition {
            presenter.ui.value.dueEdit?.phase == DueEditPhase.Waiting &&
                presenter.ui.value.dueEdit?.text == "下週一"
        }

        // 舊的重試協程現在才回到畫面，帶著舊的 base 4：不能蓋掉新一筆。
        release.countDown()
        composeIdle()

        sender.flush()
        awaitCondition {
            vault.mutationsForEntity(todoId).isEmpty() && presenter.ui.value.due?.dueDateIso == "2026-12-25"
        }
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
        sender.flush()
        awaitEdit(DueEditPhase.Rejected)

        val pullStarted = java.util.concurrent.CountDownLatch(1)
        val allowPull = java.util.concurrent.CountDownLatch(1)
        onBeforeGetDraft = {
            onBeforeGetDraft = null
            pullStarted.countDown()
            allowPull.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        presenter.submitDue()
        assertTrue(pullStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))

        // 重試還在補拉途中，使用者離開再重新打開同一件待辦。
        presenter.backHome()
        openDuePage()
        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)

        // 放行補拉，並讓重送回同一版（rev 4）。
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
        allowPull.countDown()
        awaitCondition { vault.mutationsForEntity(todoId).any { it.status == MutationStatus.PENDING } }
        sender.flush()
        awaitCondition {
            vault.mutationsForEntity(todoId).isEmpty() && presenter.ui.value.due?.dueDateIso == "2026-12-20"
        }
        composeIdle()

        assertNull("雲端回同一版（rev 4）不能拿舊版號當 base 誤標成已改好", presenter.ui.value.dueEdit)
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
        val visible = mutableMapOf<String, DueReminderItem>()
        override fun notify(item: DueReminderItem) {
            delivered += item.todoId
            visible["due:${item.todoId}:${item.dueDate}"] = item
        }

        override fun cancel(todoId: String, dueDate: String) {
            visible.remove("due:$todoId:$dueDate")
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
