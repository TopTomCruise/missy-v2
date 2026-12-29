package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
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
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.DueReplyState
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #108 退修（第 1 條「亮著但按了沒反應」第二次出現）：畫面入口的通則。
 *
 * 每一個會觸發待辦動作的入口都掛同一個前綴 `todo-action:<KIND>:…`（卡片膠囊、快捷回覆、
 * 更多選單、單件頁按鈕；右滑／左滑是同一個節點上的 TalkBack 自訂動作，掛在
 * `todo-action-swipe:<todoId>`）。這條測試不手寫入口清單：把畫面上所有前綴節點列舉出來，
 * 逐一對照資料層那一個答案 [MissyRepository.todoActions]：
 *
 *   節點可按 ⇔ `todoActionAvailability.allows(kind)`
 *
 * 資料層那一側「亮著 ⇔ startOnlineTodoAction 會收下」由 `TodoActionRulePropertyTest` 守；
 * 兩條合起來就是「入口可按 ⇔ 資料層會收下」。新增入口忘記接 availability 時，這裡會紅。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class TodoActionEntryPointRuleTest {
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

    private val workspace = "ws_rule"
    private val draftId = "draft_rule"
    private val todoId = "todo_rule"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        cloud = api
        rebuild()
        compose.setContent { MissyTheme { T1App(presenter, onOpenSettings = {}) } }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        scope.cancel()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun `草稿卡的每個待辦動作入口_可按與資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            // 草稿待辦分頁只畫還沒決定的卡（已加入的收成一行）；完整卡片與快捷回覆都在這裡。
            seed(TodoState.TODO_STATE_SUGGESTED, dueState = TodoDueState.TODO_DUE_STATE_PENDING)
            assertCardEntries("SUGGESTED online=$online")
        }
    }

    @Test
    fun `回覆等待中與沒網路時_快捷回覆與其他入口都跟資料層同一個答案`() {
        // 回覆等待中：資料層說不能再回覆，畫面上還看得到的每一顆就都要是灰的。
        network.setOnline(true)
        seed(TodoState.TODO_STATE_SUGGESTED, dueState = TodoDueState.TODO_DUE_STATE_PENDING)
        requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前"))
        awaitPresenter { repository.dueReplyState(todoId) is DueReplyState.Waiting }
        compose.waitForIdle()
        assertCardEntries("回覆等待中")

        // 被拒停住：其他動作可以接手；回覆本身也可以換一句（資料層會用新的取代舊的）。
        api.replyReject = ApiException("bad_request", 400, "看不出期限")
        seed(TodoState.TODO_STATE_SUGGESTED, dueState = TodoDueState.TODO_DUE_STATE_PENDING)
        requireNotNull(repository.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "再看看"))
        clock.now += UndoWindow.WINDOW_MS
        runBlocking { repository.flushOnlineTodoActions() }
        awaitPresenter { repository.dueReplyState(todoId) is DueReplyState.Rejected }
        compose.waitForIdle()
        assertCardEntries("回覆被拒停住")

        // 沒網路：全部都按不下去。
        network.setOnline(false)
        seed(TodoState.TODO_STATE_SUGGESTED, dueState = TodoDueState.TODO_DUE_STATE_PENDING)
        assertCardEntries("沒網路")
    }

    @Test
    fun `單件頁的每個待辦動作入口_可按與資料層同一個答案`() {
        for (online in listOf(true, false)) {
            network.setOnline(online)
            for (state in listOf(
                TodoState.TODO_STATE_ADDED,
                TodoState.TODO_STATE_SUGGESTED,
            )) {
                seed(state, dueState = TodoDueState.TODO_DUE_STATE_FIXED, waitForCard = false)
                openDuePage()
                val opening = presenter.ui.value.due?.actions
                presenter.openDueEdit()
                presenter.setDueText("下週三")
                compose.waitForIdle()
                // 打字的狀態下，動作列只剩改期限區；資料層那一個答案不能因此變。
                assertEquals("開編輯不改資料層的答案（${state.name} online=$online）", opening, repository.todoActions(todoId))
                assertEntries("${state.name} online=$online（單件頁）", repository.todoActions(todoId))
            }
        }
    }

    // ---------------------------------------------------------------- 斷言

    /** 列舉畫面上所有 `todo-action:` 入口，逐一對照資料層的可用性。 */
    private fun assertCardEntries(label: String) {
        val todo = presenter.ui.value.draft?.todos?.singleOrNull()
        assertTrue("$label：畫面上要有一張待辦", todo != null)
        val availability = repository.todoActions(todoId)
        assertEquals("$label：畫面顯示的可用性要跟資料層同一個答案", availability, todo!!.actions)

        // 票 #536：移除與改期限收進長按選單；有 `todo-action:` 入口（例如快選回覆）時照舊逐一核對。
        val entries = compose.onAllNodes(tagPrefix(PREFIX)).fetchSemanticsNodes()
        if (entries.isNotEmpty()) assertEntries(label, availability)

        // 手勢與長按選單的 TalkBack 自訂動作掛在 todo-action-swipe: 節點上。
        val surfaces = compose.onAllNodes(tagPrefix(SWIPE_PREFIX)).fetchSemanticsNodes()
        assertEquals("$label：右滑／左滑入口要只有一個", 1, surfaces.size)
        val actions = surfaces.single().config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }
        for (kind in listOf(
            TodoActionKind.TODO_ACTION_KIND_ADD,
            TodoActionKind.TODO_ACTION_KIND_SNOOZE,
            TodoActionKind.TODO_ACTION_KIND_REMOVE,
        )) {
            assertEquals(
                "$label：手勢或選單入口 ${kind.name} 的可按與資料層要同一個答案（自訂動作=${actions}）",
                availability.allows(kind),
                kindLabel(kind) in actions,
            )
        }
    }

    /** 列舉畫面上所有 `todo-action:` 入口，逐一對照 [availability]。 */
    private fun assertEntries(label: String, availability: TodoActionAvailability) {
        val entries = compose.onAllNodes(tagPrefix(PREFIX)).fetchSemanticsNodes()
        assertTrue("$label：至少要列舉到一個入口（前綴 $PREFIX）", entries.isNotEmpty())
        for (node in entries) {
            val tag = node.config[SemanticsProperties.TestTag]
            val kind = testTagKind(tag)
            val enabled = !node.config.contains(SemanticsProperties.Disabled)
            assertEquals(
                "$label：$tag 可按=$enabled 但資料層 allows($kind)=${availability.allows(kind)}",
                availability.allows(kind),
                enabled,
            )
        }
    }

    // ---------------------------------------------------------------- 測試資料

    private fun testTagKind(tag: String): TodoActionKind {
        val name = tag.removePrefix(PREFIX).substringBefore(':')
        return requireNotNull(
            listOf(
                TodoActionKind.TODO_ACTION_KIND_ADD to "ADD",
                TodoActionKind.TODO_ACTION_KIND_COMPLETE to "COMPLETE",
                TodoActionKind.TODO_ACTION_KIND_SNOOZE to "SNOOZE",
                TodoActionKind.TODO_ACTION_KIND_REMOVE to "REMOVE",
                TodoActionKind.TODO_ACTION_KIND_REPLY to "REPLY",
            ).firstOrNull { it.second == name }?.first,
        ) { "入口標記要看得出動作種類：$tag" }
    }

    private fun kindLabel(kind: TodoActionKind): String = when (kind) {
        TodoActionKind.TODO_ACTION_KIND_ADD -> "加入待辦"
        TodoActionKind.TODO_ACTION_KIND_SNOOZE -> "稍後"
        TodoActionKind.TODO_ACTION_KIND_REMOVE -> "移除"
        else -> error("沒有這個手勢入口：$kind")
    }

    private fun tagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("testTag 前綴 $prefix") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    private fun openTodoTab() {
        presenter.openDraftById(draftId, DraftTab.Todo)
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-open:$todoId"), 10_000)
        compose.waitForIdle()
    }

    private fun openDuePage() {
        presenter.openTodoById(todoId)
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Due"), 10_000)
        compose.waitUntilAtLeastOneExists(hasTestTag("due-card-open"), 10_000)
        compose.waitForIdle()
    }

    private fun seed(state: TodoState, dueState: TodoDueState, waitForCard: Boolean = true) {
        // 上一輪的連網動作只在記憶體：能收回就收回、被拒就放棄，讓下一個情境從乾淨的卡開始。
        editor.onlineTodoAction(todoId)?.let {
            if (!repository.undo(it.clientMutationId)) repository.discardRejected(it.clientMutationId)
        }
        presenter.backHome()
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
        val card = todoCard {
            workspaceId = this@TodoActionEntryPointRuleTest.workspace
            todoId = this@TodoActionEntryPointRuleTest.todoId
            draftId = this@TodoActionEntryPointRuleTest.draftId
            text = "整理 POS 欄位對照表"
            this.state = state
            acceptsInput = true
            revision = 1
            due = todoDue {
                this.state = dueState
                source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                dueDate = "2026-12-14"
            }
        }.toBuilder().addAllQuickReplies(listOf("這週五前", "下週一前")).build()
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "這一場的結論" })
            .addTodos(card)
            .build()
        vault.saveDraft(draft)
        api.draft = draft
        presenter.openDraftById(draftId, DraftTab.Todo)
        if (waitForCard) compose.waitUntilAtLeastOneExists(hasTestTag("todo-open:$todoId"), 10_000)
        compose.waitForIdle()
    }

    private fun rebuild() {
        editor = DraftEditor(vault, cloud, clock, schedule = {}, timezone = { taipei.id })
        sender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val auth = AuthRepository(cloud, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val dir = TestDatabaseDirs.newDir("todo-action-rule-")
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

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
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

    private companion object {
        const val PREFIX = "todo-action:"
        const val SWIPE_PREFIX = "todo-action-swipe:"
    }
}
