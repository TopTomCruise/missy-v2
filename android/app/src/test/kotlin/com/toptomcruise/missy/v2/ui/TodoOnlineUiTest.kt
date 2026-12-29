package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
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
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #87 的畫面：沒網路時按鈕變灰、手勢拉不動並閃離線圖示；送出中寫「送出中」；
 * 被拒或斷線回到原狀態只留重試圖示。走真的資料層（Vault／MissyRepository／T1Presenter）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class TodoOnlineUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var cloud: CloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private val workspace = "ws_a"
    private val draftId = "draft_a"
    private val todoId = "todo_a"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        cloud = api
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val auth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("todo-online-ui-")
        repository = MissyRepository(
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
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
        )
        presenter = T1Presenter(repository, auth, context, scope)
        dir.deleteRecursively()
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun 沒網路時完成稍後移除都按不下去手勢也拉不動() {
        seed()
        showDue()

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        // 票 #120：等畫面真的換成離線那一版再斷言；只等旗標會抓到還沒重組的舊畫面。
        compose.awaitCardAction(DUE_CARD, "完成", available = false)
        compose.awaitCardAction(DUE_CARD, "稍後", available = false)
        compose.awaitCardAction(DUE_CARD, "移除", available = false)
        compose.assertCardActionUnavailable(DUE_CARD, "完成")
        compose.assertCardActionUnavailable(DUE_CARD, "稍後")
        compose.assertCardActionUnavailable(DUE_CARD, "移除")
        compose.openTopBarMenu()
        compose.onNodeWithTag("card-menu-item:移除").assertIsNotEnabled()
        compose.onNodeWithTag("card-menu-item:改期限").assertIsNotEnabled()
        // 收起選單再測手勢。
        compose.dismissCardMenu()
        // 改期限列本身仍可開，只有需要連網送出的動作停用。
        compose.onNodeWithTag("due-change").assertIsEnabled()

        // 手勢右滑（完成）拉不動：卡片沒有收起、什麼都沒送、本機也沒改。
        compose.onNodeWithTag("due-swipe").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.onNodeWithTag("due-card-open").assertIsDisplayed()
        assertTrue("沒網路不送任何東西", api.sentMutations.isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)?.state)
        assertEquals("也不進離線佇列", emptyList<PendingMutation>(), vault.legacyWrites())
        // 閃一下離線圖示（不新增說明文字）。
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertTrue(
            "手勢被擋住要閃離線圖示",
            compose.onAllNodes(hasContentDescription("沒有網路")).fetchSemanticsNodes().isNotEmpty(),
        )

        // 連回來按鈕就恢復。
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        compose.awaitCardAction(DUE_CARD, "完成", available = true)
        assertTrue("完成" in compose.cardActions(DUE_CARD))
    }

    @Test
    fun 送出中寫送出中不能再按別的被拒後只留重試圖示() = runBlocking {
        // 送出中：卡住雲端，畫面上只寫「送出中」。
        val gate = CompletableDeferred<Unit>()
        cloud = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                gate.await()
                return api.sendMutation(mutation)
            }
        }
        rebuildAll(cloud)
        seed()
        showDue()
        api.conflictEveryThing = true

        compose.swipeCard(DUE_CARD, right = true)
        compose.waitUntilAtLeastOneExists(hasText("已完成"), 5_000)
        clock.now += 4_000
        val flush = async(Dispatchers.IO) { repository.flushOnlineTodoActions() }
        awaitPresenter { presenter.ui.value.due?.sync?.onlineAction == true }
        compose.waitUntilAtLeastOneExists(hasText("送出中"), 5_000)
        compose.onNodeWithTag("due-card-done").assertIsDisplayed()

        gate.complete(Unit)
        flush.await()
        // 被拒：回到原本狀態，卡上只剩重試圖示。
        awaitPresenter { presenter.ui.value.due?.state == TodoState.TODO_STATE_ADDED }
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)?.state)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())

        val firstId = api.sentMutations.single().clientMutationId
        api.conflictEveryThing = false
        compose.onNodeWithTag("due-card-open").performScrollTo()
        compose.onNode(hasContentDescription("重試")).performClick()
        awaitPresenter(10_000) { repository.hasOnlineTodoAction(firstId).not() }
        compose.waitForIdle()
        assertEquals("重試用同一個 id", listOf(firstId, firstId), api.sentMutations.map { it.clientMutationId })
    }

    /**
     * 票 #171：重試圖示只看 `retrying` 的話，斷網時還亮著，按下去什麼都不會發生。
     * 圖示的可按與資料層 `canRetryRejected` 同一個答案：斷網＝灰，連回來＝亮。
     */
    @Test
    fun retryIconOffline() {
        seed()
        showDue()
        // 被雲端拒一次（版本衝突），卡片回到原狀只留重試。
        api.conflictEveryThing = true
        compose.swipeCard(DUE_CARD, right = true)
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        awaitPresenter { presenter.ui.value.due?.sync?.retryEnabled == true }
        val id = requireNotNull(presenter.ui.value.due?.sync?.clientMutationId)
        compose.awaitEnabled("online-retry:$id")

        network.setOnline(false)
        awaitPresenter { presenter.ui.value.due?.sync?.retryEnabled == false }
        compose.awaitDisabled("online-retry:$id")
        compose.onNodeWithTag("online-retry:$id").assertIsNotEnabled()

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.due?.sync?.retryEnabled == true }
        compose.awaitEnabled("online-retry:$id")
        compose.onNodeWithTag("online-retry:$id").assertIsEnabled()
    }

    /** 票 #329：已加入的稍後後 07:30 照樣提醒，從通知打開的單件頁要能把它完成。 */
    @Test
    fun 剛按稍後收成稍後卡_之後再打開仍是能完成的待辦() {
        seed()
        showDue()
        compose.swipeCard(DUE_CARD, right = false)
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-snoozed"), 5_000)

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitForIdle()
        compose.onNodeWithTag("due-card-snoozed").assertIsDisplayed()
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(todoId)?.state)

        // 點提醒通知走的就是這個入口。
        compose.runOnUiThread { presenter.openTodoById(todoId) }
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-open"), 5_000)
        compose.awaitCardAction(DUE_CARD, "完成", available = true)
        compose.assertCardActionUnavailable(DUE_CARD, "稍後")
    }

    /** 票 #329：07:30 響過、沒點通知，從首頁進去按稍後，那一則要收掉；復原不重跳，同一天不再響。 */
    @Test
    fun 提醒響過沒點_從首頁進去按稍後_通知收掉_復原不重跳() {
        clock.now = Instant.parse("2026-12-13T23:00:00Z").toEpochMilli() // 12月14日 07:00
        val ring = withSystemSurfaces()
        seed()
        ring.run()
        clock.now += 60 * 60_000 // 08:00
        ring.run()
        assertEquals(1, postedNotifications())

        showDue()
        compose.swipeCard(DUE_CARD, right = false)
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-snoozed"), 5_000)
        assertEquals("按下去就收掉，不等雲端", 0, postedNotifications())

        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-open"), 5_000)
        ring.run()
        assertEquals("復原不重新跳出通知", 0, postedNotifications())

        compose.swipeCard(DUE_CARD, right = false)
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        ring.run()
        assertEquals("同一天不再響", 0, postedNotifications())
    }

    /** 07:30 前按的稍後不影響當天的提醒。 */
    @Test
    fun 提醒響之前按稍後_07_30_照樣出現通知() {
        clock.now = Instant.parse("2026-12-13T23:00:00Z").toEpochMilli()
        val ring = withSystemSurfaces()
        seed()
        ring.run()
        requireNotNull(
            repository.todoActionOnline(todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_SNOOZE, clock.now + 10 * 60 * 60_000),
        )
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        clock.now += 60 * 60_000
        ring.run()

        assertEquals(1, postedNotifications())
    }

    // ---------------------------------------------------------------- 測試資料
    /** 接上真的通知列：回傳提醒排程器，資料層收掉通知走的是同一個通知列。 */
    private fun withSystemSurfaces(): com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator {
        val reminders = com.toptomcruise.missy.v2.data.platform.ReminderNotifier(context)
        val alarms = com.toptomcruise.missy.v2.data.reminder.ReminderAlarms(context)
        val surfaces = com.toptomcruise.missy.v2.data.platform.DeviceSurfaces(
            com.toptomcruise.missy.v2.data.platform.DraftNotifier(context),
            reminders,
            alarms,
            com.toptomcruise.missy.v2.data.platform.SurfaceOwnership(
                context.getSharedPreferences("todo_online_ui_surfaces", android.content.Context.MODE_PRIVATE),
            ),
        )
        surfaces.switchTo(workspace)
        rebuildAll(cloud, surfaces)
        return com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator(vault, reminders, alarms, clock, { taipei }, { true })
    }

    private fun postedNotifications(): Int =
        context.getSystemService(android.app.NotificationManager::class.java).activeNotifications.size


    /** 換一個雲端（例如把送出卡住）時，編輯器、資料入口與 presenter 都要跟著重建。 */
    private fun rebuildAll(cloud: CloudApi, surfaces: com.toptomcruise.missy.v2.data.platform.DeviceSurfaces? = null) {
        editor = DraftEditor(vault, cloud, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val auth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("todo-online-ui-")
        repository = MissyRepository(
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
            workspaceId = workspace,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            surfaces = surfaces,
        )
        presenter = T1Presenter(repository, auth, context, scope)
        dir.deleteRecursively()
    }

    private fun showDue() {
        compose.setContent {
            MissyTheme {
                T1App(presenter, onOpenSettings = {})
            }
        }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasTestTag("home-due:$todoId"), 10_000)
        compose.onNodeWithTag("home-due:$todoId").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Due"), 10_000)
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-open"), 10_000)
    }

    private fun seed() {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = workspace,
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
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
            .addTodos(todo())
            .build()
        vault.saveDraft(draft)
        api.draft = draft
    }

    private fun todo(): TodoCard = todoCard {
        workspaceId = this@TodoOnlineUiTest.workspace
        todoId = this@TodoOnlineUiTest.todoId
        draftId = this@TodoOnlineUiTest.draftId
        text = "整理 POS 欄位對照表"
        state = TodoState.TODO_STATE_ADDED
        revision = 1
        due = todoDue {
            state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate = "2026-12-14"
        }
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(text)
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
