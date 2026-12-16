package com.toptomcruise.missy.v2.data.state

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationSender
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ui.DueEditPhase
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 改期限紀錄的寫入時機：排進佇列當下就被背景送完、App 重開後佇列才送完，都要看得到已改好。
 * 需要自己組資料層（可插 schedule 與重建整組），所以跟 DueEditBehaviorTest 分開。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class DueEditQueueTimingTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val todoId = "todo_reference"
    private val clock = FixedClock(Instant.parse("2026-12-13T22:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var onSchedule: (() -> Unit)? = null

    private lateinit var vault: Vault
    private lateinit var cloud: ReferenceCloud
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
        onSchedule = null

        vault = com.toptomcruise.missy.v2.data.testVault(clock, taipei)
        cloud = ReferenceCloud().apply {
            todoId = "todo_reference"
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2026-12-14"
            todoRevision = 3
            replyDueDate = "2026-12-23"
        }
        buildStack()
    }

    private fun buildStack() {
        editor = DraftEditor(
            vault,
            cloud,
            clock,
            schedule = {
                onSchedule?.let { hook ->
                    onSchedule = null
                    hook()
                }
            },
        )
        auth = AuthRepository(cloud, FakeSession("ws_test"), { _, _ -> "id-token" }, "client-id")
        sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onUnknown = { mutation -> editor.onUnknown(mutation) },
        )
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(vault, cloud, SegmentUploader(cloud) { emptyList() }, clock, { "Asia/Taipei" }, {}),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(TestDatabaseDirs.newDir("due-queue-timing-"), vault),
            scope = scope,
            zone = { taipei },
            notificationsAllowed = { true },
        )
        presenterScope.cancel()
        presenterScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        presenter = T1Presenter(repository, auth, context, presenterScope)
    }

    @After
    fun tearDown() {
        presenterScope.cancel()
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    /**
     * schedule 一被呼叫就同步送完：紀錄若在 schedule 之後才寫，回執會先到、被當成沒人等的回執丟掉，
     * 接著寫入的紀錄沒有回執版號，畫面讀到 None 把改期限區收掉。
     */
    @Test
    fun `首次改期限在排進佇列當下就被送掉，已改好仍會出現`() = runBlocking {
        vault.saveDraft(cloud.serverDraft())
        openDuePage()

        onSchedule = { runBlocking { sender.flush() } }
        presenter.openDueEdit()
        presenter.setDueText("下週三")
        presenter.submitDue()

        awaitCondition {
            vault.mutationsForEntity(todoId).isEmpty() && presenter.ui.value.due?.dueDateIso == "2026-12-23"
        }
        composeIdle()

        assertEquals(
            "首次改期限在排進佇列當下就送完，資料層必須在 schedule 之前記下紀錄，畫面應顯示已改好",
            DueEditPhase.Done,
            presenter.ui.value.dueEdit?.phase,
        )
    }

    /**
     * App 被系統關掉後重開：
     * 送出「下週三」後整個行程重建（新的 DraftEditor／MissyRepository／T1Presenter，共用同一個 Vault）。
     * 重開進該待辦會看到 Waiting；記憶體裡的紀錄已經沒了，回執必須自己帶得出原文與版號，
     * 不然送出成功後畫面會直接收掉改期限區，「已改好」不會出現。
     */
    @Test
    fun `送出後App被關掉再開，等待中的改期限送出成功後會顯示已改好`() = runBlocking {
        vault.saveDraft(cloud.serverDraft())
        openDuePage()
        presenter.openDueEdit()
        presenter.setDueText("下週三")
        presenter.submitDue()
        awaitCondition { presenter.ui.value.dueEdit?.phase == DueEditPhase.Waiting }

        // 模擬 App 行程被殺重開（共用同一個本機 SQLite Vault，但記憶體裡的 DraftEditor／MissyRepository 全新）
        buildStack()
        openDuePage()
        assertEquals(DueEditPhase.Waiting, presenter.ui.value.dueEdit?.phase)

        sender.flush()
        awaitCondition {
            vault.mutationsForEntity(todoId).isEmpty() && presenter.ui.value.due?.dueDateIso == "2026-12-23"
        }
        composeIdle()

        assertEquals(
            "App 重開後看著等待中的改期限送出成功，應該顯示已改好而非直接收掉",
            DueEditPhase.Done,
            presenter.ui.value.dueEdit?.phase,
        )
    }

    private fun openDuePage() {
        presenter.openTodoById(todoId)
        awaitCondition { presenter.ui.value.screen == T1Screen.Due && presenter.ui.value.due?.todoId == todoId }
    }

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
    }
}
