package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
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
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ProtoJson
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 票 #244：案子頁顯示待辦、右滑完成、左滑稍後、4 秒復原；草稿頁「已加入」共用同一列元件。
 * 走真的資料層（Vault／DraftEditor／MissyRepository／T1Presenter），雲端只用 [FakeCloudApi]。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealTodoJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()

    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private val workspace = "ws_a"
    private val brandId = "brand_qinghe"
    private val dealId = "deal_wudian"
    private val draftId = "draft_a"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        editor = DraftEditor(vault, api, clock, schedule = {})
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        auth = AuthRepository(api, FakeSession(workspace), { _, _ -> "id-token" }, "client-id")
        val temp = TestDatabaseDirs.newDir("deal-todo-journey-")
        cleanup += { temp.deleteRecursively() }
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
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
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
        )
        presenter = T1Presenter(repository, auth, context, scope)
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 畫面與資料

    @Test
    fun 案子頁在最新事實之後聯絡人之前列出待辦內容與期限() {
        seedDeal(
            todos = listOf(
                todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14"),
                todo("todo_b", "安排首週遠端協助匯入", "2026-12-21"),
            ),
            facts = listOf("五店：第一階段展店範圍"),
        )
        showDealPage()

        waitTag("todo-row:todo_a")
        waitText("整理 POS 欄位對照表寄給林經理")
        waitText("12月14日（一）")
        waitText("安排首週遠端協助匯入")
        waitText("12月21日（一）")
        assertTrue("標題要在", composeHasText("待辦"))
        // 比整頁上的先後，不看有沒有捲出畫面（boundsInRoot 對畫面外的節點回 0）。
        val todosTop = compose.onNodeWithTag("deal-todos").fetchSemanticsNode().positionInRoot.y
        val timelineTop = compose.onNodeWithTag("deal-timeline").fetchSemanticsNode().positionInRoot.y
        val factsTop = compose.onNode(textMatcher("客戶在意的事")).fetchSemanticsNode().positionInRoot.y
        val contactsTop = compose.onNodeWithTag("contacts-section").fetchSemanticsNode().positionInRoot.y
        assertTrue("待辦要在往來之前：todos=$todosTop timeline=$timelineTop", todosTop < timelineTop)
        assertTrue("往來要在客戶在意的事之前：timeline=$timelineTop facts=$factsTop", timelineTop < factsTop)
        assertTrue("客戶在意的事要在聯絡人之前：facts=$factsTop contacts=$contactsTop", factsTop < contactsTop)
    }

    @Test
    fun 沒有待辦時整塊不出現不留空卡() {
        seedDeal(todos = emptyList(), facts = listOf("五店：第一階段展店範圍"))
        showDealPage()
        waitTag("contacts-section")

        assertEquals(0, compose.onAllNodes(hasTestTag("deal-todos")).fetchSemanticsNodes().size)
        assertFalse("沒有待辦不該憑空出現標題", composeHasText("待辦"))
    }

    @Test
    fun 進行中與已完成移除的待辦不列_未到喚回時間的稍後也不列_到點才回來() {
        val snoozedUntil = clock.nowMs() + 60 * 60_000
        seedDeal(
            todos = listOf(
                todo("todo_open", "還要做", "2026-12-14"),
                todo("todo_done", "已完成", "2026-12-14", state = TodoState.TODO_STATE_DONE),
                todo("todo_removed", "已移除", "2026-12-14", state = TodoState.TODO_STATE_DISMISSED),
                todo("todo_later", "晚點再做", "2026-12-14", state = TodoState.TODO_STATE_SNOOZED, snoozedUntilMs = snoozedUntil),
            ),
        )
        showDealPage()
        waitTag("todo-row:todo_open")

        assertFalse(todosHaveText("已完成"))
        assertFalse(composeHasText("已移除"))
        assertFalse(composeHasText("晚點再做"))

        // 喚回時間到了：同一個規則讓這一列回來。
        clock.now = snoozedUntil
        repository.refreshHome()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-row:todo_later"), 10_000)
        waitText("晚點再做")
    }

    @Test
    fun 案子頁右滑完成立刻收起_四秒內復原不送任何東西() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已完成")
        assertNotNull("要給復原入口", findUndoNode())
        assertEquals("4 秒窗內本機還沒改", TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue("4 秒窗內不送雲端", api.sentMutations.isEmpty())

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("todo-row:todo_a")
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitForIdle()
        assertTrue("復原之後逾時也不送", api.sentMutations.isEmpty())
        assertTrue("復原後列還在", compose.onAllNodes(hasTestTag("todo-row:todo_a")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun 從案子頁右滑完成送回雲端後回首頁與草稿頁同一件已完成且只送一次() {
        seedDeal(
            todos = listOf(
                todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14"),
                todo("todo_b", "安排首週遠端協助匯入", "2026-12-21"),
            ),
        )
        showDealPage()
        waitTag("todo-action-swipe:todo_a")
        awaitPresenter { presenter.ui.value.home.dueTodos.any { it.todoId == "todo_a" } }

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已完成")
        assertTrue("按下去先不送", api.sentMutations.isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.none { it.todoId == "todo_a" } == true &&
                presenter.ui.value.home.dueTodos.none { it.todoId == "todo_a" }
        }
        assertEquals("只送一次完成", 1, api.sentMutations.size)
        val sent = api.sentMutations.single()
        assertEquals("todo_a", sent.entityId)
        assertEquals(MutationRoute.TODO_ACTION, sent.route)
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(sent.bodyJson, it) }.build()
        assertEquals(TodoActionKind.TODO_ACTION_KIND_COMPLETE, action.kind)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())

        // 首頁同一件已完成：今天到期清單不再列它。
        presenter.backHome()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(hasTestTag("home-due:todo_a")).fetchSemanticsNodes().size)
        // 草稿頁同一份資料：完成的那件也不在待辦清單。
        presenter.openDraftById(draftId, DraftTab.Todo)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft && presenter.ui.value.draft?.draftId == draftId }
        compose.waitForIdle()
        assertEquals("草稿頁不再列已完成", 0, compose.onAllNodes(hasTestTag("todo-row:todo_a")).fetchSemanticsNodes().size)
        assertTrue("還沒完成的另一件照樣在", compose.onAllNodes(hasTestTag("todo-row:todo_b")).fetchSemanticsNodes().isNotEmpty())

        // 再 flush 一次不會重送。
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        assertEquals(1, api.sentMutations.size)
    }

    @Test
    fun 案子頁左滑稍後立刻收起_快訊寫現有喚回時間_時間到回到清單() {
        val expectedWake = nextMondayNine()
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已移到稍後")
        waitText(T1Format.date(expectedWake))
        assertTrue("快訊要看得到什麼時候再出現", composeHasText("再出現"))
        assertEquals("4 秒窗內本機還沒改", TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue("4 秒窗內不送雲端", api.sentMutations.isEmpty())

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("todo-row:todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        assertTrue("復原後不送", api.sentMutations.isEmpty())

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.hasSnoozedUntil() == true }
        assertEquals("已加入的稍後仍是已加入", TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertEquals("只送一次稍後", 1, api.sentMutations.size)
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(api.sentMutations.single().bodyJson, it) }.build()
        assertEquals(TodoActionKind.TODO_ACTION_KIND_SNOOZE, action.kind)
        assertEquals("沿用現有的下週一 09:00 喚回", expectedWake, action.snoozeUntil.seconds * 1_000)
        awaitPresenter { presenter.ui.value.dealPage?.todos?.none { it.todoId == "todo_a" } == true }

        // 時間到照喚回規則回到清單。
        clock.now = expectedWake
        repository.refreshHome()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-row:todo_a"), 10_000)
        waitText("整理 POS 欄位對照表寄給林經理")
    }

    @Test
    fun 案子頁方框與稍後按鈕都能完成或稍後並可復原() {
        seedDeal(
            todos = listOf(
                todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14"),
                todo("todo_b", "安排首週遠端協助匯入", "2026-12-21"),
            ),
        )
        showDealPage()
        waitTag(todoCard("todo_a"))
        assertTrue("完成" in compose.cardActions(todoCard("todo_a")))
        assertTrue("稍後" in compose.cardActions(todoCard("todo_a")))
        // 方框與手勢已經能做完成，畫面不再重複放「完成」膠囊。
        assertEquals(
            "不該有重複的完成膠囊",
            0,
            compose.onAllNodes(hasTestTag("todo-action:COMPLETE:todo_a")).fetchSemanticsNodes().size,
        )

        compose.swipeCard(todoCard("todo_a"), right = true)
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已完成")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")

        compose.swipeCard(todoCard("todo_a"), right = false)
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已移到稍後")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")
        assertTrue("方框與稍後按鈕都還沒送出", api.sentMutations.isEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue("另一件不受影響", compose.onAllNodes(hasTestTag("todo-row:todo_b")).fetchSemanticsNodes().isNotEmpty())

        // 方框走同一套完成：4 秒後送出一次。
        compose.swipeCard(todoCard("todo_a"), right = true)
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        assertEquals(1, api.sentMutations.size)
        assertEquals("todo_a", api.sentMutations.single().entityId)
    }

    @Test
    fun 連續完成兩件再按復原只退回最後那一件() {
        seedDeal(
            todos = listOf(
                todo("todo_a", "第一件", "2026-12-14"),
                todo("todo_b", "第二件", "2026-12-14"),
            ),
        )
        showDealPage()
        waitTag("todo-action-swipe:todo_a")
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitTag("todo-action-swipe:todo_b")
        compose.onNodeWithTag("todo-action-swipe:todo_b").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_b")

        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
        waitTag("todo-row:todo_b")
        assertEquals("第一件不跟著退", 0, compose.onAllNodes(hasTestTag("todo-row:todo_a")).fetchSemanticsNodes().size)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_b")?.state)

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        assertEquals("只有最後一件被退回，第一件照送一次", 1, api.sentMutations.size)
        assertEquals("todo_a", api.sentMutations.single().entityId)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_b")?.state)
    }

    @Test
    fun 滑到一半放手會彈回原位什麼都不改() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")
        val rest = compose.onNodeWithTag("todo-row:todo_a").getUnclippedBoundsInRoot().left.value

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput {
            down(center)
            moveBy(Offset(200f, 0f))
            advanceEventTime(250)
            moveBy(Offset.Zero)
            advanceEventTime(250)
            up()
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val after = compose.onNodeWithTag("todo-row:todo_a").getUnclippedBoundsInRoot().left.value
        assertEquals("滑到一半放手要彈回原位", rest, after, 1f)
        assertTrue("列還在", compose.onAllNodes(hasTestTag("todo-row:todo_a")).fetchSemanticsNodes().isNotEmpty())
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue("什麼都不送", api.sentMutations.isEmpty())
        assertTrue("也不進離線佇列", vault.legacyWrites().isEmpty())
    }

    @Test
    fun 首頁剛好也在改同一件只生效一次兩邊畫面一致() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")
        awaitPresenter { presenter.ui.value.home.dueTodos.any { it.todoId == "todo_a" } }

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        // 首頁想改同一件：同一張卡還有一筆在路上，資料層直接不收。
        assertNull(presenter.todo("todo_a", TodoActionKind.TODO_ACTION_KIND_SNOOZE, nextMondayAtNine()))
        assertNull(presenter.todo("todo_a", TodoActionKind.TODO_ACTION_KIND_COMPLETE))

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        assertEquals("只生效一次", 1, api.sentMutations.size)
        assertEquals("todo_a", api.sentMutations.single().entityId)
        assertEquals(1, api.sentMutations.map { it.clientMutationId }.distinct().size)
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.none { it.todoId == "todo_a" } == true &&
                presenter.ui.value.home.dueTodos.none { it.todoId == "todo_a" }
        }
        assertTrue("沒有復原快訊以外的第二筆動作", presenter.ui.value.notice?.message?.contains("已完成") == true)
        presenter.backHome()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodes(hasTestTag("home-due:todo_a")).fetchSemanticsNodes().size)
    }

    @Test
    fun 沒網路時按鈕灰掉手勢拉不動列留著_連回網恢復可按() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.awaitCardAction(todoCard("todo_a"), "完成", available = false)
        compose.assertCardActionUnavailable(todoCard("todo_a"), "完成")
        compose.assertCardActionUnavailable(todoCard("todo_a"), "稍後")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(200)
        compose.waitForIdle()
        assertTrue("列照樣留著", compose.onAllNodes(hasTestTag("todo-row:todo_a")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(
            "手勢被擋要閃離線圖示",
            compose.onAllNodes(hasContentDescription("沒有網路")).fetchSemanticsNodes().isNotEmpty(),
        )
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue("沒網路不送、不排佇列", api.sentMutations.isEmpty() && vault.legacyWrites().isEmpty())

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        compose.awaitCardAction(todoCard("todo_a"), "完成", available = true)
        assertTrue("完成" in compose.cardActions(todoCard("todo_a")))
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
    }

    @Test
    fun 送出失敗列留著可重試_同一個id只生效一次() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")

        api.loseNextSendResponse = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_a" }?.sync?.state == MutationSyncStateUi.REJECTED
        }
        waitTag("todo-row:todo_a")
        assertEquals("沒收到回執回到原本狀態", TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        val failedId = requireNotNull(api.sentMutations.firstOrNull()?.clientMutationId)

        compose.onNode(hasContentDescription("重試")).performClick()
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        compose.waitUntil(10_000) { composeHasText("已完成") }
        waitGoneTag("todo-row:todo_a")
        assertEquals("重試同一個 id", listOf(failedId, failedId), api.sentMutations.map { it.clientMutationId })
        assertEquals("雲端只生效一次", listOf(failedId), api.appliedIds)
        assertTrue("沒有進離線佇列", vault.legacyWrites().isEmpty())
    }

    @Test
    fun 背景更新時正在滑不打斷手勢更新後列仍對到同一件() {
        seedDeal(
            todos = emptyList(),
            snapshotTodos = listOf(
                todo("todo_a", "快照第一件", "2026-12-14", draftId = "other_device_draft"),
                todo("todo_b", "快照第二件", "2026-12-14", draftId = "other_device_draft"),
            ),
        )
        showDealPage()
        waitTag("todo-action-swipe:todo_a")

        // 開始滑 todo_a，還沒放手。
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput {
            down(center)
            moveBy(Offset(120f, 0f))
            advanceEventTime(100)
        }
        // 背景換了新順序又多一件：todo_a 從第一位移到第三位。
        val current = requireNotNull(vault.dealSnapshot(dealId))
        vault.saveDealSnapshot(
            current.toBuilder()
                .clearTodos()
                .addAllTodos(
                    listOf(
                        todo("todo_c", "快照插隊", "2026-12-14", draftId = "other_device_draft"),
                        todo("todo_b", "快照第二件", "2026-12-14", draftId = "other_device_draft"),
                        todo("todo_a", "快照第一件", "2026-12-14", draftId = "other_device_draft"),
                    ),
                )
                .build(),
        )
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.map { it.todoId } == listOf("todo_c", "todo_b", "todo_a")
        }

        // 同一個手勢繼續滑完：要完成的還是 todo_a，不是被排到同一位置的別件。
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput {
            moveBy(Offset(420f, 0f))
            advanceEventTime(80)
            up()
        }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        assertTrue("同名其他列還在", compose.onAllNodes(hasTestTag("todo-row:todo_b")).fetchSemanticsNodes().isNotEmpty())

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) {
            vault.dealSnapshot(dealId)?.todosList?.firstOrNull { it.todoId == "todo_a" }?.state == TodoState.TODO_STATE_DONE
        }
        assertEquals(1, api.sentMutations.size)
        assertEquals("todo_a", api.sentMutations.single().entityId)
        assertEquals(
            "別件不受影響",
            TodoState.TODO_STATE_ADDED,
            vault.dealSnapshot(dealId)?.todosList?.firstOrNull { it.todoId == "todo_b" }?.state,
        )
    }

    @Test
    fun 案子很多待辦照示意稿沒有上限全部列出() {
        val many = (1..12).map { index ->
            todo("todo_$index", "待辦第 $index 件", "2026-12-21")
        }
        seedDeal(todos = many)
        showDealPage()
        waitTag("todo-row:todo_1")
        many.forEach { item ->
            compose.waitUntilAtLeastOneExists(hasTestTag("todo-row:${item.todoId}"), 10_000)
        }
        // S27 示意稿只有三件、沒有「看全部」或上限：有幾件就列幾件。
        assertFalse("示意稿沒有看全部入口", todosHaveText("看全部"))
    }

    @Test
    fun 草稿頁已加入清單用同一列元件手勢按鈕與方框都能完成稍後並復原() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
        presenter.openDraftById(draftId, DraftTab.Todo)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft && presenter.ui.value.draft?.draftId == draftId }
        waitTag("todo-action-swipe:todo_a")
        waitTag("todo-row:todo_a")
        waitText("已加入待辦")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已完成")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已移到稍後")
        assertTrue("要寫再出現時間", composeHasText("再出現"))
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")

        assertTrue("完成" in compose.cardActions(todoCard("todo_a")))
        assertEquals(
            "草稿頁已加入列也不該有重複的完成膠囊",
            0,
            compose.onAllNodes(hasTestTag("todo-action:COMPLETE:todo_a")).fetchSemanticsNodes().size,
        )
        compose.swipeCard(todoCard("todo_a"), right = false)
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")

        compose.swipeCard(todoCard("todo_a"), right = true)
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        assertTrue("都還沒送出", api.sentMutations.isEmpty())
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        assertEquals(1, api.sentMutations.size)
        assertEquals("todo_a", api.sentMutations.single().entityId)
    }

    @Test
    fun 案子頁改待辦_鍵盤開著時完成看得到也按得到() {
        val todos = (1..6).map { todo("todo_$it", "第${it}件要寄的資料", "2026-12-14") }
        seedDeal(todos = todos, facts = listOf("五店第一階段", "商品主檔由我方匯入", "五店同月上線"))
        showDealPage()
        waitTag("todo-open:todo_6")
        compose.onNodeWithTag("todo-open:todo_6").performScrollTo().performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_6"), 5_000)

        val keyboardPx = (330 * compose.activity.resources.displayMetrics.density).toInt()
        showKeyboard(keyboardPx)
        repeat(5) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
        }

        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val done = compose.onNodeWithTag("todo-edit-done:todo_6").fetchSemanticsNode()
        val visible = done.boundsInRoot
        assertTrue(
            "「完成」整顆要在鍵盤上方：可見 $visible，整顆高 ${done.size.height}，鍵盤上緣 ${screen - keyboardPx}",
            visible.height >= done.size.height - 1 && visible.bottom <= screen - keyboardPx,
        )
    }

    @Test
    fun 草稿頁完成已加入的待辦_提示寫出是哪一件() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
        presenter.openDraftById(draftId, DraftTab.Todo)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft && presenter.ui.value.draft?.draftId == draftId }
        waitTag("todo-row:todo_a")

        compose.swipeCard(todoCard("todo_a"), right = true)
        compose.waitForIdle()

        assertEquals("已完成「整理 POS 欄位對照表寄給林經理」", presenter.ui.value.notice?.message)
    }

    @Test
    fun 完成內容很長的待辦_提示截斷加刪節號() {
        val long = "週五下班前把五家門市的導入時程表、商品主檔欄位對照與遠端協助匯入的排程一起寄給林經理"
        seedDeal(todos = listOf(todo("todo_a", long, "2026-12-14")))
        showDealPage()
        waitTag(todoCard("todo_a"))

        compose.swipeCard(todoCard("todo_a"), right = true)
        compose.waitForIdle()

        assertEquals("已完成「週五下班前把五家門市的導入時程表、商品主檔欄…」", presenter.ui.value.notice?.message)
    }

    @Test
    fun 案子頁改待辦_打字換行後完成仍整顆在鍵盤上方() {
        val todos = (1..6).map { todo("todo_$it", "第${it}件要寄的資料", "2026-12-14") }
        seedDeal(todos = todos, facts = listOf("五店第一階段", "商品主檔由我方匯入", "五店同月上線"))
        showDealPage()
        waitTag("todo-open:todo_6")
        compose.onNodeWithTag("todo-open:todo_6").performScrollTo().performClick()
        waitTag("todo-edit-done:todo_6")
        val keyboardPx = (330 * compose.activity.resources.displayMetrics.density).toInt()
        showKeyboard(keyboardPx)
        fun settle() = repeat(8) {
            compose.mainClock.advanceTimeBy(100)
            compose.waitForIdle()
        }
        settle()

        "，另外附上五家門市的導入時程與商品主檔欄位對照表，再跟林經理確認首週遠端協助匯入的時間".chunked(8).forEach {
            compose.onNode(hasSetTextAction()).performTextInput(it)
            settle()
        }

        val screen = compose.onRoot().fetchSemanticsNode().boundsInRoot.height
        val done = compose.onNodeWithTag("todo-edit-done:todo_6").fetchSemanticsNode()
        val visible = done.boundsInRoot
        assertTrue(
            "打字換行後「完成」整顆要在鍵盤上方：可見 $visible，整顆高 ${done.size.height}，鍵盤上緣 ${screen - keyboardPx}",
            visible.height >= done.size.height - 1 && visible.bottom <= screen - keyboardPx,
        )
    }

    private fun showKeyboard(bottomPx: Int) {
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, bottomPx))
            .setVisible(WindowInsetsCompat.Type.ime(), true)
            .build()
        fun dispatch(view: View) {
            ViewCompat.dispatchApplyWindowInsets(view, insets)
            if (view is ViewGroup) (0 until view.childCount).forEach { dispatch(view.getChildAt(it)) }
        }
        compose.runOnUiThread { dispatch(compose.activity.window.decorView) }
    }

    @Test
    fun 案子頁稍後到點回到清單後仍能完成並送回雲端() {
        val expectedWake = nextMondayNine()
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action-swipe:todo_a")

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.hasSnoozedUntil() == true }
        assertEquals("已加入的稍後仍是已加入", TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertEquals(1, api.sentMutations.size)

        clock.now = expectedWake
        repository.refreshHome()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-row:todo_a"), 10_000)
        assertTrue("完成" in compose.cardActions(todoCard("todo_a")))

        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DONE }
        assertEquals(2, api.sentMutations.size)
        val completed = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(api.sentMutations.last().bodyJson, it) }.build()
        assertEquals(TodoActionKind.TODO_ACTION_KIND_COMPLETE, completed.kind)
    }

    @Test
    fun 快照來源待辦送出失敗後按重試會用同一個id送成且不把別場草稿搬進本機() {
        val foreignDraftId = "other_device_draft"
        seedDeal(
            todos = emptyList(),
            snapshotTodos = listOf(
                todo("todo_snap", "別場會議帶來的待辦", "2026-12-14", draftId = foreignDraftId),
            ),
        )
        assertNull("前置：本機沒有別場草稿", vault.draftRow(foreignDraftId))
        showDealPage()
        waitTag("todo-action-swipe:todo_snap")

        compose.onNodeWithTag("todo-action-swipe:todo_snap").performTouchInput { swipeRight() }
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_snap")

        api.loseNextSendResponse = true
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_snap" }?.sync?.state == MutationSyncStateUi.REJECTED
        }
        waitTag("todo-row:todo_snap")
        val failedId = requireNotNull(api.sentMutations.firstOrNull()?.clientMutationId)

        compose.onNode(hasContentDescription("重試")).performClick()
        compose.waitUntil(10_000) {
            vault.dealSnapshot(dealId)?.todosList?.firstOrNull { it.todoId == "todo_snap" }?.state == TodoState.TODO_STATE_DONE
        }
        waitGoneTag("todo-row:todo_snap")
        assertEquals("重試要送同一個 id", listOf(failedId, failedId), api.sentMutations.map { it.clientMutationId })
        assertEquals("雲端只生效一次", listOf(failedId), api.appliedIds)
        assertNull("不可把別場草稿搬進本機", vault.draftRow(foreignDraftId))
        assertTrue("不可留下別場草稿的補拉記號", vault.pendingRefreshDraftIds().none { it == foreignDraftId })
    }

    @Test
    fun 案子頁點待辦文字直接改_按完成送出UPDATE_TEXT() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("整理 POS 欄位對照表與門市清單")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()

        // 跟信稿欄位一樣：按下立刻顯示新文字，4 秒復原窗內還沒送出。
        waitText("整理 POS 欄位對照表與門市清單")
        assertTrue("4 秒內不送雲端", api.sentMutations.isEmpty())
        assertEquals("本機卡片還沒寫", "整理 POS 欄位對照表", vault.todo("todo_a")?.text)

        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "整理 POS 欄位對照表與門市清單" }
        assertEquals(1, api.sentMutations.size)
        val sent = api.sentMutations.single()
        assertEquals("todo_a", sent.entityId)
        assertEquals(MutationRoute.TODO_ACTION, sent.route)
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(sent.bodyJson, it) }
            .build()
        assertEquals(TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT, action.kind)
        assertEquals("整理 POS 欄位對照表與門市清單", action.text)
        assertTrue("不進離線佇列", vault.legacyWrites().isEmpty())
    }

    @Test
    fun 案子頁改待辦清空按完成不送並回到原本_EMPTY_REVERT() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("   ")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("todo-edit-done:todo_a")).fetchSemanticsNodes().isEmpty()
        }
        waitText("整理 POS 欄位對照表")
        assertTrue("清空不送", api.sentMutations.isEmpty())
        assertNull("不建立連網動作", editor.onlineTodoAction("todo_a"))
    }

    @Test
    fun 案子頁改待辦內容沒變按完成不送並收起編輯_UNCHANGED_NOSEND() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("todo-edit-done:todo_a")).fetchSemanticsNodes().isEmpty()
        }
        waitText("整理 POS 欄位對照表")
        assertTrue("沒改不送", api.sentMutations.isEmpty())
        assertNull("不建立連網動作", editor.onlineTodoAction("todo_a"))
    }

    @Test
    fun 案子頁待辦編輯中左右滑不觸發完成或稍後_SWIPE_LOCKED() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeRight() }
        compose.onNodeWithTag("todo-action-swipe:todo_a").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()

        waitTag("todo-row:todo_a")
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertFalse("不跳已完成", todosHaveText("已完成"))
        assertFalse("不跳已移到稍後", composeHasText("已移到稍後"))
        assertTrue("不送任何動作", api.sentMutations.isEmpty())
    }

    @Test
    fun 案子頁斷網時改完完成變灰文字留著連回網才送出_OFFLINE() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")
        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("離線打的新內容")
        compose.waitForIdle()
        compose.awaitDisabled("todo-edit-done:todo_a")
        assertTrue("離線不送", api.sentMutations.isEmpty())
        val editable = compose.onNode(hasSetTextAction())
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("打的字還在", "離線打的新內容", editable)

        // 離開再回來：本機稿還在，重開編輯看得到剛才打的字。
        presenter.backHome()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(dealId)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Deal }
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        val reopened = compose.onNode(hasSetTextAction())
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("重開編輯打的字還在", "離線打的新內容", reopened)

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        compose.awaitEnabled("todo-edit-done:todo_a")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitUntil(5_000) { editor.onlineTodoAction("todo_a") != null }
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "離線打的新內容" }
        assertEquals(1, api.sentMutations.size)
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(api.sentMutations.single().bodyJson, it) }
            .build()
        assertEquals(TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT, action.kind)
        assertEquals("離線打的新內容", action.text)
    }

    @Test
    fun 案子頁改內容送出失敗文字保留可重試同一個id只生效一次_FAIL_RETRY() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("失敗也要留住的新內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        waitText("失敗也要留住的新內容")
        clock.now += 4_000
        api.loseNextSendResponse = true
        runBlocking { repository.flushOnlineTodoActions() }

        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_a" }?.sync?.state ==
                MutationSyncStateUi.REJECTED
        }
        compose.waitForIdle()
        waitText("沒有送出")
        waitText("你改了這件待辦的內容，還沒送出。")
        waitText("整理 POS 欄位對照表")
        val failedId = requireNotNull(api.sentMutations.firstOrNull()?.clientMutationId)

        compose.onAllNodes(textMatcher("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "失敗也要留住的新內容" }
        waitText("失敗也要留住的新內容")
        assertEquals("同一個 id 重送", listOf(failedId, failedId), api.sentMutations.map { it.clientMutationId })
        assertEquals("雲端只生效一次", listOf(failedId), api.appliedIds)
    }

    @Test
    fun 案子頁改內容版本衝突先顯示雲端最新不默默蓋掉再送一次用自己的內容_CONFLICT() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")

        // 模型的 update_todo 剛在別處改了同一件，雲端版號前進到 2。
        val cloudDraft = requireNotNull(api.draft)
        val modelText = "模型剛改過的內容"
        api.draft = cloudDraft.toBuilder()
            .setRevision(2)
            .setTodos(
                0,
                cloudDraft.todosList.single().toBuilder().setText(modelText).setRevision(2).build(),
            )
            .build()
        api.revision = 2
        api.conflictEveryThing = true

        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        compose.onNode(hasSetTextAction()).performTextReplacement("我手動改的新內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        waitText("我手動改的新內容")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        awaitPresenter {
            val todo = presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_a" }
            todo?.text == modelText && todo.sync?.state == MutationSyncStateUi.REJECTED &&
                todo.sync?.rejection == MutationRejectionUi.VERSION_CONFLICT
        }
        compose.waitForIdle()
        waitText(modelText)
        waitText("沒有送出")
        waitText("這裡在別處改過。再送一次會用你的內容，放棄就換成最新的。")

        api.conflictEveryThing = false
        compose.onAllNodes(textMatcher("再送一次") and hasClickAction())[0].performScrollTo().performClick()
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "我手動改的新內容" }
        waitText("我手動改的新內容")
        assertEquals(2, api.sentMutations.size)
        val actions = api.sentMutations.map { mutation ->
            com.toptomcruise.missy.v2.TodoAction.newBuilder()
                .also { ProtoJson.parseInto(mutation.bodyJson, it) }
                .build()
        }
        assertTrue(
            "兩次送的都是 UPDATE_TEXT 且內容是使用者打的字",
            actions.all { it.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT && it.text == "我手動改的新內容" },
        )
        assertTrue(
            "衝突重試換新 id",
            api.sentMutations[0].clientMutationId != api.sentMutations[1].clientMutationId,
        )
        assertEquals("重試用補拉後的雲端版號", 2L, api.sentMutations[1].baseRevision)
        assertEquals(listOf(api.sentMutations[1].clientMutationId), api.appliedIds)
    }

    @Test
    fun 草稿頁待辦點文字改成編輯並看得到原話_DRAFT_CARD() {
        seedDeal(
            todos = listOf(
                todo("todo_a", "整理 POS 欄位對照表", "2026-12-14", state = TodoState.TODO_STATE_SUGGESTED, quote = "週一我請資訊部整理欄位範例。"),
            ),
        )
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
        presenter.openDraftById(draftId, DraftTab.Todo)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft && presenter.ui.value.draft?.draftId == draftId }
        waitTag("todo-open:todo_a")

        // 點文字開 T1Input，原話就在編輯區裡；按完成送 UPDATE_TEXT。
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        compose.waitUntilAtLeastOneExists(hasTestTag("todo-edit-done:todo_a"), 5_000)
        waitTag("todo-quote")
        compose.onNode(hasSetTextAction()).performTextReplacement("草稿頁改好的內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        waitText("草稿頁改好的內容")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "草稿頁改好的內容" }
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(api.sentMutations.single().bodyJson, it) }
            .build()
        assertEquals(TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT, action.kind)
        assertEquals("草稿頁改好的內容", action.text)
    }

    // ---------------- 審查 #306：編輯中雲端換版／被拒後的出路

    /** 模型的 update_todo 改好這一件（版號 1→2），手機收到結果：跟更新狀況套用走同一個寫入函式。 */
    private fun modelUpdatesTodo(newText: String) {
        val cloudDraft = requireNotNull(api.draft)
        val updated = cloudDraft.todosList.single().toBuilder().setText(newText).setRevision(2).build()
        api.draft = cloudDraft.toBuilder().setRevision(2).setTodos(0, updated).build()
        api.revision = 2
        vault.applyDealUpdateResult(
            dealId,
            com.toptomcruise.missy.v2.DealUpdateApplyResult.newBuilder().addTodos(updated).build(),
        )
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_a" }?.text == newText
        }
        compose.waitForIdle()
    }

    @Test
    fun 案子頁打開編輯沒改字時模型更新進來_按完成不可把舊字送回去_STALE_UNCHANGED() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")

        modelUpdatesTodo("模型剛改過的內容")
        // 使用者一個字都沒改，只是按完成收起編輯。
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        assertEquals("沒改就不送，舊字不可蓋掉模型剛改的內容", emptyList<String>(), api.sentMutations.map { it.bodyJson })
        assertEquals("模型剛改過的內容", vault.todo("todo_a")?.text)
        waitText("模型剛改過的內容")
    }

    @Test
    fun 案子頁打字途中模型更新進來_按完成不可拿沒看過的新版號直接蓋掉_STALE_TYPED() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")
        compose.onNode(hasSetTextAction()).performTextReplacement("我手動改的新內容")

        modelUpdatesTodo("模型剛改過的內容")
        assertFalse("前提：畫面還沒讓使用者看到模型的新內容", composeHasText("模型剛改過的內容"))
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        // 使用者打開編輯時看到的是第 1 版：要嘛先停下來給他看，要嘛用第 1 版送出讓雲端回衝突；
        // 不可以自己換成他沒看過的第 2 版，那樣雲端會直接收下、模型的內容無聲消失。
        assertTrue(
            "送出的 base 是使用者沒看過的版本：${api.sentMutations.map { it.baseRevision }}",
            api.sentMutations.all { it.baseRevision == 1L },
        )
    }

    @Test
    fun 案子頁內容超過上限被雲端拒絕_打的字還能打開來改短_TOO_LONG() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")
        val typed = "整理五店欄位對照表並補上門市清單".repeat(9)
        assertTrue(typed.length > 121)
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")
        compose.onNode(hasSetTextAction()).performTextReplacement(typed)
        compose.waitForIdle()
        // 雲端規則（cloud/src/workspace-do.ts applyTodoTextUpdate）：超過就回 400 bad_request。
        api.todoReject = com.toptomcruise.missy.v2.data.net.ApiException("bad_request", 400, "待辦內容需 1–120 字")
        val doneEnabled = compose.onNodeWithTag("todo-edit-done:todo_a").fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.Disabled) == null
        if (doneEnabled) {
            compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
            compose.waitForIdle()
            clock.now += 4_000
            runBlocking { repository.flushOnlineTodoActions() }
            awaitPresenter {
                presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_a" }?.sync?.state ==
                    MutationSyncStateUi.REJECTED
            }
            compose.waitForIdle()
        }
        // 不管是事先擋下還是被拒後重開：使用者一定要能回到輸入框，看到自己打的字，把它改短。
        if (compose.onAllNodes(hasSetTextAction()).fetchSemanticsNodes().isEmpty()) {
            assertTrue(
                "畫面叫使用者「換個寫法再送一次」，待辦文字卻點不開",
                compose.onAllNodes(hasTestTag("todo-open:todo_a") and hasClickAction()).fetchSemanticsNodes().isNotEmpty(),
            )
            compose.onNodeWithTag("todo-open:todo_a").performClick()
            compose.waitForIdle()
        }
        val editable = compose.onNode(hasSetTextAction())
            .fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        assertEquals("打的字還在", typed, editable)
    }

    @Test
    fun 草稿頁打開編輯沒改字時模型更新進來_按完成不可把舊字送回去_STALE_DRAFT() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14", state = TodoState.TODO_STATE_SUGGESTED)))
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
        presenter.openDraftById(draftId, DraftTab.Todo)
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft && presenter.ui.value.draft?.draftId == draftId }
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")

        val cloudDraft = requireNotNull(api.draft)
        api.draft = cloudDraft.toBuilder().setRevision(2)
            .setTodos(0, cloudDraft.todosList.single().toBuilder().setText("模型剛改過的內容").setRevision(2).build()).build()
        api.revision = 2
        runBlocking { repository.refreshDraft(draftId) }
        awaitPresenter { presenter.ui.value.draft?.todos?.singleOrNull()?.text == "模型剛改過的內容" }
        compose.waitForIdle()
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        assertEquals("沒改就不送", emptyList<String>(), api.sentMutations.map { it.bodyJson })
        assertEquals("模型剛改過的內容", vault.todo("todo_a")?.text)
    }

    // ---------------- 審查 #306 第二輪：剛改完馬上再點開同一件

    private fun sendFirstEdit() {
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.text == "第一次改好的內容" }
        awaitPresenter {
            presenter.ui.value.dealPage?.todos?.firstOrNull { it.todoId == "todo_a" }?.actions?.editText == true
        }
        compose.waitForIdle()
    }

    /** 改一次、按完成，馬上再點開同一件；第一筆隨後送達（版號 1→2）。 */
    private fun editThenReopenRightAway(typeAgain: String? = null) {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")
        compose.onNode(hasSetTextAction()).performTextReplacement("第一次改好的內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        waitText("第一次改好的內容")
        compose.waitForIdle()
        val openable = compose.onAllNodes(hasTestTag("todo-open:todo_a") and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        // 復原窗內若不給點開也可以：等第一筆送達再打開。
        if (!openable) sendFirstEdit()
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")
        typeAgain?.let { compose.onNode(hasSetTextAction()).performTextReplacement(it) }
        compose.waitForIdle()
        if (openable) sendFirstEdit()
    }

    @Test
    fun 案子頁剛改完馬上再點開沒再改_按完成要能收起編輯_REOPEN_UNCHANGED() {
        editThenReopenRightAway()
        compose.awaitEnabled("todo-edit-done:todo_a")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()

        assertTrue(
            "完成鈕亮著，按了卻沒反應、編輯框關不掉",
            compose.onAllNodes(hasTestTag("todo-edit-done:todo_a")).fetchSemanticsNodes().isEmpty(),
        )
        assertEquals("沒再改就只有第一筆", 1, api.sentMutations.size)
    }

    @Test
    fun 案子頁剛改完馬上再點開又改_第二次不可被當成別處改過_REOPEN_TYPED() {
        editThenReopenRightAway(typeAgain = "第二次改好的內容")
        compose.awaitEnabled("todo-edit-done:todo_a")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        // 第 2 版就是自己剛送的那一筆；還拿第 1 版送，雲端會回版本衝突，畫面會說「這裡在別處改過」。
        assertEquals(listOf(1L, 2L), api.sentMutations.map { it.baseRevision })
    }

    // ---------------- 票 #307 第 4 點：4 秒內換頁再回來改同一件

    private fun leaveAndReopenThenEditAgain(typeBeforeFirstSend: Boolean) {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表", "2026-12-14")))
        showDealPage()
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")
        compose.onNode(hasSetTextAction()).performTextReplacement("第一次改好的內容")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        waitText("第一次改好的內容")

        presenter.backHome()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        waitGoneTag("todo-open:todo_a")
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(dealId)
        waitTag("todo-open:todo_a")
        compose.onNodeWithTag("todo-open:todo_a").performClick()
        waitTag("todo-edit-done:todo_a")

        if (typeBeforeFirstSend) compose.onNode(hasSetTextAction()).performTextReplacement("第二次改好的內容")
        compose.waitForIdle()
        sendFirstEdit()
        if (!typeBeforeFirstSend) compose.onNode(hasSetTextAction()).performTextReplacement("第二次改好的內容")
        compose.awaitEnabled("todo-edit-done:todo_a")
        compose.onNodeWithTag("todo-edit-done:todo_a").performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }

        assertEquals(listOf(1L, 2L), api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun 案子頁改完換頁再回來先打字_第一筆送達後按完成不可被當成別處改過_LEAVE_TYPE() {
        leaveAndReopenThenEditAgain(typeBeforeFirstSend = true)
    }

    @Test
    fun 案子頁改完換頁再回來等第一筆送達才打字_按完成不可被當成別處改過_LEAVE_WAIT() {
        leaveAndReopenThenEditAgain(typeBeforeFirstSend = false)
    }

    // ---------------------------------------------------------------- 駕駛

    @Test
    fun 案子頁已加入的待辦按移除_可復原_到時只送一次() {
        seedDeal(todos = listOf(todo("todo_a", "整理 POS 欄位對照表寄給林經理", "2026-12-14")))
        showDealPage()
        waitTag("todo-action:REMOVE:todo_a")
        compose.onNodeWithTag("todo-action:REMOVE:todo_a").performScrollTo().performClick()
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        waitText("已移除")
        compose.onNode(textMatcher("復原") and hasClickAction()).performClick()
        waitTag("todo-row:todo_a")
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_a")?.state)
        assertTrue(api.sentMutations.isEmpty())

        compose.onNodeWithTag("todo-action:REMOVE:todo_a").performScrollTo().performClick()
        compose.waitForIdle()
        waitGoneTag("todo-row:todo_a")
        clock.now += 4_000
        runBlocking { repository.flushOnlineTodoActions() }
        compose.waitUntil(10_000) { vault.todo("todo_a")?.state == TodoState.TODO_STATE_DISMISSED }
        assertEquals(1, api.sentMutations.size)
    }

    private fun showDealPage() {
        compose.setContent {
            MissyTheme { T1App(presenter) }
        }
        compose.waitForIdle()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(dealId)
        awaitPresenter {
            presenter.ui.value.screen == T1Screen.Deal && presenter.ui.value.dealPage?.dealId == dealId
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("missy-screen:Deal"), 10_000)
        compose.waitForDealLoaded()
    }

    private fun seedDeal(
        todos: List<TodoCard>,
        facts: List<String> = emptyList(),
        draftId: String = this.draftId,
        dealId: String = this.dealId,
        snapshotTodos: List<TodoCard>? = null,
    ) {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = workspace,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = brandId,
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
        val deal = Deal.newBuilder()
            .setWorkspaceId(workspace)
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        val factModels = facts.mapIndexed { index, text ->
            BrandFact.newBuilder()
                .setWorkspaceId(workspace)
                .setBrandId(brandId)
                .setDealId(dealId)
                .setBrandFactId("${dealId}_fact_$index")
                .setText(text)
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .build()
        }
        val draft = Draft.newBuilder()
            .setWorkspaceId(workspace)
            .setDraftId(draftId)
            .setRecordingId("rec_$draftId")
            .setRevision(1)
            .setBrandId(brandId)
            .setBrandDisplayName("晴禾選品")
            .setDealId(dealId)
            .setDealShortName("五店擴點")
            .setAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setAssignmentSource(DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED)
            .setSummary(com.toptomcruise.missy.v2.summary { conclusion = "先從兩家旗艦店導入" })
            .addAllTodos(todos)
            .addAllBrandFacts(factModels)
            .build()
        vault.saveDraft(draft)
        api.draft = draft
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId(workspace)
                .setDeal(deal)
                .addAllFacts(factModels)
                .addAllTodos(snapshotTodos ?: todos)
                .addDraftIds(draftId)
                .build(),
        )
    }

    private fun todo(
        todoId: String,
        text: String,
        dueDate: String,
        draftId: String = this.draftId,
        state: TodoState = TodoState.TODO_STATE_ADDED,
        snoozedUntilMs: Long? = null,
        quote: String = "",
    ): TodoCard = todoCard {
        workspaceId = this@DealTodoJourneyTest.workspace
        this.todoId = todoId
        this.draftId = draftId
        this.text = text
        this.state = state
        revision = 1
        due = todoDue {
            this.state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            this.dueDate = dueDate
        }
        if (quote.isNotBlank()) {
            sourceRef = com.toptomcruise.missy.v2.LocalSourceRef.newBuilder()
                .setDeviceId("dev_test")
                .setRecordingId("rec_$draftId")
                .setStartMs(60_000)
                .setEndMs(66_000)
                .setLocalDigest("digest")
                .setExcerpt(quote)
                .build()
        }
        if (snoozedUntilMs != null) snoozedUntil = timestampFromEpochMillis(snoozedUntilMs)
    }

    private fun textMatcher(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace('\u00A0', ' ').replace("\u2060", "").contains(needle) }
        }

    private fun composeHasText(needle: String): Boolean =
        compose.onAllNodes(textMatcher(needle)).fetchSemanticsNodes().isNotEmpty()

    /** 待辦自己的字：「推進」區塊（票 #413）有自己的「看全部階段」與「已完成」，不算。 */
    private fun todosHaveText(needle: String): Boolean = compose
        .onAllNodes(textMatcher(needle) and !hasAnyAncestor(hasTestTag("deal-progress")))
        .fetchSemanticsNodes()
        .isNotEmpty()

    private fun waitText(text: String) {
        compose.waitUntil(10_000) { composeHasText(text) }
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
    }

    private fun waitGoneTag(tag: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun findUndoNode(): Any? =
        compose.onAllNodes(textMatcher("復原") and hasClickAction()).fetchSemanticsNodes().firstOrNull()

    /** 獨立的現有規則：下一個週一 09:00（當地時區）。 */
    private fun nextMondayNine(): Long {
        val today = LocalDate.now()
        val days = ((DayOfWeek.MONDAY.value - today.dayOfWeek.value + 7) % 7).let { if (it == 0) 7 else it }
        return ZonedDateTime.of(today.plusDays(days.toLong()), LocalTime.of(9, 0), ZoneId.systemDefault())
            .toInstant().toEpochMilli()
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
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
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}

