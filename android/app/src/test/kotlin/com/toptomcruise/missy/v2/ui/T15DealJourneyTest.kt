package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertIsEnabled
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.DealStage
import android.app.Application
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.db.applyDraftAutoUndoResult
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.CloudApi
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.assertIsDisplayed
import org.robolectric.shadows.ShadowDialog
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
import org.json.JSONObject
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel

/**
 * 票 #57：手機的「這場歸哪個案子」與同品牌兩案，從使用者看得到的畫面走真的資料層與佇列，
 * 雲端只接 [DealFakeCloud] 替身。覆蓋任務書六條行為與四個特別狀況。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T15DealJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var sender: LegacyWriteDrain
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private val brandId = "brand_qinghe"
    private val dealA = "deal_wudian"
    private val dealB = "deal_web"
    private val dealC = "deal_review"

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = DealFakeCloud()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = clock,
            zone = { taipei },
            scheduleFlush = { },
            ids = ClientIds { "cm_deal_${++idCounter}" },
            onNotice = { notices.tryEmit(it) },
        )
        editor = DraftEditor(
            vault = vault,
            api = api,
            clock = clock,
            schedule = {},
            assignmentInFlight = { deals.hasAssignmentInFlight(it) },
            assignmentWaitingRetry = { deals.hasAssignmentWaitingRetry(it) },
        )
        sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onDealReceipt = { mutation, result -> deals.applyReceipt(mutation, result) },
            onDealConflict = { mutation, result -> deals.onConflict(mutation, result) },
            onDealRejected = { mutation, serverRevision -> deals.onRejected(mutation, serverRevision) },
        )
        auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession("ws_test"),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        repository = buildRepository(vault, api, deals, notices, "ws_test")
        presenter = T1Presenter(repository, auth, context, scope, clock = clock, zone = taipei)
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 1. 會後歸案卡

    @Test
    fun 會後歸案卡顯示系統猜測_確認後變成已歸到且只送一次() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")

        waitForTag("deal-card")
        waitForText("這場是")
        waitForText("五店擴點")

        compose.confirmDealBySwipe("draft_a")
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.status == DealAssignmentStateUi.CONFIRMED }
        // 連網送出：按下去只改記憶體，4 秒內本機草稿還是原狀。
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals(1L, vault.draftRow("draft_a")!!.revision)
        assertEquals(0, api.assignCalls.size)

        flushDeals()
        awaitPresenter {
            vault.draft("draft_a").assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }
        assertEquals("確認只送一次", 1, api.assignCalls.size)
        assertEquals(listOf("cm_deal_1"), api.appliedAssignments)
        assertEquals("回執版號換上草稿", 2L, vault.draftRow("draft_a")!!.revision)
        assertEquals(dealA, api.serverDrafts["draft_a"]!!.dealId)
    }

    @Test
    fun 歸案卡右滑確認與左滑稍後和按鈕同效() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        waitForTag("deal-card")

        compose.onNodeWithTag("deal-card").performTouchInput { swipeLeft() }
        waitForTag("deal-snoozed")
        waitForText("今天 17:00 再問你一次")
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertNotNull(vault.setting("deal_snooze:draft_a"))

        clickTag("deal-restore-later")
        waitForTag("deal-card")
        assertNull(vault.setting("deal_snooze:draft_a"))

        compose.onNodeWithTag("deal-card").performTouchInput { swipeRight() }
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.status == DealAssignmentStateUi.CONFIRMED }
        flushDeals()
        awaitPresenter {
            vault.draft("draft_a").assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }
        assertEquals(listOf("cm_deal_1"), api.appliedAssignments)
    }

    @Test
    fun 左滑稍後留下稍後狀態並可復原() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.awaitCardAction("deal-action-swipe:draft_a", "稍後", available = true)

        compose.swipeCard("deal-action-swipe:draft_a", right = false)
        waitForTag("deal-snoozed")
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        clickTag("deal-restore-later")
        waitForTag("deal-card")
    }

    // ---------------------------------------------------------------- 票 #508 自動歸案與待辦復原

    private fun autoAssignedDraft(): Draft = draftLabel(
        "draft_a",
        dealA,
        "五店擴點",
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
        suggested = "門市導入",
    ).toBuilder()
        .setAutoAssignmentState(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED)
        .setAutoActionsEnabled(true)
        .clearTodos()
        .addTodos(
            dealTodo("todo_auto_1", "draft_a", "整理 POS 欄位對照表寄給林經理").toBuilder()
                .setDealId(dealA).setDealShortName("五店擴點")
                .setState(TodoState.TODO_STATE_ADDED)
                .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED)
                .build(),
        )
        .addTodos(
            dealTodo("todo_auto_2", "draft_a", "我改過的待辦").toBuilder()
                .setDealId(dealA).setDealShortName("五店擴點")
                .setState(TodoState.TODO_STATE_ADDED)
                .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_MODIFIED)
                .setRevision(2)
                .build(),
        )
        .build()

    @Test
    fun 自動歸案與待辦_逐項復原與全部復原_使用者改過的留下() {
        seedTwoDeals()
        seedDraft(autoAssignedDraft())
        show()
        openDraft("draft_a")

        waitForTag("draft-auto-todos")
        waitForText("Missy 直接歸到這裡")
        clickTag("draft-auto-expand")
        waitForTag("deal-confirmed")
        waitForText("已加入待辦 · 你改過")
        assertTrue(normalizedTexts("draft-auto-todos").contains("我改過的待辦"))
        assertTrue("改過的待辦不給單項復原", compose.onAllNodes(tagMatcher("draft-auto-todo-undo:todo_auto_2")).fetchSemanticsNodes().isEmpty())

        clickTag("draft-auto-todo-undo:todo_auto_1")

        awaitPresenter { vault.draft("draft_a").todosList.first { it.todoId == "todo_auto_1" }.state == TodoState.TODO_STATE_SUGGESTED }
        waitForText("已復原這件待辦")
        assertFalse(normalizedTexts("draft-auto-todos").contains("整理 POS 欄位對照表寄給林經理"))

        clickTag("draft-auto-undo-all")
        awaitPresenter {
            normalize(presenter.ui.value.notice?.message.orEmpty()) == "已全部復原，留下 1 件你改過的待辦" &&
                vault.draft("draft_a").autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE
        }
        waitForText("這場是")
        assertTrue("全部復原後不再列 Missy 加入的待辦", compose.onAllNodes(tagMatcher("draft-auto-todos")).fetchSemanticsNodes().isEmpty())
        val server = api.serverDrafts["draft_a"]!!
        assertEquals(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE, server.autoAssignmentState)
        val kept = server.todosList.first { it.todoId == "todo_auto_2" }
        assertEquals(TodoState.TODO_STATE_ADDED, kept.state)
        assertEquals(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_KEPT, kept.autoState)
        assertEquals("我改過的待辦", kept.text)
    }

    /** 票 #577：Missy 聽音歸到既有品牌（模型填的），手機要能按復原解除。 */
    private fun Draft.filledByMissy(): Draft = toBuilder()
        .setBrandAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED)
        .setBrandAssignmentSource(com.toptomcruise.missy.v2.DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_MODEL)
        .setAutoActionsEnabled(true)
        .build()

    @Test
    fun 只歸了既有品牌沒有商機和待辦_草稿頁有復原入口_按了就解除() {
        seedTwoDeals()
        seedDraft(draftLabel("draft_a", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED).filledByMissy())
        show()
        openDraft("draft_a")

        waitForTag("draft-auto-summary")
        assertTrue(normalizedTexts("draft-auto-summary").contains("Missy 直接歸到這裡"))
        assertTrue(normalizedTexts("draft-auto-summary").contains("晴禾選品"))
        clickTag("draft-auto-expand")
        clickTag("draft-auto-undo-all")

        awaitPresenter {
            vault.draft("draft_a").brandAssignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
        }
        waitForText("已全部復原")
        assertEquals(listOf(DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL), api.undoAutoCalls.map { it.scope })
        assertTrue(compose.onAllNodes(tagMatcher("draft-auto-summary")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 開過商機頁再全部復原_快取裡那一場的待辦不留在商機頁() {
        seedTwoDeals()
        val todoText = "寄會員集點報價"
        seedDraft(
            autoAssignedDraft().filledByMissy().toBuilder()
                .clearTodos()
                .addTodos(
                    dealTodo("todo_detach", "draft_a", todoText).toBuilder()
                        .setDealId(dealA).setDealShortName("五店擴點")
                        .setState(TodoState.TODO_STATE_ADDED)
                        .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED),
                )
                .build(),
        )
        openDealPage(dealA)
        waitForText(todoText)
        awaitPresenter { vault.dealSnapshot(dealA)?.todosList.orEmpty().any { it.todoId == "todo_detach" } }

        openDraft("draft_a")
        waitForTag("draft-auto-todos")
        clickTag("draft-auto-expand")
        clickTag("draft-auto-undo-all")
        awaitPresenter { vault.draft("draft_a").dealId.isEmpty() }

        // 斷網再開商機頁：只剩手機上的快取可看。
        api.offline = true
        network.setOnline(false)
        presenter.openBrand(brandId)
        clickTag("deal-open-card:$dealA")
        waitForTag("stage-ladder")
        waitForText("整理 POS 欄位對照表")
        assertTrue(compose.onAllNodes(hasText(todoText)).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun 自動歸案_離線不能復原_改選後待辦跟著走且不覆蓋改過的內容() {
        seedTwoDeals()
        seedDraft(autoAssignedDraft())
        show()
        openDraft("draft_a")
        waitForTag("draft-auto-todos")
        clickTag("draft-auto-expand")
        waitForTag("deal-auto-undo")

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.onNodeWithTag("deal-auto-undo").assertIsNotEnabled()
        compose.onNodeWithTag("draft-auto-undo-all").assertIsNotEnabled()

        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("deal-auto-change")
        waitForTag("deal-action:PICK:$dealB")
        clickTag("deal-action:PICK:$dealB")
        flushDeals()

        awaitPresenter { vault.draft("draft_a").dealId == dealB }
        val stored = vault.draft("draft_a")
        assertEquals(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_SUPERSEDED, stored.autoAssignmentState)
        assertTrue("Missy 加的待辦跟著走", stored.todosList.all { it.dealId == dealB })
        assertEquals("我改過的待辦", stored.todosList.first { it.todoId == "todo_auto_2" }.text)
        waitForText("已歸到")
        assertFalse("使用者自己改選後不再顯示 Missy 自動歸到", normalizedTexts("deal-confirmed").contains("Missy 直接歸到這裡"))
        waitForTag("draft-auto-todos")
        if (compose.onAllNodes(tagMatcher("draft-auto-details")).fetchSemanticsNodes().isEmpty()) clickTag("draft-auto-expand")
        assertTrue(normalizedTexts("draft-auto-todos").contains("我改過的待辦"))
    }

    @Test
    fun 一場同時談兩個商機_各歸各的看得出來_分不出的直接問_整場改選不搬走已歸好的() {
        seedTwoDeals()
        seedDeal(dealC, "第三個商機", facts = listOf("第三案範圍"), todos = listOf("第三案待辦"))
        val multi = draftLabel(
            "draft_a",
            dealA,
            "五店擴點",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            suggested = "門市導入",
        ).toBuilder()
            .setAutoAssignmentState(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED)
            .setAutoActionsEnabled(true)
            .clearTodos()
            .addTodos(
                dealTodo("todo_multi_a", "draft_a", "整理五店欄位").toBuilder()
                    .setDealId(dealA).setDealShortName("五店擴點")
                    .setState(TodoState.TODO_STATE_ADDED)
                    .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED).build(),
            )
            .addTodos(
                dealTodo("todo_multi_b", "draft_a", "整理官網改版欄位").toBuilder()
                    .setDealId(dealB).setDealShortName("品牌官網改版")
                    .setState(TodoState.TODO_STATE_ADDED)
                    .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED).build(),
            )
            .addTodos(
                dealTodo("todo_multi_unresolved", "draft_a", "約下週三對齊").toBuilder()
                    .setDealId("").setDealShortName("")
                    .setState(TodoState.TODO_STATE_SUGGESTED)
                    .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED).build(),
            )
            .build()
        seedDraft(multi)
        show()
        openDraft("draft_a")
        waitForTag("draft-auto-todos")
        waitForText("這幾件是哪個商機？")
        assertTrue(normalizedTexts("draft-auto-todos").contains("約下週三對齊"))
        clickTag("draft-auto-expand")
        waitForText("歸到 五店擴點")
        waitForText("歸到 品牌官網改版")

        clickTag("deal-auto-change")
        waitForTag("deal-action:PICK:$dealC")
        clickTag("deal-action:PICK:$dealC")
        flushDeals()
        awaitPresenter { vault.draft("draft_a").dealId == dealC }
        val stored = vault.draft("draft_a")
        val moved = stored.todosList.first { it.todoId == "todo_multi_a" }
        val own = stored.todosList.first { it.todoId == "todo_multi_b" }
        val unresolved = stored.todosList.first { it.todoId == "todo_multi_unresolved" }
        assertEquals(dealC, moved.dealId)
        assertEquals("第三個商機", moved.dealShortName)
        assertEquals("自己歸到官網改版的待辦不被搬走", dealB, own.dealId)
        assertEquals("品牌官網改版", own.dealShortName)
        assertEquals("分不出的待辦留著", "", unresolved.dealId)
        assertEquals(TodoState.TODO_STATE_SUGGESTED, unresolved.state)

        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(dealB)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealB }
        waitForTag("missy-screen:Deal")
        compose.waitForDealLoaded()
        waitForText("整理官網改版欄位")
        assertFalse("官網商機不該看到五店的待辦", normalizedTexts("missy-screen:Deal").contains("整理五店欄位"))
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(dealC)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealC }
        waitForTag("missy-screen:Deal")
        compose.waitForDealLoaded()
        waitForText("整理五店欄位")
        assertFalse("第三個商機不該看到官網的待辦", normalizedTexts("missy-screen:Deal").contains("整理官網改版欄位"))
    }

    private fun vectorDraft(field: String): Draft {
        val dir = File(System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors"))
        val json = JSONObject(File(dir, "draft-auto-actions.json").readText()).getJSONObject(field).toString()
        return Draft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    @Test
    fun 一場同品牌兩個既有商機_雲端草稿到手機_品牌與各待辦歸屬看得到且分不出的直接問() {
        seedTwoDeals()
        seedDraft(vectorDraft("multi_deal_draft"))
        show()
        openDraft("draft_qinghe_two_deals")
        waitForTag("deal-unassigned")
        val card = normalizedTexts("deal-unassigned")
        assertTrue("既有品牌要照實顯示：$card", card.contains("晴禾選品"))
        assertFalse("品牌已存在不能寫第一次看到：$card", card.contains("第一次看到這個品牌"))
        waitForTag("draft-auto-todos")
        waitForText("這幾件是哪個商機？")
        assertTrue(normalizedTexts("draft-auto-todos").contains("約下週三對齊"))
        clickTag("draft-auto-expand")
        waitForText("歸到 五店擴點")
        waitForText("歸到 品牌官網改版")
    }

    @Test
    fun 只認得品牌沒有商機_雲端草稿到手機_照實顯示品牌不寫第一次看到() {
        seedTwoDeals()
        seedDraft(vectorDraft("brand_only_draft"))
        show()
        openDraft("draft_qinghe_brand_only")
        waitForTag("deal-unassigned")
        waitForTag("deal-brand-name")
        val card = normalizedTexts("deal-unassigned")
        assertTrue("要顯示認得的品牌：$card", card.contains("晴禾選品"))
        assertFalse("不能寫第一次看到這個品牌：$card", card.contains("第一次看到這個品牌"))
        waitForText("這場是哪個商機？")
    }

    @Test
    fun 自動復原_回應遺失重送同一個編號_只生效一次() {
        seedTwoDeals()
        seedDraft(autoAssignedDraft())
        show()
        openDraft("draft_a")
        waitForTag("draft-auto-todos")
        clickTag("draft-auto-expand")
        waitForTag("deal-auto-undo")
        api.dropNextUndoAutoResponse = true

        clickTag("deal-auto-undo")
        awaitPresenter {
            presenter.ui.value.draft?.autoBusy == false && api.undoAutoCalls.size == 1 &&
                vault.draft("draft_a").autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED
        }
        waitForText("沒有網路")

        clickTag("deal-auto-undo")
        awaitPresenter {
            vault.draft("draft_a").autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE
        }
        assertEquals("重送沿用同一個編號", 2, api.undoAutoCalls.size)
        assertEquals(api.undoAutoCalls[0].clientMutationId, api.undoAutoCalls[1].clientMutationId)
        assertEquals("雲端只生效一次", 2L, api.serverDrafts["draft_a"]!!.revision)
    }

    private fun draftWithUnresolved(): Draft = draftLabel(
        "draft_a",
        dealA,
        "五店擴點",
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
        suggested = "門市導入",
    ).toBuilder()
        .setAutoAssignmentState(com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED)
        .setAutoActionsEnabled(true)
        .clearTodos()
        .addTodos(
            dealTodo("todo_auto_a", "draft_a", "整理五店欄位").toBuilder()
                .setDealId(dealA).setDealShortName("五店擴點")
                .setState(TodoState.TODO_STATE_ADDED)
                .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_APPLIED).build(),
        )
        .addTodos(
            dealTodo("todo_unresolved", "draft_a", "約下週三對齊").toBuilder()
                .setDealId("").setDealShortName("")
                .setState(TodoState.TODO_STATE_SUGGESTED)
                .setAutoState(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED).build(),
        )
        .build()

    @Test
    fun 分不出商機的待辦_直接按商機就加入_離線不能按_回應遺失重送只加入一次_可復原() {
        seedTwoDeals()
        seedDraft(draftWithUnresolved())
        show()
        openDraft("draft_a")
        waitForTag("draft-auto-unresolved:todo_unresolved")
        val choiceB = "draft-auto-unresolved-deal:todo_unresolved:$dealB"
        waitForTag(choiceB)
        assertTrue("同品牌兩個商機都要能選", compose.onAllNodes(tagMatcher("draft-auto-unresolved-deal:todo_unresolved:$dealA")).fetchSemanticsNodes().isNotEmpty())

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.onNodeWithTag(choiceB).assertIsNotEnabled()
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }

        api.dropNextAssignTodoDealResponse = true
        clickTag(choiceB)
        awaitPresenter {
            api.assignTodoDealCalls.size == 1 && presenter.ui.value.draft?.autoBusy == false &&
                vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }.state == TodoState.TODO_STATE_SUGGESTED
        }
        assertEquals("沒有網路，連上後才能加入", presenter.ui.value.notice?.message)

        clickTag(choiceB)
        awaitPresenter {
            val todo = vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }
            todo.state == TodoState.TODO_STATE_ADDED && todo.dealId == dealB &&
                todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_ANSWERED
        }
        assertEquals("重送沿用同一個編號", 2, api.assignTodoDealCalls.size)
        assertEquals(api.assignTodoDealCalls[0].clientMutationId, api.assignTodoDealCalls[1].clientMutationId)
        assertEquals("雲端只生效一次", 2L, api.serverDrafts["draft_a"]!!.revision)
        assertEquals("只加一件", 1, api.snapshot(dealB).todosList.count { it.todoId == "todo_unresolved" })
        assertEquals("沒有默默加到整場商機", 0, api.snapshot(dealA).todosList.count { it.todoId == "todo_unresolved" })
        assertEquals("已歸到〈品牌官網改版〉並加入待辦", presenter.ui.value.notice?.message)

        clickTag("draft-auto-expand")
        waitForTag("draft-auto-todo-undo:todo_unresolved")
        waitForText("歸到 品牌官網改版")
        clickTag("draft-auto-todo-undo:todo_unresolved")
        awaitPresenter {
            val todo = vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }
            todo.state == TodoState.TODO_STATE_SUGGESTED && todo.dealId.isBlank() &&
                todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNDONE
        }
        waitForTag("draft-auto-unresolved:todo_unresolved")
        assertEquals("復原後商機頁不再看到", 0, api.snapshot(dealB).todosList.count { it.todoId == "todo_unresolved" })

        // 改答另一個商機後仍可逐件復原。
        clickTag("draft-auto-unresolved-deal:todo_unresolved:$dealA")
        awaitPresenter {
            val todo = vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }
            todo.state == TodoState.TODO_STATE_ADDED && todo.dealId == dealA &&
                todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_ANSWERED
        }
        if (compose.onAllNodes(tagMatcher("draft-auto-details")).fetchSemanticsNodes().isEmpty()) clickTag("draft-auto-expand")
        waitForTag("draft-auto-todo-undo:todo_unresolved")
        clickTag("draft-auto-todo-undo:todo_unresolved")
        awaitPresenter {
            val todo = vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }
            todo.state == TodoState.TODO_STATE_SUGGESTED && todo.dealId.isBlank()
        }
        waitForTag("draft-auto-unresolved:todo_unresolved")
    }

    @Test
    fun 回答分不出商機_連點只送一次() {
        seedTwoDeals()
        seedDraft(draftWithUnresolved())
        show()
        openDraft("draft_a")
        waitForTag("draft-auto-unresolved:todo_unresolved")
        val choiceB = "draft-auto-unresolved-deal:todo_unresolved:$dealB"
        val gate = CompletableDeferred<Unit>()
        api.assignTodoDealGate = gate
        clickTag(choiceB)
        awaitPresenter { api.assignTodoDealCalls.size == 1 && presenter.ui.value.draft?.autoBusy == true }
        compose.waitForIdle()
        compose.onNodeWithTag(choiceB).assertIsNotEnabled()
        compose.onNodeWithTag(choiceB).performClick()
        compose.waitForIdle()
        assertEquals("連點不送第二次", 1, api.assignTodoDealCalls.size)
        gate.complete(Unit)
        awaitPresenter {
            vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }.state == TodoState.TODO_STATE_ADDED
        }
        assertEquals(1, api.assignTodoDealCalls.size)
    }

    @Test
    fun 待辦分頁按加入分不出的待辦_先讓使用者選商機而不是默默歸到整場() {
        seedTwoDeals()
        seedDraft(draftWithUnresolved())
        show()
        openDraft("draft_a")
        clickTag("draft-tab:Todo")
        waitForText("約下週三對齊")
        compose.swipeCard("todo-action-swipe:todo_unresolved", right = true)
        waitForTag("todo-deal-choices:todo_unresolved")
        assertEquals("還沒選商機前不加入", TodoState.TODO_STATE_SUGGESTED, vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }.state)
        assertEquals(0, api.snapshot(dealA).todosList.count { it.todoId == "todo_unresolved" })
        clickTag("todo-deal-choice:todo_unresolved:$dealB")
        awaitPresenter {
            val todo = vault.draft("draft_a").todosList.first { it.todoId == "todo_unresolved" }
            todo.state == TodoState.TODO_STATE_ADDED && todo.dealId == dealB
        }
        assertEquals("歸到使用者選的商機", 1, api.snapshot(dealB).todosList.count { it.todoId == "todo_unresolved" })
        assertEquals("不默默歸到整場商機", 0, api.snapshot(dealA).todosList.count { it.todoId == "todo_unresolved" })
    }

    @Test
    fun 只按歸屬復原_未動過的Missy待辦從商機頁消失_改過的留下並說明() {
        seedTwoDeals()
        seedDraft(autoAssignedDraft())
        show()
        openDraft("draft_a")
        waitForTag("draft-auto-todos")
        clickTag("draft-auto-expand")
        waitForTag("deal-auto-undo")
        clickTag("deal-auto-undo")
        awaitPresenter {
            val stored = vault.draft("draft_a")
            stored.autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE &&
                normalize(presenter.ui.value.notice?.message.orEmpty()) == "已復原歸屬，留下 1 件你改過的待辦"
        }
        val stored = vault.draft("draft_a")
        val untouched = stored.todosList.first { it.todoId == "todo_auto_1" }
        val kept = stored.todosList.first { it.todoId == "todo_auto_2" }
        assertEquals(TodoState.TODO_STATE_SUGGESTED, untouched.state)
        assertEquals("未動過的待辦留在原商機但不算已加入", dealA, untouched.dealId)
        assertEquals(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNDONE, untouched.autoState)
        assertEquals(TodoState.TODO_STATE_ADDED, kept.state)
        assertEquals(dealA, kept.dealId)
        assertEquals(com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_KEPT, kept.autoState)
        assertEquals(0, api.snapshot(dealA).todosList.count { it.todoId == "todo_auto_1" })
        assertEquals(1, api.snapshot(dealA).todosList.count { it.todoId == "todo_auto_2" })

        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        presenter.openDeal(dealA)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealA }
        waitForTag("missy-screen:Deal")
        compose.waitForDealLoaded()
        waitForText("我改過的待辦")
        assertFalse(
            "復原歸屬後不該在商機頁看到 Missy 沒動過的待辦",
            normalizedTexts("missy-screen:Deal").contains("整理 POS 欄位對照表寄給林經理"),
        )
    }

    // ---------------------------------------------------------------- 2. 改選與無殘影

    @Test
    fun 改選把草稿待辦一起移到新案_原案看不到這場的內容且有四秒復原() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A, movedTodo = "整理 POS 欄位對照表寄給林經理", movedFact = "預算由總部核准")
        show()
        openDraft("draft_a")
        waitForTag("deal-change")

        clickTag("deal-change")
        waitForTag("deal-action:PICK:$dealB")
        waitForText("品牌官網改版")
        clickTag("deal-action:PICK:$dealB")
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.dealId == dealB }
        waitForText("已移到〈晴禾選品・品牌官網改版〉")
        assertTrue("快訊要帶復原入口", compose.onAllNodes(hasText("復原")).fetchSemanticsNodes().isNotEmpty())

        // 卡片在記憶體裡已經到新案；本機草稿與案子內容要等回執（4 秒窗內不寫本機）。
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals(dealA, vault.draft("draft_a").dealId)

        // 回執到了以後：樂觀投影把草稿、待辦、事實移到新案，原案沒有殘影。
        flushDeals()
        awaitPresenter {
            vault.draft("draft_a").assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }
        clickTag("deal-open-brand")
        waitForTag("deal-card:$dealA")
        waitForTag("deal-card:$dealB")
        // 票 #367：待辦與事實在商機頁；兩個商機各進去看一次。
        presenter.openDeal(dealB)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealB }
        waitForTag("missy-screen:Deal")
        waitForText("整理 POS 欄位對照表寄給林經理")
        val newTexts = normalizedTexts("missy-screen:Deal")
        assertTrue("新案要看得到移過去的待辦：$newTexts", newTexts.contains("整理 POS 欄位對照表寄給林經理"))
        assertTrue("新案要看得到移過去的事實：$newTexts", newTexts.contains("預算由總部核准"))
        presenter.openBrand(brandId)
        presenter.openDeal(dealA)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealA }
        waitForTag("missy-screen:Deal")
        compose.waitForDealLoaded()
        val oldTexts = normalizedTexts("missy-screen:Deal")
        assertFalse("原案不該還看得到這場的待辦：$oldTexts", oldTexts.contains("整理 POS 欄位對照表寄給林經理"))
        assertFalse("原案不該還看得到這場的事實：$oldTexts", oldTexts.contains("預算由總部核准"))
        presenter.openBrand(brandId)
        waitForTag("deal-card:$dealA")

        assertEquals(1, api.appliedAssignments.size)
        val snapshotOld = api.snapshot(dealA)
        val snapshotNew = api.snapshot(dealB)
        assertFalse(snapshotOld.todosList.any { it.text == "整理 POS 欄位對照表寄給林經理" })
        assertTrue(snapshotNew.todosList.any { it.text == "整理 POS 欄位對照表寄給林經理" })
        assertTrue(snapshotNew.draftIdsList.contains("draft_a"))
        assertFalse(snapshotOld.draftIdsList.contains("draft_a"))
        assertFalse(normalizedTexts("deal-card:$dealA").contains("整理 POS 欄位對照表寄給林經理"))
    }

    // ---------------------------------------------------------------- 3. 開新案

    @Test
    fun 開新案點Missy建議短名稱chip建立並歸入() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A, suggested = "門市導入", movedTodo = "安排首週遠端協助匯入")
        show()
        openDraft("draft_a")

        compose.openNewDealPanel()
        waitForTag("deal-new-panel")
        waitForText("Missy 建議")
        clickTag("deal-suggest")
        waitForTag("deal-new-input")
        assertTrue("chip 要帶進輸入框", editableText() == "門市導入")
        clickTag("deal-action:NEW:draft_a")

        waitForText("已歸到")
        waitForText("門市導入")
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == "門市導入" }
        flushDeals()
        awaitPresenter { vault.legacyWrites().isEmpty() }
        val created = api.serverDeals.values.single { it.shortName == "門市導入" }
        assertEquals(created.dealId, vault.draft("draft_a").dealId)
        assertTrue(api.snapshot(created.dealId).todosList.any { it.text == "安排首週遠端協助匯入" })
    }

    @Test
    fun 未歸案第一次見品牌自行輸入短名稱與快捷效力相同() {
        seedDeal(dealA, "五店擴點", brandId = brandId, facts = listOf("五店：第一階段展店範圍"), todos = listOf("整理 POS 欄位對照表"))
        seedDraft(
            draftLabel(
                "draft_s", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                suggested = "品牌合作", todos = listOf("安排首週遠端協助匯入"),
                brandId = "brand_shanwu", brandDisplayName = "未命名品牌",
            ),
            brandId = "brand_shanwu",
        )
        show()
        openDraft("draft_s")
        waitForTag("deal-unassigned")
        waitForText("這場是哪個商機？")
        compose.onAllNodes(hasExactText("這場是")).assertCountEquals(0)

        compose.openNewDealPanel()
        waitForTag("deal-new-panel")
        waitForText("品牌合作")
        compose.onNode(hasSetText()).performTextReplacement("通路聯名")
        clickTag("deal-action:NEW:draft_s")
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == "通路聯名" }
        flushDeals()
        awaitPresenter { vault.legacyWrites().isEmpty() }
        val created = api.serverDeals.values.single { it.shortName == "通路聯名" }
        assertEquals("brand_shanwu", created.brandId)
        assertEquals(created.dealId, vault.draft("draft_s").dealId)
    }

    // ---------------------------------------------------------------- 4. 未歸案

    @Test
    fun 未歸案不顯示猜測_可從選品牌案子面板指定既有案() {
        seedTwoDeals()
        seedDraft(UNASSIGNED_BRAND)
        show()
        openDraft("draft_u")
        waitForTag("deal-unassigned")
        waitForText("這場是哪個商機？")
        compose.onAllNodes(hasExactText("這場是")).assertCountEquals(0)
        assertFalse(normalizedTexts("deal-unassigned").contains("五店擴點"))

        clickTag("deal-pick")
        // 同品牌那一列就是歸案卡的「改選」入口，沒網路時跟按鈕同一個答案。
        waitForTag("deal-action:PICK:$dealA")
        waitForText("選品牌或商機")
        waitForText("五店擴點")
        clickTag("deal-action:PICK:$dealA")
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.dealId == dealA }
        flushDeals()
        awaitPresenter { vault.legacyWrites().isEmpty() }
        assertEquals(dealA, api.serverDrafts["draft_u"]!!.dealId)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED.name,
            vault.draft("draft_u").assignmentStatus.name,
        )
    }

    // ---------------------------------------------------------------- 票 #337 快照還沒回來

    @Test
    fun 快照還沒回來時_品牌頁與案子頁不寫成沒有事實和待辦() {
        seedTwoDeals()
        val snapshots = CompletableDeferred<Unit>()
        api.snapshotGate = snapshots
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.size == 2 }
        waitForTag("deal-open-card:$dealA")

        val card = normalizedTexts("deal-card:$dealA")
        assertFalse("資料還在路上，卡片寫：$card", card.contains("還沒有下一步"))
        assertTrue("資料還在路上，卡片寫：$card", card.contains("正在讀取下一步"))

        presenter.openDeal(dealA)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealA }
        waitForTag("missy-screen:Deal")
        compose.onAllNodes(hasText("還沒有客戶在意的事")).assertCountEquals(0)

        snapshots.complete(Unit)
        waitForText("五店：第一階段展店範圍")
        compose.onAllNodes(tagMatcher("deal-data-loading")).assertCountEquals(0)
    }

    @Test
    fun 讀不到案子資料時_說沒讀到而不是沒有事實_之後讀到就換掉() {
        seedTwoDeals()
        api.offline = true
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.size == 2 }
        waitForText("還沒讀到下一步")

        val card = normalizedTexts("deal-card:$dealA")
        assertFalse(card, card.contains("還沒有下一步"))
        compose.onAllNodes(tagMatcher("deal-data-loading")).assertCountEquals(0)

        api.offline = false
        runBlocking { deals.refreshBrand(brandId) }
        waitForText("下一步：整理 POS 欄位對照表")
        compose.onAllNodes(hasText("還沒讀到下一步")).assertCountEquals(0)
    }

    @Test
    fun 讀失敗的商機頁_不當成讀取中_其餘區塊照舊() {
        seedTwoDeals()
        api.offline = true
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.size == 2 }
        waitForText("還沒讀到下一步")

        presenter.openDeal(dealA)

        waitForText("還沒讀到商機資料")
        waitForTag("status-update-open")
    }

    @Test
    fun 讀到了而案子本來就是空的_照舊寫還沒有() {
        seedDeal(dealA, "五店擴點")
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.size == 1 }

        waitForText("還沒有下一步")
        presenter.openDeal(dealA)
        waitForTag("missy-screen:Deal")
        waitForText("還沒有客戶在意的事")
        compose.onAllNodes(tagMatcher("deal-data-loading")).assertCountEquals(0)
    }

    @Test
    fun 剛登入案子清單還沒回來_由草稿補出來的卡片不寫成沒有事實() {
        // 剛登入：草稿已經同步下來，案子清單與快照都還在路上。
        seedDeal(dealA, "五店擴點", facts = listOf("五店：第一階段展店範圍"))
        vault.deleteDeal(dealA)
        seedDraft(
            draftLabel(
                "draft_a", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                todos = listOf("整理 POS 欄位對照表"),
            ),
        )
        val list = CompletableDeferred<Unit>()
        api.dealListGate = list
        show()
        presenter.openBrand(brandId)
        waitForTag("deal-card:$dealA")
        waitForText("下一步：整理 POS 欄位對照表")

        list.complete(Unit)
        presenter.openDeal(dealA)
        waitForTag("missy-screen:Deal")
        waitForText("五店：第一階段展店範圍")
    }

    @Test
    fun 剛登入案子清單還沒回來_品牌頁不寫成還沒有案子() {
        seedDeal(dealA, "五店擴點", facts = listOf("五店：第一階段展店範圍"))
        vault.deleteDeal(dealA)
        seedDraft(UNASSIGNED_BRAND)
        val list = CompletableDeferred<Unit>()
        api.dealListGate = list
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.brandId == brandId }
        waitForTag("brand-title")

        compose.onAllNodes(hasText("還沒有商機")).assertCountEquals(0)

        list.complete(Unit)
        waitForText("五店擴點")
    }

    @Test
    fun 從品牌頁出去開了新案再回來_新案的骨架要會結束() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A, suggested = "門市導入", movedTodo = "安排首週遠端協助匯入")
        show()
        presenter.openBrand(brandId)
        waitForText("下一步：整理 POS 欄位對照表")

        // 在品牌頁按 Missy 錄音，處理完直接開草稿：品牌頁的訂閱一直都在。
        openDraft("draft_a")
        compose.openNewDealPanel()
        waitForTag("deal-new-panel")
        clickTag("deal-suggest")
        waitForTag("deal-new-input")
        clickTag("deal-action:NEW:draft_a")
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == "門市導入" }
        flushDeals()
        awaitPresenter { api.serverDeals.values.any { it.shortName == "門市導入" } }
        val created = api.serverDeals.values.single { it.shortName == "門市導入" }.dealId
        awaitPresenter { vault.draft("draft_a").dealId == created }

        clickTag("deal-open-brand")
        waitForTag("deal-card:$created")
        presenter.openDeal(created)
        waitForTag("missy-screen:Deal")
        waitForText("安排首週遠端協助匯入")
        // 網路正常、沒有任何東西在路上：骨架不能一直留著。
        compose.waitUntil(10_000) {
            compose.onAllNodes(tagMatcher("deal-data-loading")).fetchSemanticsNodes().isEmpty()
        }
    }

    // ---------------------------------------------------------------- 5. 品牌頁兩案

    @Test
    fun 品牌頁用短名稱分兩案_各自下一步互不混_點進去看事實() {
        seedTwoDeals()
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.size == 2 }
        waitForText("五店擴點")
        waitForText("品牌官網改版")
        waitForText("下一步：整理 POS 欄位對照表")
        waitForText("下一步：寄改版報價給林經理")

        val textsA = normalizedTexts("deal-card:$dealA")
        val textsB = normalizedTexts("deal-card:$dealB")
        assertTrue(textsA.contains("整理 POS 欄位對照表"))
        assertFalse(textsA.contains("寄改版報價給林經理"))
        assertTrue(textsB.contains("寄改版報價給林經理"))
        assertFalse(textsB.contains("整理 POS 欄位對照表"))

        presenter.openDeal(dealB)
        waitForTag("missy-screen:Deal")
        waitForText("官網改版範圍：首頁＋商品頁")
        waitForText("會員系統：改版後一起接上")
        compose.onAllNodes(hasText("五店：第一階段展店範圍")).assertCountEquals(0)
    }

    @Test
    fun 雲端品牌id與錄音id無關時品牌頁與歸案仍用雲端id與名稱() {
        val cloudBrandId = "brand_cloud_9f3a"
        val cloudBrandName = "雲端辨識品牌"
        val cloudDealA = "deal_cloud_a"
        val cloudDealB = "deal_cloud_b"
        seedDeal(cloudDealA, "雲端案一", brandId = cloudBrandId, brandDisplayName = cloudBrandName, facts = listOf("雲端案一事實"), todos = listOf("雲端案一待辦"))
        seedDeal(cloudDealB, "雲端案二", brandId = cloudBrandId, brandDisplayName = cloudBrandName, facts = listOf("雲端案二事實"))
        val draft = dealLabelDraft(
            "draft_cloud",
            "",
            "",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            suggestedShortName = "雲端新案",
            conclusion = "第一次合作",
        ).toBuilder()
            .setRecordingId("rec_unrelated_abc123")
            .setBrandId(cloudBrandId)
            .setBrandDisplayName(cloudBrandName)
            .build()
        vault.saveDraft(draft)
        api.seedDraft(draft)
        show()
        openDraft("draft_cloud")
        waitForTag("deal-unassigned")
        awaitPresenter { presenter.ui.value.draft?.deal?.brandId == cloudBrandId }
        assertEquals(cloudBrandName, presenter.ui.value.draft?.deal?.brandDisplayName)

        compose.openNewDealPanel()
        waitForTag("deal-new-panel")
        compose.onNode(hasSetText()).performTextReplacement("雲端新案")
        clickTag("deal-action:NEW:draft_cloud")
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == "雲端新案" }
        waitForText("$cloudBrandName・雲端新案")
        flushDeals()
        awaitPresenter { vault.legacyWrites().isEmpty() }
        val created = api.serverDeals.values.single { it.shortName == "雲端新案" }
        assertEquals(cloudBrandId, created.brandId)
        assertEquals(cloudBrandName, created.brandDisplayName)

        clickTag("deal-open-brand")
        awaitPresenter { presenter.ui.value.brandPage?.brandId == cloudBrandId }
        assertEquals(cloudBrandName, presenter.ui.value.brandPage?.brandDisplayName)
        waitForTag("brand-title")
        waitForText(cloudBrandName)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.size == 3 }
        waitForTag("deal-card:$cloudDealA")
        waitForTag("deal-card:$cloudDealB")
    }

    // ---------------------------------------------------------------- 6. 離線佇列

    @Test
    fun 離線時歸案按鈕不亮_滑了彈回_不排隊也不改本機() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.awaitCardAction("deal-action-swipe:draft_a", "確認歸入", available = true)
        network.setOnline(false)
        api.offline = true
        awaitPresenter { presenter.ui.value.draft?.deal?.actions?.confirm == false }

        // 每個入口同一個答案：確認拉不動。
        compose.assertCardActionUnavailable("deal-action-swipe:draft_a", "確認歸入")

        // 滑：彈回原狀，只閃一下離線圖示。
        compose.onNodeWithTag("deal-card").performTouchInput { swipeRight() }
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-confirm-offline"), 5_000)
        awaitPresenter { presenter.ui.value.draft?.deal?.status == DealAssignmentStateUi.SUGGESTED }

        // 改選與開新案也一樣：打得下字，但按不下去。
        compose.onNodeWithTag("deal-change").performClick()
        waitForTag("deal-action:PICK:$dealB")
        compose.onNodeWithTag("deal-action:PICK:$dealB").assertIsNotEnabled()
        clickTag("brand-picker-dismiss")
        compose.openNewDealPanel()
        waitForTag("deal-new-panel")
        compose.onNode(hasSetText()).performTextReplacement("通路聯名")
        compose.onNodeWithTag("deal-action:NEW:draft_a").assertIsNotEnabled()
        assertEquals("通路聯名", editableText())

        // 雲端什麼都沒收到、本機沒變、佇列也沒有東西。
        flushDeals()
        assertEquals(0, api.assignCalls.size)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals(1L, vault.draftRow("draft_a")!!.revision)

        // 連上網就按得下去，同一個 client_mutation_id 只生效一次。
        network.setOnline(true)
        api.offline = false
        awaitPresenter { presenter.ui.value.draft?.deal?.actions?.confirm == true }
        compose.onNodeWithTag("deal-new-close").performClick()
        compose.confirmDealBySwipe("draft_a")
        flushDeals()
        awaitPresenter {
            vault.draft("draft_a").assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }
        assertEquals(listOf("cm_deal_1"), api.appliedAssignments)
        assertEquals(2L, vault.draftRow("draft_a")!!.revision)
        assertEquals(dealA, api.serverDrafts["draft_a"]!!.dealId)

        // 送完再 flush 一次不會重送：記憶體那一筆已經收掉，雲端也不會多收一份。
        val callsAfter = api.assignCalls.size
        flushDeals()
        assertEquals("再 flush 不會重送", callsAfter, api.assignCalls.size)
        assertEquals(1, api.appliedAssignments.size)
    }

    // ---------------------------------------------------------------- 6. 雲端衝突

    @Test
    fun 雲端回衝突時以雲端為準並告訴業務() {
        seedTwoDeals()
        seedDeal(dealC, "第四季回顧", facts = listOf("第四季方向"), todos = listOf("回顧去年合作"))
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.awaitCardAction("deal-action-swipe:draft_a", "確認歸入", available = true)

        // 另一台先改選了：伺服器版號 2、歸到第四季回顧。
        api.advanceAssignmentExternally("draft_a", dealC, "第四季回顧")
        compose.confirmDealBySwipe("draft_a")
        waitForText("已歸到")
        flushDeals()

        awaitPresenter { presenter.ui.value.notice?.message?.contains("別台改過") == true }
        val notice = presenter.ui.value.notice?.message.orEmpty()
        assertTrue("要告訴業務衝突：$notice", notice.contains("第四季回顧"))
        waitForText("別台改過")
        awaitPresenter { presenter.ui.value.draft?.deal?.dealId == dealC }
        assertEquals(dealC, vault.draft("draft_a").dealId)
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals(2L, vault.draftRow("draft_a")!!.revision)
        assertTrue(vault.legacyWrites().none { it.route == MutationRoute.DRAFT_ASSIGN })
        assertTrue(api.appliedAssignments.isEmpty())
    }

    // ---------------------------------------------------------------- 連點確認／改選

    @Test
    fun 連點確認與改選只送一次() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        seedDraft(
            draftLabel(
                "draft_b", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
                suggested = "門市導入",
            ),
        )
        show()
        openDraft("draft_a")
        compose.awaitCardAction("deal-action-swipe:draft_a", "確認歸入", available = true)

        // 快速連按兩次：資料層在同一幀內就要擋下第二次。
        presenter.confirmDeal("draft_a")
        val first = requireNotNull(deals.onlineAssignment("draft_a")).clientMutationId
        presenter.confirmDeal("draft_a")
        presenter.assignDeal("draft_b", dealB)
        presenter.assignDeal("draft_b", dealB)
        // 同一份草稿只留一筆在路上：第二次連按不會換一個 id，也不會排進佇列。
        assertEquals(first, deals.onlineAssignment("draft_a")?.clientMutationId)
        assertTrue(vault.legacyWrites().isEmpty())

        flushDeals()
        assertEquals("兩張草稿各送一次", 2, api.assignCalls.size)
        assertEquals("每張各一個 id", 2, api.assignCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(2, api.appliedAssignments.size)
        assertEquals(dealA, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals(dealB, api.serverDrafts["draft_b"]!!.dealId)
    }

    // ---------------------------------------------------------------- 4 秒復原

    @Test
    fun 確認後顯示四秒復原快訊_按復原撤銷未送出的確認() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.awaitCardAction("deal-action-swipe:draft_a", "確認歸入", available = true)
        compose.confirmDealBySwipe("draft_a")
        waitForText("已歸到〈晴禾選品・五店擴點〉")
        waitForText("復原")
        compose.onNode(hasText("復原") and hasClickable()).performClick()
        awaitPresenter {
            presenter.ui.value.draft?.deal?.dealId == dealA &&
                presenter.ui.value.draft?.deal?.status == DealAssignmentStateUi.SUGGESTED
        }
        awaitPresenter { vault.legacyWrites().isEmpty() }
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        flushDeals()
        assertEquals("復原後不可再送確認", 0, api.assignCalls.size)
        assertEquals(0, api.appliedAssignments.size)
    }

    @Test
    fun 四秒內復原回到原案不留殘影() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A, movedTodo = "整理 POS 欄位對照表寄給林經理")
        show()
        openDraft("draft_a")
        waitForTag("deal-change")
        clickTag("deal-change")
        waitForTag("deal-action:PICK:$dealB")
        clickTag("deal-action:PICK:$dealB")
        waitForText("已歸到")
        awaitPresenter { presenter.ui.value.draft?.deal?.dealId == dealB }

        // 4 秒內、還沒送出：按快訊上的復原直接在同一個本機交易撤銷，不往雲端送。
        compose.waitUntilAtLeastOneExists(hasText("復原"), 5_000)
        compose.onNode(hasText("復原") and hasClickable()).performClick()
        awaitPresenter { presenter.ui.value.draft?.deal?.dealId == dealA }
        waitForText("五店擴點")
        awaitPresenter { vault.legacyWrites().isEmpty() }
        assertEquals(
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED.name,
            vault.draft("draft_a").assignmentStatus.name,
        )
        assertEquals(1L, api.serverDrafts["draft_a"]!!.revision)
        assertEquals(1L, vault.draftRow("draft_a")!!.revision)
        flushDeals()
        assertEquals("撤銷後上線也不該送出", 0, api.assignCalls.size)
        assertEquals(0, api.appliedAssignments.size)
        assertEquals(1L, api.serverDrafts["draft_a"]!!.revision)
        assertTrue(api.snapshot(dealA).todosList.any { it.text == "整理 POS 欄位對照表寄給林經理" })
        assertFalse(api.snapshot(dealB).todosList.any { it.text == "整理 POS 欄位對照表寄給林經理" })

        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage != null }
        waitForTag("deal-card:$dealA")
        assertTrue(normalizedTexts("deal-card:$dealA").contains("整理 POS 欄位對照表"))
        assertFalse(normalizedTexts("deal-card:$dealB").contains("整理 POS 欄位對照表"))
    }

    // ---------------------------------------------------------------- 換帳號晚到回執

    @Test
    fun 換帳號後晚到的回執與衝突通知不影響新帳號() {
        seedTwoDeals()
        seedDeal(dealC, "第四季回顧", facts = listOf("第四季方向"), todos = listOf("回顧去年合作"))
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.awaitCardAction("deal-action-swipe:draft_a", "確認歸入", available = true)
        api.advanceAssignmentExternally("draft_a", dealC, "第四季回顧")
        // 先讓甲帳號的確認排進佇列，再讓雲端把回應卡住。
        presenter.confirmDeal("draft_a")
        val gate = CompletableDeferred<Unit>()
        api.returnGate = gate
        val computed = CountDownLatch(1)
        api.onAssignComputed = { computed.countDown() }
        clock.now += 4_000
        val flushJob = scope.launch(Dispatchers.IO) { repository.flushOnlineAssignments() }
        assertTrue("甲的歸案要真的送到假雲端", computed.await(5, TimeUnit.SECONDS))
        assertEquals(1, api.assignCalls.size)

        // 切到乙帳號：乙有自己的資料庫、案子與畫面。
        val vaultB = Vault(testDatabase(), clock, { taipei })
        val apiB = DealFakeCloud()
        val dealsB = DealCoordinator(vaultB, apiB, clock, { taipei }, scheduleFlush = {})
        val noticesB = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val repoB = buildRepository(vaultB, apiB, dealsB, noticesB, "ws_b")
        val draftB = draftLabel(
            "draft_b", "deal_b", "乙案", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            brandId = "brand_b", brandDisplayName = "乙品牌",
        )
        vaultB.saveDraft(draftB)
        apiB.seedDraft(draftB)
        val dealB = Deal.newBuilder()
            .setWorkspaceId("ws_b")
            .setDealId("deal_b")
            .setBrandId("brand_b")
            .setBrandDisplayName("乙品牌")
            .setShortName("乙案")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vaultB.saveDeal(dealB)
        apiB.seedDeal(dealB, listOf(dealFact("f_b", "brand_b", "乙案事實")), emptyList())

        presenter.bind(repoB)
        awaitPresenter { presenter.boundWorkspace.value == "ws_b" }
        presenter.openDraftById("draft_b", DraftTab.Summary)
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == "乙案" }
        waitForText("乙案")

        // 放行甲帳號晚到的衝突回執與通知：只能寫回甲的資料庫，乙的畫面與快訊不受影響。
        gate.complete(Unit)
        runBlocking { flushJob.join() }
        repeat(20) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        assertEquals("ws_b", presenter.boundWorkspace.value)
        assertEquals("乙案", presenter.ui.value.draft?.deal?.shortName)
        assertNull(presenter.ui.value.notice)
        compose.onAllNodes(hasText("別台改過")).assertCountEquals(0)
        awaitPresenter { vault.legacyWrites().isEmpty() }
        assertEquals(dealC, api.serverDrafts["draft_a"]!!.dealId)
        assertEquals(dealC, vault.draft("draft_a").dealId)
        assertEquals("deal_b", vaultB.draft("draft_b").dealId)
        assertTrue(apiB.assignCalls.isEmpty())
    }

    // ------------------------------------------------------------ 票 #411 商機頁 MEDDIC 小蛇卡

    @Test
    fun 小蛇卡展開六格_點格看來源_點來源開那場草稿的MEDDIC() {
        seedTwoDeals()
        seedMeddicDraft()
        openDealPage(dealA)
        awaitPresenter { meddicText().contains("MEDDIC 1／6 有依據") }
        assertTrue(meddicText(), meddicText().contains("缺：決策標準、決策流程、痛點、內部支持者"))
        assertTrue(meddicText(), meddicText().contains("待確認：量化指標"))
        assertTrue("階段進度條要在小蛇卡上面", top("stage-ladder") < top("deal-meddic"))

        clickScrolled("deal-meddic")
        waitForTag("meddic-cell-E")
        assertTrue(normalizedTexts("meddic-cell-E").contains("有原文"))
        assertTrue(normalizedTexts("meddic-cell-E").contains("1 個來源"))
        assertTrue(normalizedTexts("meddic-cell-M").contains("待確認"))
        assertTrue(normalizedTexts("meddic-cell-I").contains("缺口"))
        clickScrolled("meddic-cell-E")
        waitForTag("meddic-source-draft_m")
        val source = normalizedTexts("meddic-source-draft_m")
        assertTrue(source, source.contains("12月10日（四）"))
        assertTrue(source, source.contains("「總部這邊就能簽」"))

        clickTag("meddic-source-draft_m")

        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_m" }
        assertEquals(DraftTab.Summary, presenter.ui.value.tab)
    }

    @Test
    fun 草稿上補答了待查_回商機頁那一格變成你補的() {
        seedTwoDeals()
        seedMeddicDraft()
        openDealPage(dealA)
        awaitPresenter { meddicText().contains("MEDDIC 1／6 有依據") }
        // 開頁會補拉快照；等它讀完再改，才能確定是「待查變了」讓卡片重算。
        api.offline = true
        repeat(100) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        val card = vault.pendingCard("pending_m")!!
        vault.savePending(
            card.copy(question = card.question.toBuilder().setStatus(PendingStatus.PENDING_STATUS_ANSWERED).build(), answer = "省下三成人工核對"),
        )

        awaitPresenter { meddicText().contains("MEDDIC 2／6 有依據") }
        clickScrolled("deal-meddic")
        clickScrolled("meddic-cell-M")
        waitForTag("meddic-source-draft_m")
        assertTrue(normalizedTexts("meddic-source-draft_m").contains("省下三成人工核對"))
    }

    @Test
    fun 更新狀況答好的待查_草稿頁寫已確認_也看得到答案() {
        seedTwoDeals()
        seedMeddicDraft(confirmable = true)
        vault.applyDealUpdateResult(
            dealA,
            com.toptomcruise.missy.v2.DealUpdateApplyResult.newBuilder().addItems(
                com.toptomcruise.missy.v2.DealUpdateApplyItemResult.newBuilder().setApplied(true).setItem(
                    com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setAnswerPending(
                        com.toptomcruise.missy.v2.DealUpdateAnswerPending.newBuilder()
                            .setPendingId("pending_m")
                            .setAnswer("每店每月省 40 小時")
                            .setQuote("每店每月省 40 小時"),
                    ),
                ),
            ).build(),
        )
        assertEquals("每店每月省 40 小時", vault.pendingCard("pending_m")!!.answer)
        show()
        presenter.openDraftById("draft_m", DraftTab.Meddic)
        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_m" }
        clickScrolled("draft-confirmed-facets")

        waitForText("已確認")
        waitForText("每店每月省 40 小時")
    }

    @Test
    fun 草稿上右滑確認待查_草稿和商機頁都寫已確認_另一支手機重抓也是() {
        seedTwoDeals()
        seedMeddicDraft(confirmable = true)
        show()
        presenter.openDraftById("draft_m", DraftTab.Meddic)
        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_m" }
        waitForText("指標一年省三成人力")

        clickScrolled("pending-open:pending_m")
        clickScrolled("pending-action:CONFIRM:pending_m")
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushOnlineDecisions() }

        waitForText("已確認")
        compose.onAllNodes(androidx.compose.ui.test.hasText("你補的")).assertCountEquals(0)

        val vaultB = Vault(testDatabase(), clock, { taipei })
        val dealsB = DealCoordinator(vaultB, api, clock, { taipei }, scheduleFlush = {})
        presenter.bind(buildRepository(vaultB, api, dealsB, MutableSharedFlow(extraBufferCapacity = 8), "ws_test"))
        presenter.openBrand(brandId)
        waitForTag("deal-open-card:$dealA")
        clickTag("deal-open-card:$dealA")
        awaitPresenter { meddicText().contains("MEDDIC 2／6 有依據") }
        clickScrolled("deal-meddic")
        waitForTag("meddic-cell-M")
        assertTrue(normalizedTexts("meddic-cell-M"), normalizedTexts("meddic-cell-M").contains("已確認"))
    }

    @Test
    fun 換手機_本機沒有那份草稿_數字一樣_點來源先抓下來再開() {
        seedTwoDeals()
        api.seedDraft(meddicDraft())
        openDealPage(dealA)
        awaitPresenter { meddicText().contains("MEDDIC 1／6 有依據") }
        clickScrolled("deal-meddic")
        clickScrolled("meddic-cell-E")

        clickTag("meddic-source-draft_m")

        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_m" }
        assertEquals(DraftTab.Summary, presenter.ui.value.tab)
    }

    @Test
    fun 沒有網路_小蛇卡照手機上次存的顯示() {
        seedTwoDeals()
        api.seedDraft(meddicDraft())
        openDealPage(dealA)
        awaitPresenter { meddicText().contains("MEDDIC 1／6 有依據") }

        network.setOnline(false)
        api.offline = true
        awaitPresenter { !presenter.ui.value.sync.online }
        presenter.goBack()
        clickTag("deal-open-card:$dealA")

        waitForTag("deal-meddic")
        awaitPresenter { meddicText().contains("MEDDIC 1／6 有依據") }
    }

    @Test
    fun 還沒開過會_寫0_6_展開六格都是缺口() {
        seedTwoDeals()
        openDealPage(dealB)

        awaitPresenter { meddicText().contains("MEDDIC 0／6 有依據") }
        clickScrolled("deal-meddic")
        waitForTag("meddic-cell-C")
        listOf("M", "E", "D1", "D2", "I", "C").forEach {
            assertTrue(it, normalizedTexts("meddic-cell-$it").contains("缺口"))
        }
        clickScrolled("meddic-cell-M")
        waitForText("還沒有內容")
    }

    private fun customAction(label: String) = androidx.compose.ui.test.SemanticsMatcher("有自訂動作 $label") { node ->
        !node.config.isMergingSemanticsOfDescendants &&
            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.CustomActions)?.any { it.label == label } == true
    }

    private fun meddicText(): String =
        if (compose.onAllNodes(tagMatcher("deal-meddic")).fetchSemanticsNodes().isEmpty()) "" else normalizedTexts("deal-meddic")

    /** 一場歸到五店擴點的會議：決策者有原話、指標還待查。 */
    private fun meddicDraft(confirmable: Boolean = false): Draft {
        fun evidence(key: String) = com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
            .setEvidenceId("ev_$key")
            .setDraftId("draft_m")
            .setFacetKey(key)
            .setPoint("重點 $key")
            .setRevision(1)
        return draftLabel("draft_m", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .toBuilder()
            .setOccurredAt(timestampOf("2026-12-10T02:00:00Z"))
            .addEvidence(
                evidence("E")
                    .setStatus(com.toptomcruise.missy.v2.FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)
                    .addSourceRefs(com.toptomcruise.missy.v2.LocalSourceRef.newBuilder().setExcerpt("總部這邊就能簽")),
            )
            .addEvidence(
                evidence("M")
                    .setStatus(com.toptomcruise.missy.v2.FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING)
                    .setPendingId("pending_m"),
            )
            .addPending(
                com.toptomcruise.missy.v2.PendingQuestion.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setPendingId("pending_m")
                    .setDraftId("draft_m")
                    .setStatus(PendingStatus.PENDING_STATUS_OPEN)
                    .setConfirmable(confirmable)
                    .setRevision(1),
            )
            .apply {
                if (confirmable) {
                    setFramework(
                        com.toptomcruise.missy.v2.MeddicFramework.newBuilder().addAllFacets(
                            listOf("M", "E").mapIndexed { index, key ->
                                com.toptomcruise.missy.v2.MeddicFacet.newBuilder().setKey(key).setLabel(key).setOrder(index + 1).build()
                            },
                        ),
                    )
                    setSummary(
                        summaryBuilder.addPoints(
                            com.toptomcruise.missy.v2.SummaryPoint.newBuilder()
                                .setText("指標一年省三成人力")
                                .setPendingId("pending_m")
                                .setSourceRef(com.toptomcruise.missy.v2.LocalSourceRef.newBuilder().setExcerpt("可以省三成")),
                        ),
                    )
                }
            }
            .build()
    }

    private fun seedMeddicDraft(confirmable: Boolean = false) {
        val draft = meddicDraft(confirmable)
        vault.saveDraft(draft)
        api.seedDraft(draft)
    }

    // ------------------------------------------------------------ 票 #413 推進清單

    // 會後草稿建議勾哪一項、填哪個條件。

    private fun openDraftWithSuggestions(seed: () -> Unit) {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        seed()
        show()
        openDraft("draft_a")
        waitForTag("draft-progress")
    }

    private fun suggestSigning() = api.suggestProgress(
        dealA,
        "draft_a",
        "signing_date",
        com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate("2027-01-08"),
        "一月八號簽約",
    )

    private fun card(itemId: String): String = normalizedTexts("draft-progress:$itemId")

    @Test
    fun 草稿建議_開草稿就讀到_按確認寫進清單_收成已記到商機_可以復原() {
        openDraftWithSuggestions { suggestSigning() }
        assertTrue(card("signing_date"), card("signing_date").contains("簽約日") && card("signing_date").contains("「一月八號簽約」"))

        clickScrolled("draft-progress:signing_date:yes")

        awaitPresenter { card("signing_date").contains("已記到商機") }
        assertEquals("2027-01-08", api.serverProgress[dealA]!!.entriesList.single().value.date)

        clickScrolled("draft-progress:signing_date:restore")

        awaitPresenter { tagCount("draft-progress:signing_date:yes") == 1 }
    }

    @Test
    fun 草稿建議_不採用收起來_清單不動() {
        openDraftWithSuggestions { api.suggestProgress(dealA, "draft_a", "contract_signed_back", quote = "合約寄回來了") }

        clickScrolled("draft-progress:contract_signed_back:no")

        awaitPresenter { card("contract_signed_back").contains("不採用") && tagCount("draft-progress:contract_signed_back:yes") == 0 }
        assertEquals(0, api.serverProgress[dealA]!!.entriesCount)
    }

    @Test
    fun 草稿建議_你填過不同的日期_兩個都列出來_留目前就不動() {
        openDraftWithSuggestions {
            api.changeProgress(dealA, "signing_date") {
                it.setValue(com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate("2027-02-01"))
            }
            suggestSigning()
        }
        assertTrue(card("signing_date"), card("signing_date").contains("目前") && card("signing_date").contains("這次"))
        assertTrue(card("signing_date").contains("留目前") && card("signing_date").contains("用這次"))

        clickScrolled("draft-progress:signing_date:no")

        awaitPresenter { card("signing_date").contains("留目前的值") }
        assertEquals("2027-02-01", api.serverProgress[dealA]!!.entriesList.single().value.date)
    }

    @Test
    fun 草稿建議_別台剛改過_按確認不蓋掉_換成兩個一起列() {
        openDraftWithSuggestions { suggestSigning() }
        api.changeProgress(dealA, "signing_date") {
            it.setValue(com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate("2027-02-01"))
        }

        clickScrolled("draft-progress:signing_date:yes")

        awaitPresenter { presenter.ui.value.notice?.message == "剛在別處改過，先顯示最新的" && card("signing_date").contains("用這次") }
        assertEquals("2027-02-01", api.serverProgress[dealA]!!.entriesList.single().value.date)
    }

    @Test
    fun 草稿建議_沒網路看得到不能按() {
        openDraftWithSuggestions { suggestSigning() }

        network.setOnline(false)

        awaitPresenter { card("signing_date").isNotEmpty() && !presenter.ui.value.sync.online }
        compose.onNodeWithTag("draft-progress:signing_date:yes").assertIsNotEnabled()
        compose.onNodeWithTag("draft-progress:signing_date:no").assertIsNotEnabled()
        assertTrue(normalizedTexts("draft-progress").contains("沒有網路，連上後才能改"))
    }

    @Test
    fun 推進_勾完成再加一句備註_雲端記下_畫面寫完成與日期() {
        seedTwoDeals()
        api.changeProgress(dealA, "cross_department_briefing") { it.setDone(true).setNote("研發與行銷都到了") }
        openDealPage(dealA)
        // 票 #543：商機頁不再有推進清單；痛點、指標、支持者、決策者只在小蛇卡。
        assertEquals(0, tagCount("deal-progress"))
        assertEquals(0, tagCount("progress-identify_pain"))

        openStageSheet()
        waitForTag("stage-recorded:cross_department_briefing")
        val row = recordedRow("cross_department_briefing")
        assertTrue(row, row.contains("跨部門提報：研發與行銷都到了"))
        assertTrue(row, row.contains("12月"))
    }

    @Test
    fun 推進_取消勾選_四秒內復原_勾和備註都回來() {
        seedTwoDeals()
        api.changeProgress(dealA, "cross_department_briefing") { it.setDone(true).setNote("研發也到了") }
        openDealPage(dealA)

        // 舊紀錄（完成＋備註＋日期）在階段紀錄面板看得到；資料層取消勾選＋復原仍保留備註。
        openStageSheet()
        waitForTag("stage-recorded:cross_department_briefing")
        assertTrue(recordedRow("cross_department_briefing"), recordedRow("cross_department_briefing").contains("研發也到了"))
        presenter.dismissDealStage()

        presenter.checkDealProgress("cross_department_briefing", false, "")
        awaitPresenter { presenter.ui.value.notice?.message == "取消勾選了" }
        assertEquals(false, api.serverProgress[dealA]!!.entriesList.single().done)

        compose.onNode(hasExactText("復原") and hasClickable()).performClick()
        awaitPresenter { api.serverProgress[dealA]!!.entriesList.single().done }
        assertEquals("研發也到了", api.serverProgress[dealA]!!.entriesList.single().note)

        openStageSheet()
        waitForTag("stage-recorded:cross_department_briefing")
        val restored = recordedRow("cross_department_briefing")
        assertTrue(restored, restored.contains("研發也到了") && restored.contains("12月14日"))
    }

    @Test
    fun 推進_付款條件選驗收後_天數超出範圍先擋下_改對了照著寫_清掉可以復原() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        // 天數驗證規則仍在：超過 365 天先擋下。
        val badTerms = com.toptomcruise.missy.v2.DealPaymentTerms.newBuilder()
            .setOption(com.toptomcruise.missy.v2.DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS)
            .setDays(400)
            .build()
        assertEquals(
            "天數要在 0 到 365 之間",
            com.toptomcruise.missy.v2.data.domain.paymentTermsProblem(badTerms),
        )

        val goodTerms = com.toptomcruise.missy.v2.DealTermValue.newBuilder().setPaymentTerms(
            com.toptomcruise.missy.v2.DealPaymentTerms.newBuilder()
                .setOption(com.toptomcruise.missy.v2.DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_ACCEPTANCE_THEN_DAYS)
                .setDays(30),
        ).build()
        api.changeProgress(dealA, "payment_terms") { it.setValue(goodTerms) }
        openDealPage(dealA)
        openStageSheet()
        waitForTag("stage-recorded:payment_terms")
        assertTrue(recordedRow("payment_terms"), recordedRow("payment_terms").contains("驗收後 30 天"))
        presenter.dismissDealStage()

        presenter.saveDealTerm("payment_terms", null)
        awaitPresenter { api.serverProgress[dealA]!!.entriesList.none { it.itemId == "payment_terms" && it.hasValue() } }
        compose.onNode(hasExactText("復原") and hasClickable()).performClick()
        awaitPresenter { api.serverProgress[dealA]!!.entriesList.any { it.itemId == "payment_terms" && it.hasValue() } }

        openStageSheet()
        waitForTag("stage-recorded:payment_terms")
        assertTrue(recordedRow("payment_terms"), recordedRow("payment_terms").contains("驗收後 30 天"))
    }

    @Test
    fun 推進_文字條件和付款方式_存好畫面照著寫() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        api.changeProgress(dealA, "seal_process_timeline") {
            it.setValue(com.toptomcruise.missy.v2.DealTermValue.newBuilder().setText("十二月底用印"))
        }
        api.changeProgress(dealA, "payment_method") {
            it.setValue(
                com.toptomcruise.missy.v2.DealTermValue.newBuilder()
                    .setPaymentMethod(com.toptomcruise.missy.v2.DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE),
            )
        }
        openDealPage(dealA)
        openStageSheet()
        waitForTag("stage-recorded:seal_process_timeline")
        assertTrue(recordedRow("seal_process_timeline"), recordedRow("seal_process_timeline").contains("十二月底用印"))
        assertTrue(recordedRow("payment_method"), recordedRow("payment_method").contains("支票"))
    }

    @Test
    fun 推進_看全部階段_每階寫做了幾項() {
        seedTwoDeals()
        api.changeProgress(dealA, "executive_value_restatement") { it.setDone(true) }
        openDealPage(dealA)
        assertEquals(0, tagCount("deal-progress"))

        openStageSheet()
        waitForTag("stage-recorded-empty")

        clickTag("stage-choice:PROPOSAL")
        waitForTag("stage-recorded:executive_value_restatement")
        assertTrue(recordedRow("executive_value_restatement"), recordedRow("executive_value_restatement").contains("高層會議重述價值"))

        clickTag("stage-choice:NEGOTIATION")
        waitForTag("stage-recorded-empty")
    }

    @Test
    fun 推進_小蛇卡有依據加上開過會_都算_勾完這一階建議下一階_按確認才改() {
        seedTwoDeals()
        seedProspectMeeting()
        openDealPage(dealA)
        openStageSheet()
        waitForTag("stage-recorded:first_sales_meeting")
        assertTrue(recordedRow("first_sales_meeting"), recordedRow("first_sales_meeting").contains("約到第一場業務會議"))
        presenter.dismissDealStage()
        assertEquals(0, tagCount("progress-suggestion"))

        presenter.checkDealProgress("cross_department_briefing", true, "")

        awaitPresenter { tagCount("progress-suggestion") == 1 }
        assertTrue(normalizedTexts("progress-suggestion").contains("建議進入：提案／報價"))
        assertEquals("還沒按確認，階段不動", "階段：潛在", ladder())
        assertEquals(0, api.dealStageCalls.size)

        clickScrolled("progress-confirm")

        awaitPresenter { ladderOrNull() == "階段：提案／報價" && tagCount("progress-suggestion") == 0 }
        assertEquals(listOf(DealStage.DEAL_STAGE_PROPOSAL), api.dealStageCalls.map { it.stage })
    }

    @Test
    fun 推進_按忽略就收起_重開也不出現_多做完一項才再提() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        seedNegotiationDone(dealA)
        openDealPage(dealA)
        waitForTag("progress-suggestion")

        clickScrolled("progress-dismiss")

        awaitPresenter { tagCount("progress-suggestion") == 0 }
        assertEquals(5, api.dismissCalls.single().size)
        assertEquals("階段：議價", ladder())

        presenter.goBack()
        clickTag("deal-open-card:$dealA")
        waitForTag("stage-ladder")
        assertEquals(0, tagCount("deal-progress"))
        assertEquals(0, tagCount("progress-suggestion"))

        presenter.checkDealProgress("contract_signed_back", true, "")

        awaitPresenter { tagCount("progress-suggestion") == 1 }
    }

    @Test
    fun 推進_忽略第一次送出失敗_又多完成幾項_再按忽略要成功() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        seedNegotiationDone(dealA)
        openDealPage(dealA)
        waitForTag("progress-suggestion")

        api.loseDismissResponse = true
        clickScrolled("progress-dismiss")
        awaitPresenter { presenter.ui.value.notice?.message == "推進清單沒有改成，再試一次" }
        // 會後多了一場會議：那幾項自動算完成，清單版本沒有跟著走。
        seedProspectMeeting()
        awaitPresenter { presenter.ui.value.brandPage?.deals?.first { it.dealId == dealA }?.progress?.done?.contains("first_sales_meeting") == true }

        clickScrolled("progress-dismiss")

        awaitPresenter { tagCount("progress-suggestion") == 0 }
        assertEquals(9, api.dismissCalls.last().size)
    }

    @Test
    fun 推進_填了簽約日_建議進入成交_仍要自己按() {
        seedTwoDeals()
        openDealPage(dealA)
        presenter.saveDealTerm(
            "signing_date",
            com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate("2026-12-30").build(),
        )

        awaitPresenter { tagCount("progress-suggestion") == 1 }
        assertTrue(normalizedTexts("progress-suggestion").contains("建議進入：成交"))
        assertEquals("2026-12-30", api.serverProgress[dealA]!!.entriesList.single().value.date)
        assertEquals("階段：潛在", ladder())

        openStageSheet()
        clickTag("stage-choice:WON")
        waitForTag("stage-recorded:signing_date")
        assertTrue(recordedRow("signing_date"), recordedRow("signing_date").contains("12月30日"))
    }

    @Test
    fun 推進_退回前一階_勾過的還在() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        api.changeProgress(dealA, "negotiation_outcome") { it.setDone(true) }
        openDealPage(dealA)
        openStageSheet()
        waitForTag("stage-recorded:negotiation_outcome")
        presenter.dismissDealStage()

        changeStageTo("PROPOSAL")
        awaitPresenter { ladderOrNull() == "階段：提案／報價" }

        openStageSheet()
        clickTag("stage-choice:NEGOTIATION")
        waitForTag("stage-recorded:negotiation_outcome")
        assertTrue(recordedRow("negotiation_outcome"), recordedRow("negotiation_outcome").contains("議價結果"))
    }

    @Test
    fun 推進_未成交_清單看得到_不再建議_填了簽約日除外() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_LOST)
        seedNegotiationDone(dealA)
        openDealPage(dealA)
        waitForTag("stage-ladder")
        assertEquals(0, tagCount("deal-progress"))
        assertEquals(0, tagCount("progress-suggestion"))

        openStageSheet()
        clickTag("stage-choice:NEGOTIATION")
        waitForTag("stage-recorded:negotiation_outcome")
        presenter.dismissDealStage()

        presenter.saveDealTerm(
            "signing_date",
            com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate("2026-12-30").build(),
        )

        awaitPresenter { tagCount("progress-suggestion") == 1 }
    }

    @Test
    fun 推進_另一台先改過_後到的不蓋掉_先顯示最新的() {
        seedTwoDeals()
        openDealPage(dealA)
        waitForTag("stage-ladder")
        api.changeProgress(dealA, "cross_department_briefing") { it.setDone(true).setNote("另一台寫的") }

        presenter.checkDealProgress("cross_department_briefing", true, "")

        awaitPresenter { presenter.ui.value.notice?.message == "剛在別處改過，先顯示最新的" }
        assertEquals("另一台寫的", api.serverProgress[dealA]!!.entriesList.single().note)
        assertEquals(1L, api.serverProgress[dealA]!!.entriesList.single().revision)

        openStageSheet()
        waitForTag("stage-recorded:cross_department_briefing")
        assertTrue(recordedRow("cross_department_briefing"), recordedRow("cross_department_briefing").contains("另一台寫的"))
    }

    @Test
    fun 推進_沒有網路_看得到不能改_什麼都沒送() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        seedNegotiationDone(dealA)
        openDealPage(dealA)
        waitForTag("progress-suggestion")
        network.setOnline(false)
        api.offline = true
        awaitPresenter { !presenter.ui.value.sync.online }

        compose.onNodeWithTag("progress-confirm").assertIsNotEnabled()
        compose.onNodeWithTag("progress-dismiss").assertIsNotEnabled()
        openStageSheet()
        waitForTag("stage-offline")
        waitForTag("stage-recorded:negotiation_outcome")
        compose.onNodeWithTag("stage-submit").assertIsNotEnabled()
        assertEquals(0, api.progressCalls.size)
    }

    @Test
    fun 推進_雲端還沒部署_說這個版本還不能() {
        seedTwoDeals()
        api.progressUnsupported = true
        openDealPage(dealA)
        waitForTag("stage-ladder")

        presenter.checkDealProgress("cross_department_briefing", true, "")

        awaitPresenter { presenter.ui.value.notice?.message == "這個版本的雲端還不能記推進清單" }
        openStageSheet()
        waitForTag("stage-recorded-empty")
    }

    private fun tagCount(tag: String): Int = compose.onAllNodes(tagMatcher(tag)).fetchSemanticsNodes().size

    private fun recordedRow(id: String): String =
        if (tagCount("stage-recorded:$id") == 0) "" else normalizedTexts("stage-recorded:$id")

    private fun expandCloseBasis() {
        if (tagCount("close-basis") == 0) clickScrolled("close-basis-toggle")
        waitForTag("close-basis")
    }

    private fun clickChoice(label: String) {
        waitForText(label)
        compose.onNode(hasExactText(label) and hasClickable()).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun seedStage(dealId: String, stage: DealStage) {
        val deal = api.changedStage(vault.deal(dealId)!!, stage)
        vault.saveDeal(deal)
        api.seedDeal(deal)
    }

    private fun seedNegotiationDone(dealId: String) {
        api.changeProgress(dealId, "negotiation_outcome") { it.setDone(true) }
        listOf("cooperation_and_launch_timeline", "seal_process_timeline").forEach { id ->
            api.changeProgress(dealId, id) { it.setValue(com.toptomcruise.missy.v2.DealTermValue.newBuilder().setText("已談定")) }
        }
        api.changeProgress(dealId, "payment_terms") {
            it.setValue(
                com.toptomcruise.missy.v2.DealTermValue.newBuilder().setPaymentTerms(
                    com.toptomcruise.missy.v2.DealPaymentTerms.newBuilder()
                        .setOption(com.toptomcruise.missy.v2.DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_PREPAID),
                ),
            )
        }
        api.changeProgress(dealId, "payment_method") {
            it.setValue(
                com.toptomcruise.missy.v2.DealTermValue.newBuilder()
                    .setPaymentMethod(com.toptomcruise.missy.v2.DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_CHEQUE),
            )
        }
    }

    /** 票 #450：畫面重算的每一次讀取之後都插一次新會議，完成項目不能只算進一半。 */
    @Test
    fun 推進_算畫面的途中新會議寫進來_完成項目要嘛全算要嘛都不算() {
        seedTwoDeals()
        val deal = api.serverDeals[dealA]!!
        val snapshot = api.snapshot(dealA).toBuilder()
            .setProgress(com.toptomcruise.missy.v2.DealProgress.newBuilder().setRevision(1))
            .build()
        val fromMeeting = setOf("first_sales_meeting", "identify_pain", "metrics", "champion")
        var insertAfter = 0
        while (true) {
            insertAfter++
            var reads = 0
            var armed = false
            var insert: () -> Unit = {}
            val database = testDatabase {
                if (armed && ++reads == insertAfter) {
                    armed = false
                    insert()
                }
            }
            val local = Vault(database, clock, { taipei })
            local.saveDeal(deal)
            local.saveDealSnapshot(snapshot)
            insert = { local.saveDraft(prospectMeeting()) }

            armed = true
            val page = DealProjection.brandPage(local, brandId, clock.nowMs(), taipei)
            armed = false
            // 讀取次數用完了：每一個插入點都試過。
            if (reads < insertAfter) break

            val done = page.deals.single { it.dealId == dealA }.progress!!.done.intersect(fromMeeting)
            assertTrue("第 $insertAfter 次讀取後寫入，只算進 $done", done.isEmpty() || done == fromMeeting)
        }
        assertTrue("要真的有插入點", insertAfter > 1)
    }

    /** 一場歸到五店擴點的會議：痛點、指標、支持者都有原話。 */
    private fun seedProspectMeeting() {
        val draft = prospectMeeting()
        vault.saveDraft(draft)
        api.seedDraft(draft)
    }

    private fun prospectMeeting(): Draft =
        draftLabel("draft_p", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .toBuilder()
            .setOccurredAt(timestampOf("2026-12-10T02:00:00Z"))
            .addAllEvidence(
                listOf("I", "M", "C").map { key ->
                    com.toptomcruise.missy.v2.FacetEvidence.newBuilder()
                        .setEvidenceId("ev_p_$key")
                        .setDraftId("draft_p")
                        .setFacetKey(key)
                        .setPoint("重點 $key")
                        .setRevision(1)
                        .setStatus(com.toptomcruise.missy.v2.FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)
                        .addSourceRefs(com.toptomcruise.missy.v2.LocalSourceRef.newBuilder().setExcerpt("客戶原話 $key"))
                        .build()
                },
            )
            .build()

    // ---------------------------------------------------------------- 旅程駕駛

    private fun buildRepository(
        vault: Vault,
        api: CloudApi,
        deals: DealCoordinator,
        notices: MutableSharedFlow<String>,
        workspaceId: String,
    ): MissyRepository {
        val temp = TestDatabaseDirs.newDir("t15-deal-")
        cleanup += { temp.deleteRecursively() }
        val repoEditor = if (vault === this.vault) editor else DraftEditor(vault, api, clock, schedule = {})
        return MissyRepository(
            vault = vault,
            editor = repoEditor,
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
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
            // 品牌清單要真的向雲端讀，沒有商機的品牌才會出現。
            cloudApi = api,
        )
    }

    // ------------------------------------------------------------ 票 #367 品牌頁新增與改名商機

    @Test
    fun 品牌頁先列商機再列聯絡人_每列名稱加下一步_點了進商機頁() {
        seedTwoDeals()
        seedDeal(dealC, "年度續約")
        openBrandPage()

        // 下一步要等快照回來；在那之前寫的是「正在讀取下一步…」。
        waitForText("下一步：整理 POS 欄位對照表")
        waitForText("還沒有下一步")
        assertTrue(normalizedTexts("deal-card:$dealA").contains("五店擴點"))
        assertTrue(normalizedTexts("deal-card:$dealA").contains("下一步：整理 POS 欄位對照表"))
        assertTrue(normalizedTexts("deal-card:$dealC").contains("還沒有下一步"))
        val dealTop = compose.onNodeWithTag("deal-card:$dealA").fetchSemanticsNode().positionInRoot.y
        val contactsTop = compose.onNodeWithTag("contacts-section").fetchSemanticsNode().positionInRoot.y
        assertTrue("商機要排在聯絡人上面", dealTop < contactsTop)

        clickTag("deal-open-card:$dealB")
        waitForTag("deal-title")
        assertTrue(normalizedTexts("deal-title").contains("品牌官網改版"))
    }

    @Test
    fun 新增商機只填名稱_建好直接進商機頁_返回看得到它() {
        seedTwoDeals()
        openBrandPage()

        createDealNamed("會員系統")

        waitForTag("deal-title")
        assertTrue(normalizedTexts("deal-title").contains("會員系統"))
        val created = api.serverDeals.values.single { it.shortName == "會員系統" }
        assertEquals(brandId, created.brandId)
        assertEquals(1, api.dealCreateCalls.size)
        assertEquals("沒填狀況就不整理", 0, api.fallback.updateCreateCalls.size)

        presenter.goBack()
        waitForTag("deal-card:${created.dealId}")
        assertTrue(normalizedTexts("deal-card:${created.dealId}").contains("還沒有下一步"))
    }

    @Test
    fun 新增商機填了現況_建好直接看到建議_按完成之前不套用() {
        seedTwoDeals()
        openBrandPage()

        createDealNamed("會員系統", "客戶說先暫緩")

        waitForTag("deal-update-card:sugg_1")
        assertEquals("客戶說先暫緩", api.fallback.updateCreateCalls.single().text)
        assertEquals(api.serverDeals.values.single { it.shortName == "會員系統" }.dealId, api.fallback.updateCreateCalls.single().dealId)
        assertEquals("按完成才生效", 0, api.fallback.updateApplyCalls.size)
    }

    @Test
    fun 商機建好但整理狀況失敗_字留在更新狀況可再送_不多建商機() {
        seedTwoDeals()
        openBrandPage()
        api.fallback.updateCreateFailures += com.toptomcruise.missy.v2.data.net.ApiException.network(java.io.IOException("斷了"))

        createDealNamed("會員系統", "客戶說先暫緩")

        waitForTag("status-input")
        awaitPresenter { presenter.ui.value.statusCompose?.text == "客戶說先暫緩" }
        compose.waitForIdle()
        assertEquals("客戶說先暫緩", editableText())
        clickTag("status-submit")
        waitForTag("deal-update-card:sugg_1")
        assertEquals(1, api.dealCreateCalls.size)
        assertEquals(1, api.serverDeals.values.count { it.shortName == "會員系統" })
    }

    @Test
    fun 同一品牌有同名商機_先列出來_仍可建立() {
        seedTwoDeals()
        openBrandPage()

        clickTag("deal-add")
        typeInto("deal-name-input", "五店擴點")

        waitForTag("deal-name-same:$dealA")
        assertTrue(normalizedTexts("deal-name-submit").contains("還是建立"))
        assertEquals(0, api.dealCreateCalls.size)
        clickTag("deal-name-submit")
        waitForTag("deal-title")
        assertEquals(2, api.serverDeals.values.count { it.shortName == "五店擴點" })
    }

    @Test
    fun 沒有網路_看得到離線提示不能送_字還在() {
        seedTwoDeals()
        openBrandPage()
        clickTag("deal-add")
        typeInto("deal-name-input", "會員系統")
        network.setOnline(false)
        api.offline = true

        waitForTag("deal-name-offline")
        compose.onNodeWithTag("deal-name-submit").assertIsNotEnabled()
        assertEquals(0, api.dealCreateCalls.size)
        assertEquals("會員系統", textOf("deal-name-input"))

        network.setOnline(true)
        api.offline = false
        awaitPresenter { presenter.ui.value.sync.online }
        clickTag("deal-name-submit")
        waitForTag("deal-title")
        assertEquals(1, api.dealCreateCalls.size)
    }

    @Test
    fun 建立回應遺失_字還在_再按沿用同一個編號_只有一個商機() {
        seedTwoDeals()
        openBrandPage()
        api.dropNextDealResponse = true

        createDealNamed("會員系統", "客戶說先暫緩")

        waitForTag("deal-name-error")
        assertEquals("會員系統", textOf("deal-name-input"))
        assertEquals("客戶說先暫緩", textOf("deal-status-input"))
        assertEquals("沒建成就不整理狀況", 0, api.fallback.updateCreateCalls.size)
        clickTag("deal-name-submit")
        waitForTag("deal-update-card:sugg_1")
        assertEquals(1, api.dealCreateCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(1, api.serverDeals.values.count { it.shortName == "會員系統" })
    }

    @Test
    fun 建立途中關掉面板_晚到的結果不換頁_打的狀況留在那個商機() {
        seedTwoDeals()
        openBrandPage()
        val gate = CompletableDeferred<Unit>()
        api.dealCreateGate = gate
        createDealNamed("會員系統", "客戶說先暫緩")
        awaitPresenter { api.dealCreateCalls.size == 1 }

        presenter.dismissDealName()
        compose.waitForIdle()
        gate.complete(Unit)

        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.shortName == "會員系統" } == true }
        assertEquals(T1Screen.Brand, presenter.ui.value.screen)
        assertEquals(0, api.fallback.updateCreateCalls.size)
        val dealId = api.serverDeals.values.single { it.shortName == "會員系統" }.dealId
        clickTag("deal-open-card:$dealId")
        clickTag("status-update-open")
        waitForTag("status-input")
        assertEquals("客戶說先暫緩", editableText())
    }

    @Test
    fun 商機頁點名稱改名_商機頁與品牌頁都是新名字() {
        seedTwoDeals()
        openBrandPage()
        clickTag("deal-open-card:$dealA")

        clickTag("deal-title")
        assertEquals("五店擴點", textOf("deal-name-input"))
        typeInto("deal-name-input", "五店擴點二期")
        clickTag("deal-name-submit")

        awaitPresenter { presenter.ui.value.dealPage?.shortName == "五店擴點二期" && presenter.ui.value.dealNamePanel == null }
        compose.waitForIdle()
        assertTrue(normalizedTexts("deal-title").contains("五店擴點二期"))
        assertEquals("五店擴點二期", api.serverDeals[dealA]!!.shortName)
        presenter.goBack()
        waitForTag("deal-card:$dealA")
        assertTrue(normalizedTexts("deal-card:$dealA").contains("五店擴點二期"))
    }

    @Test
    fun 改商機名稱時別處已改過_顯示最新名稱_再按一次才改() {
        seedTwoDeals()
        openBrandPage()
        clickTag("deal-open-card:$dealA")
        clickTag("deal-title")
        api.serverDeals[dealA] = api.serverDeals[dealA]!!.toBuilder().setShortName("雲端新名").setRevision(2).build()

        typeInto("deal-name-input", "我取的名字")
        clickTag("deal-name-submit")

        waitForTag("deal-name-conflict")
        assertTrue(normalizedTexts("deal-name-conflict").contains("雲端新名"))
        assertEquals("我取的名字", textOf("deal-name-input"))
        assertEquals("雲端新名", api.serverDeals[dealA]!!.shortName)
        clickTag("deal-name-submit")
        awaitPresenter { presenter.ui.value.dealNamePanel == null }
        assertEquals("我取的名字", api.serverDeals[dealA]!!.shortName)
    }

    @Test
    fun 雲端把代碼名稱換成未命名商機後_品牌頁與舊草稿都跟著換() {
        seedDeal(dealA, "brand_qinghe")
        seedDraft(draftLabel("draft_old", dealA, "brand_qinghe", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED))
        api.serverDeals[dealA] = api.serverDeals[dealA]!!.toBuilder().setShortName("未命名商機").setRevision(2).build()

        runBlocking { deals.refreshAllDeals() }
        openBrandPage()

        awaitPresenter { presenter.ui.value.brandPage?.deals?.singleOrNull()?.shortName == "未命名商機" }
        compose.waitForIdle()
        assertTrue(normalizedTexts("deal-card:$dealA").contains("未命名商機"))
        openDraft("draft_old")
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == "未命名商機" }
        assertFalse(presenter.ui.value.draft!!.deal!!.fullLabel.contains("brand_qinghe"))
    }

    // ------------------------------------------------------------ 票 #412 預期成交日

    @Test
    fun 預期成交日_沒填寫未填_選日期儲存_4秒內可以復原() {
        seedTwoDeals()
        openDealPage(dealA)
        assertTrue(closeRow(), closeRow().contains("未填"))
        assertTrue("預期成交日要在階段進度條下面", top("stage-ladder") < top("expected-close"))

        openCloseSheet()
        compose.onNodeWithTag("close-save").assertIsNotEnabled()
        pickCloseDay("December 30")
        clickTag("close-save")

        awaitPresenter { presenter.ui.value.expectedClosePanel == null && closeRow().contains("12月30日") }
        assertEquals("2026-12-30", api.serverCloses[dealA]!!.date)
        assertEquals(listOf(0L), api.expectedCloseCalls.map { it.baseRevision })
        assertEquals("改成 12月30日（三）了", presenter.ui.value.notice?.message?.let(::normalize))

        compose.onNode(hasExactText("復原") and hasClickable()).performClick()

        awaitPresenter { closeRow().contains("未填") }
        assertEquals("", api.serverCloses[dealA]!!.date)
    }

    @Test
    fun 預期成交日_清除寫未填_依據那句話看得到_復原回來() {
        seedTwoDeals()
        seedClose(dealA, "2027-01-30", quote = "預計 1 月 30 日簽約")
        openDealPage(dealA)
        awaitPresenter { closeRow().contains("1月30日") }
        assertEquals("原話預設收起", 0, tagCount("close-basis"))
        expandCloseBasis()
        assertTrue(normalizedTexts("close-basis"), normalizedTexts("close-basis").contains("預計 1 月 30 日簽約"))
        assertTrue(normalizedTexts("close-basis").contains("更新狀況"))

        openCloseSheet()
        clickTag("close-clear")

        awaitPresenter { closeRow().contains("未填") }
        assertEquals("清掉了", presenter.ui.value.notice?.message)
        compose.onNode(hasExactText("復原") and hasClickable()).performClick()
        awaitPresenter { closeRow().contains("1月30日") }
    }

    @Test
    fun 預期成交日_沒有網路看得到不能改_什麼都沒送() {
        seedTwoDeals()
        seedClose(dealA, "2027-01-30")
        openDealPage(dealA)
        awaitPresenter { closeRow().contains("1月30日") }
        network.setOnline(false)
        api.offline = true
        awaitPresenter { !presenter.ui.value.sync.online }

        openCloseSheet()

        waitForTag("close-offline")
        compose.onNodeWithTag("close-save").assertIsNotEnabled()
        compose.onNodeWithTag("close-clear").assertIsNotEnabled()
        assertEquals(0, api.expectedCloseCalls.size)
    }

    @Test
    fun 預期成交日_雲端還沒部署_說這個版本還不能() {
        seedTwoDeals()
        api.expectedCloseUnsupported = true
        openDealPage(dealA)
        openCloseSheet()
        pickCloseDay("December 30")

        clickTag("close-save")

        waitForTag("close-error")
        assertTrue(normalizedTexts("close-error").contains("這個版本的雲端還不能改預期成交日"))
        assertTrue(closeRow().contains("未填"))
    }

    @Test
    fun 預期成交日_兩台同時改_後到的不蓋掉_先顯示最新() {
        seedTwoDeals()
        openDealPage(dealA)
        openCloseSheet()
        pickCloseDay("December 30")
        seedClose(dealA, "2027-02-15")

        clickTag("close-save")

        waitForTag("close-conflict")
        assertTrue(normalizedTexts("close-conflict"), normalizedTexts("close-conflict").contains("2月15日"))
        assertEquals("2027-02-15", api.serverCloses[dealA]!!.date)
        awaitPresenter { closeRow().contains("2月15日") }
    }

    @Test
    fun 預期成交日_成交後沒填不出現_填過的日期留著() {
        seedTwoDeals()
        api.serverDeals[dealA] = api.changedStage(api.serverDeals[dealA]!!, DealStage.DEAL_STAGE_WON)
        api.serverDeals[dealB] = api.changedStage(api.serverDeals[dealB]!!, DealStage.DEAL_STAGE_LOST)
        seedClose(dealB, "2026-12-01")
        openDealPage(dealA)
        awaitPresenter { ladderOrNull() == "階段：成交" }
        compose.onAllNodes(tagMatcher("expected-close")).assertCountEquals(0)

        presenter.openBrand(brandId)
        compose.waitForIdle()
        clickTag("deal-open-card:$dealB")

        awaitPresenter { closeRowOrNull()?.contains("12月1日") == true }
    }

    @Test
    fun 預期成交日_Missy估的標Missy估_就用這天之後灰標收掉_依據留著_可以復原() {
        seedTwoDeals()
        seedEstimate(dealA, "2027-01-15", "下個月中可以簽約")
        openDealPage(dealA)
        awaitPresenter { closeRow().contains("1月15日") }
        assertTrue(closeRow(), closeRow().contains("Missy 估"))
        assertEquals("原話預設收起", 0, tagCount("close-basis"))
        expandCloseBasis()
        assertTrue(normalizedTexts("close-basis"), normalizedTexts("close-basis").contains("下個月中可以簽約"))
        assertTrue(normalizedTexts("close-basis").contains("會後草稿"))

        openCloseSheet("close-adopt")
        clickTag("close-adopt")

        awaitPresenter { presenter.ui.value.expectedClosePanel == null && !closeRow().contains("Missy 估") }
        assertEquals("1月15日，算你定的", presenter.ui.value.notice?.message?.let(::normalize))
        expandCloseBasis()
        assertTrue(normalizedTexts("close-basis"), normalizedTexts("close-basis").contains("下個月中可以簽約"))
        assertEquals(listOf<String?>("2027-01-15"), api.expectedCloseCalls.map { it.date })

        compose.onNode(hasExactText("復原") and hasClickable()).performClick()
        awaitPresenter { closeRow().contains("Missy 估") }
    }

    @Test
    fun 預期成交日_你定過日期又估另一天_建議放下面_改用之後換日期_可以復原() {
        seedTwoDeals()
        seedSuggestion(dealA, current = "2027-01-15", suggested = "2027-01-31", quote = "一月底前把合約簽掉")
        openDealPage(dealA)
        waitForTag("close-suggestion")
        val block = normalizedTexts("close-suggestion")
        assertTrue(block, block.contains("1月31日"))
        assertTrue(block, block.contains("Missy 建議"))
        assertTrue(block, block.contains("晚 16 天"))
        assertTrue(block, block.contains("一月底前把合約簽掉"))
        assertTrue("原來的日期留在原位", closeRow().contains("1月15日"))

        clickScrolled("close-suggestion-adopt")

        awaitPresenter { closeRow().contains("1月31日") }
        awaitPresenter { compose.onAllNodes(tagMatcher("close-suggestion")).fetchSemanticsNodes().isEmpty() }
        assertEquals("改成 1月31日（日）了", presenter.ui.value.notice?.message?.let(::normalize))
        assertEquals(listOf(true), api.closeDecisions.map { it.adopt })

        compose.onNode(hasExactText("復原") and hasClickable()).performClick()
        waitForTag("close-suggestion")
        awaitPresenter { closeRow().contains("1月15日") }
    }

    @Test
    fun 預期成交日_建議按略過_日期不動_建議收掉() {
        seedTwoDeals()
        seedSuggestion(dealA, current = "2027-01-15", suggested = "2027-01-05", quote = "五號就能下單")
        openDealPage(dealA)
        waitForTag("close-suggestion")
        assertTrue(normalizedTexts("close-suggestion"), normalizedTexts("close-suggestion").contains("早 10 天"))

        clickScrolled("close-suggestion-dismiss")

        awaitPresenter { presenter.ui.value.notice?.message?.let(::normalize) == "先不改，仍是 1月15日（五）" }
        awaitPresenter { compose.onAllNodes(tagMatcher("close-suggestion")).fetchSemanticsNodes().isEmpty() }
        assertTrue(closeRow(), closeRow().contains("1月15日"))
        assertEquals("2027-01-15", api.serverCloses[dealA]!!.date)
        assertEquals(listOf(false), api.closeDecisions.map { it.adopt })
    }

    @Test
    fun 預期成交日_建議被別台先改掉_不蓋掉_顯示最新() {
        seedTwoDeals()
        seedSuggestion(dealA, current = "2027-01-15", suggested = "2027-01-31", quote = "一月底前把合約簽掉")
        openDealPage(dealA)
        waitForTag("close-suggestion")
        seedClose(dealA, "2027-02-15")

        clickScrolled("close-suggestion-adopt")

        awaitPresenter { closeRow().contains("2月15日") }
        assertEquals("日期已更新，剛才的更改沒有套用", presenter.ui.value.notice?.message)
        assertEquals("2027-02-15", api.serverCloses[dealA]!!.date)
    }

    @Test
    fun 預期成交日_沒有網路建議看得到不能按() {
        seedTwoDeals()
        seedSuggestion(dealA, current = "2027-01-15", suggested = "2027-01-31", quote = "一月底前把合約簽掉")
        openDealPage(dealA)
        waitForTag("close-suggestion")
        network.setOnline(false)
        api.offline = true
        awaitPresenter { !presenter.ui.value.sync.online }

        compose.onNodeWithTag("close-suggestion-adopt").assertIsNotEnabled()
        compose.onNodeWithTag("close-suggestion-dismiss").assertIsNotEnabled()
        assertTrue(normalizedTexts("close-suggestion"), normalizedTexts("close-suggestion").contains("沒有網路"))
        assertEquals(0, api.closeDecisions.size)
    }

    @Test
    fun 預期成交日_原文已刪_日期留著寫原文已刪() {
        seedTwoDeals()
        seedEstimate(dealA, "2027-01-15", "")
        openDealPage(dealA)
        awaitPresenter { closeRow().contains("1月15日") }

        assertTrue(closeRow(), closeRow().contains("Missy 估"))
        expandCloseBasis()
        val basis = normalizedTexts("close-basis")
        assertTrue(basis, basis.contains("原文已刪"))
        assertTrue(basis, basis.contains("逐字稿 · 12月24日"))
    }

    @Test
    fun 預期成交日_點依據那句話_打開那一場的草稿() {
        seedTwoDeals()
        seedMeddicDraft()
        seedEstimate(dealA, "2027-01-15", "下個月中可以簽約", draftId = meddicDraft().draftId)
        openDealPage(dealA)
        awaitPresenter { closeRow().contains("1月15日") }

        expandCloseBasis()
        clickScrolled("close-basis")

        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft }
        assertEquals(meddicDraft().draftId, presenter.ui.value.draft?.draftId)
    }

    private fun closeBasisOf(draftId: String, quote: String) = com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder()
        .setDraftId(draftId)
        .setQuote(quote)
        .setOccurredAt(timestampOf("2026-12-24T02:00:00Z"))

    private fun seedEstimate(dealId: String, date: String, quote: String, draftId: String = "draft_estimate") {
        api.changedClose(
            dealId,
            com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
                .setDate(date)
                .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY)
                .setBasis(closeBasisOf(draftId, quote))
                .build(),
        )
    }

    private fun seedSuggestion(dealId: String, current: String, suggested: String, quote: String) {
        api.changedClose(
            dealId,
            com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
                .setDate(current)
                .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN)
                .setSuggestion(
                    com.toptomcruise.missy.v2.ExpectedCloseSuggestion.newBuilder()
                        .setDate(suggested)
                        .setBasis(closeBasisOf("draft_suggestion", quote)),
                )
                .build(),
        )
    }

    private fun seedClose(dealId: String, date: String, quote: String? = null) {
        val close = com.toptomcruise.missy.v2.ExpectedClose.newBuilder()
            .setDate(date)
            .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN)
        if (quote != null) {
            close.setBasis(com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder().setSuggestionId("sugg_seed").setQuote(quote))
        }
        api.changedClose(dealId, close.build())
    }

    private fun closeRowOrNull(): String? = compose.onAllNodes(tagMatcher("expected-close"))
        .fetchSemanticsNodes().takeIf { it.isNotEmpty() }?.let { normalizedTexts("expected-close") }

    private fun closeRow(): String = closeRowOrNull().orEmpty()

    private fun openCloseSheet(button: String = "close-save") {
        clickScrolled("expected-close")
        waitForTag(button)
    }

    private fun pickCloseDay(day: String) {
        clickTag("close-date")
        waitForText("確定")
        compose.onNode(androidx.compose.ui.test.hasText(day, substring = true) and hasClickable()).performClick()
        compose.onNode(hasExactText("確定") and hasClickable()).performClick()
        compose.waitForIdle()
    }

    // ------------------------------------------------------------ 票 #395 商機階段

    @Test
    fun 商機頁進度條點開階段紀錄_改成提案報價_下方看得到何時從哪一階改到哪一階() {
        seedTwoDeals()
        openDealPage(dealA)
        assertEquals("階段：潛在", ladder())

        openStageSheet()
        compose.onNodeWithTag("stage-submit").assertIsNotEnabled()
        clickTag("stage-choice:PROPOSAL")
        clickTag("stage-submit")

        awaitPresenter { presenter.ui.value.dealStagePanel == null }
        awaitPresenter { ladderOrNull() == "階段：提案／報價" }
        assertEquals(DealStage.DEAL_STAGE_PROPOSAL, api.serverDeals[dealA]!!.stage)
        assertEquals(listOf(1L), api.dealStageCalls.map { it.baseRevision })
        openStageSheet()
        waitForTag("stage-history")
        assertTrue(normalizedTexts("stage-history").contains("潛在 → 提案／報價"))
        assertTrue(normalizedTexts("stage-history").contains("從潛在改為提案／報價"))
    }

    @Test
    fun 從成交改回前面可以_紀錄留著_新的在上面() {
        seedTwoDeals()
        api.serverDeals[dealA] = api.changedStage(api.serverDeals[dealA]!!, DealStage.DEAL_STAGE_WON)
        openDealPage(dealA)
        awaitPresenter { ladderOrNull() == "階段：成交" }

        changeStageTo("NEGOTIATION")

        awaitPresenter { presenter.ui.value.dealStagePanel == null && ladderOrNull() == "階段：議價" }
        openStageSheet()
        waitForTag("stage-history")
        val texts = normalizedTexts("stage-history")
        assertTrue(texts, texts.indexOf("成交 → 議價") >= 0 && texts.indexOf("成交 → 議價") < texts.indexOf("潛在 → 成交"))
    }

    @Test
    fun 未成交在進度條下面寫未成交() {
        seedTwoDeals()
        openDealPage(dealA)

        changeStageTo("LOST")

        awaitPresenter { ladderOrNull() == "階段：未成交" }
    }

    @Test
    fun 沒有網路_階段不能改_看得到離線提示_什麼都沒送() {
        seedTwoDeals()
        openDealPage(dealA)
        network.setOnline(false)
        api.offline = true
        awaitPresenter { !presenter.ui.value.sync.online }
        openStageSheet()

        clickTag("stage-choice:PROPOSAL")

        waitForTag("stage-offline")
        compose.onNodeWithTag("stage-submit").assertIsNotEnabled()
        assertEquals(0, api.dealStageCalls.size)
    }

    @Test
    fun 手機更新了但雲端還沒部署_看得到潛在_改階段說這個版本還不能() {
        seedTwoDeals()
        api.dealStageUnsupported = true
        openDealPage(dealA)
        assertEquals("階段：潛在", ladder())

        changeStageTo("PROPOSAL")

        waitForTag("stage-error")
        assertTrue(normalizedTexts("stage-error").contains("這個版本的雲端還不能改階段"))
        assertEquals("階段：潛在", ladder())
    }

    @Test
    fun 兩台同時改_後到的不蓋掉_先顯示最新的_再按一次才改() {
        seedTwoDeals()
        openDealPage(dealA)
        openStageSheet()
        api.serverDeals[dealA] = api.changedStage(api.serverDeals[dealA]!!, DealStage.DEAL_STAGE_WON)

        clickTag("stage-choice:LOST")
        clickTag("stage-submit")

        waitForTag("stage-conflict")
        assertTrue(normalizedTexts("stage-conflict").contains("成交"))
        assertEquals(DealStage.DEAL_STAGE_WON, api.serverDeals[dealA]!!.stage)
        awaitPresenter { ladderOrNull() == "階段：成交" }
        // 看過最新的之後，使用者自己決定要不要再改。
        compose.onNodeWithTag("stage-submit").assertIsEnabled()
        clickTag("stage-submit")
        awaitPresenter { presenter.ui.value.dealStagePanel == null && ladderOrNull() == "階段：未成交" }
        assertEquals(DealStage.DEAL_STAGE_LOST, api.serverDeals[dealA]!!.stage)
    }

    @Test
    fun 面板開著時背景刷新到別台改的階段_送出不蓋掉() {
        seedTwoDeals()
        openDealPage(dealA)
        openStageSheet()
        val other = api.changedStage(api.serverDeals[dealA]!!, DealStage.DEAL_STAGE_WON)
        api.serverDeals[dealA] = other
        vault.saveDeal(other)
        awaitPresenter { ladderOrNull() == "階段：成交" }

        clickTag("stage-choice:LOST")
        clickTag("stage-submit")

        waitForTag("stage-conflict")
        assertEquals(DealStage.DEAL_STAGE_WON, api.serverDeals[dealA]!!.stage)
    }

    @Test
    fun 送出中關掉面板換到別的商機_晚到的結果只寫回原本那個() {
        seedTwoDeals()
        openDealPage(dealA)
        val gate = CompletableDeferred<Unit>()
        api.dealStageGate = gate
        changeStageTo("NEGOTIATION")
        awaitPresenter { api.dealStageCalls.size == 1 }

        presenter.dismissDealStage()
        presenter.backToBrand()
        clickTag("deal-open-card:$dealB")
        waitForTag("stage-ladder")
        gate.complete(Unit)

        awaitPresenter { vault.deal(dealA)?.stage == DealStage.DEAL_STAGE_NEGOTIATION }
        compose.waitForIdle()
        assertEquals("階段：潛在", ladder())
        assertNull(presenter.ui.value.dealStagePanel)
        assertNull("成功了不用打擾", presenter.ui.value.notice)
    }

    @Test
    fun 送出中關掉面板_結果沒改成要講一聲() {
        seedTwoDeals()
        openDealPage(dealA)
        val gate = CompletableDeferred<Unit>()
        api.dealStageGate = gate
        api.dropNextDealStageResponse = true
        changeStageTo("NEGOTIATION")
        awaitPresenter { api.dealStageCalls.size == 1 }

        presenter.dismissDealStage()
        gate.complete(Unit)

        awaitPresenter { presenter.ui.value.notice?.message == "階段沒有改成" }
    }

    @Test
    fun 改階段回應遺失_再按沿用同一個編號_只記一筆() {
        seedTwoDeals()
        openDealPage(dealA)
        api.dropNextDealStageResponse = true

        changeStageTo("PROPOSAL")
        waitForTag("stage-error")
        clickTag("stage-submit")

        awaitPresenter { presenter.ui.value.dealStagePanel == null && ladderOrNull() == "階段：提案／報價" }
        assertEquals(1, api.dealStageCalls.map { it.clientMutationId }.distinct().size)
        assertEquals(1, api.serverDeals[dealA]!!.stageHistoryCount)
    }

    @Test
    fun 品牌清單分進行中與潛在_已結束收合_長條與列尾照走得最前面的商機() {
        seedStageBrands()
        openBrandList()

        assertEquals("潛在 2 家", bar("PROSPECT"))
        assertEquals("提案／報價 1 家", bar("PROPOSAL"))
        assertEquals("議價 0 家", bar("NEGOTIATION"))
        assertEquals("成交 1 家", bar("WON"))
        assertEquals("未成交 0 家", bar("LOST"))
        assertTrue(top("brand-section:ACTIVE") < top("brand-row:$brandId"))
        assertTrue(top("brand-row:$brandId") < top("brand-section:PROSPECT"))
        assertTrue(top("brand-section:PROSPECT") < top("brand-row:brand_shanlan"))
        assertTrue(normalizedTexts("brand-row:$brandId").contains("提案／報價"))
        assertTrue(normalizedTexts("brand-row:brand_shanlan").contains("潛在"))
        // 還沒有商機：算潛在，但不畫進度點也不寫階段名。
        compose.onNodeWithTag("brand-stage-dots:brand_empty", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("brand-stage-dots:brand_shanlan", useUnmergedTree = true).assertExists()

        compose.onNodeWithTag("brand-row:brand_xingsen").assertDoesNotExist()
        assertTrue(normalizedTexts("brand-section:ENDED").contains("已結束 · 1 家"))
        clickScrolled("brand-section:ENDED")
        waitForTag("brand-row:brand_xingsen")
        assertTrue(normalizedTexts("brand-row:brand_xingsen").contains("成交"))
    }

    @Test
    fun 點一條只看那個階段_再點一次看全部_晶片也能清掉() {
        seedStageBrands()
        openBrandList()

        clickTag("stage-bar:WON")
        waitForTag("brand-row:brand_xingsen")
        compose.onNodeWithTag("brand-row:$brandId").assertDoesNotExist()
        assertTrue(normalizedTexts("stage-filter-chip").contains("成交 · 1 家"))
        clickTag("stage-bar:WON")
        waitForTag("brand-row:$brandId")
        compose.onNodeWithTag("stage-filter-chip").assertDoesNotExist()

        clickTag("stage-bar:LOST")
        waitForText("這個階段沒有品牌")
        clickTag("stage-filter-chip")
        waitForTag("brand-row:$brandId")
    }

    @Test
    fun 搜尋與長條同時用_兩個條件都要符合() {
        seedStageBrands()
        openBrandList()

        clickTag("stage-bar:PROSPECT")
        typeInto("brand-search", "山嵐")

        waitForTag("brand-row:brand_shanlan")
        compose.onNodeWithTag("brand-row:brand_empty").assertDoesNotExist()
        compose.onNodeWithTag("brand-row:$brandId").assertDoesNotExist()
        typeInto("brand-search", "晴禾")
        // 晴禾在提案、不在潛在：照 V0，篩選中寫這個階段沒有。
        waitForText("這個階段沒有品牌")
        compose.onNodeWithTag("brand-row:$brandId").assertDoesNotExist()
    }

    @Test
    fun 搜尋到已結束的品牌直接看得到() {
        seedStageBrands()
        openBrandList()

        typeInto("brand-search", "星森")

        waitForTag("brand-row:brand_xingsen")
    }

    @Test
    fun 改了商機階段_回清單長條與分區跟著變() {
        seedStageBrands()
        openBrandList()
        clickScrolled("brand-row:brand_shanlan")
        clickTag("deal-open-card:deal_shanlan")
        waitForTag("stage-ladder")

        changeStageTo("NEGOTIATION")
        awaitPresenter { presenter.ui.value.dealStagePanel == null }
        presenter.openBrands()

        waitForTag("stage-bar:NEGOTIATION")
        awaitPresenter { presenter.ui.value.brandList?.rows?.any { it.stage == DealPhase.NEGOTIATION } == true }
        compose.waitForIdle()
        assertEquals("議價 1 家", bar("NEGOTIATION"))
        assertEquals("潛在 1 家", bar("PROSPECT"))
        assertTrue(top("brand-row:brand_shanlan") < top("brand-section:PROSPECT"))
    }

    // ------------------------------------------------------------ 票 #396 往來與品牌備註

    @Test
    fun 按新增紀錄補一筆_日期預設今天_出現在往來_品牌清單寫上次聯絡() {
        seedTwoDeals()
        openDealPage(dealA)
        waitForText("還沒有往來紀錄")

        openNewNote()
        assertTrue(normalizedTexts("note-date"), normalizedTexts("note-date").contains("12月14日"))
        compose.onNodeWithTag("note-save").assertIsNotEnabled()
        typeInto("note-input", "寄了樣品給王經理")
        clickScrolled("note-save")

        awaitPresenter { presenter.ui.value.noteEditor == null }
        waitForTag("timeline:note_new_1")
        val texts = normalizedTexts("deal-timeline")
        assertTrue(texts, texts.contains("寄了樣品給王經理"))
        assertTrue(texts, texts.contains("人工紀錄"))
        assertTrue(texts, texts.contains("今天"))
        presenter.openBrands()
        waitForTag("brand-row:$brandId")
        awaitPresenter { presenter.ui.value.brandList?.rows?.singleOrNull()?.lastContact != null }
        compose.waitForIdle()
        assertTrue(normalizedTexts("brand-row:$brandId").contains("上次聯絡 12/14"))
    }

    @Test
    fun 讀信記下的來信出現在往來_寫寄件人日期和客戶那一句_只能看() {
        seedTwoDeals()
        api.serverMails[dealA] = listOf(
            com.toptomcruise.missy.v2.MailRecord.newBuilder()
                .setMailId("mail_1")
                .setSenderName("王經理")
                .setSenderEmail("wang@qinghe.example")
                .setReceivedOn("2026-12-12")
                .setExcerpt("報價可以分兩期付嗎？")
                .build(),
        )

        openDealPage(dealA)
        waitForTag("timeline:mail_1")

        val texts = normalizedTexts("timeline:mail_1")
        listOf("12/12", "來信", "王經理", "「報價可以分兩期付嗎？」").forEach { assertTrue(texts, texts.contains(it)) }
        compose.onNodeWithTag("timeline:mail_1").assert(androidx.compose.ui.test.hasClickAction().not())
    }

    @Test
    fun 沒有任何往來的品牌寫還沒聯絡過() {
        seedTwoDeals()
        show()
        presenter.openBrands()
        waitForTag("brand-row:$brandId")
        awaitPresenter { presenter.ui.value.brandList?.rows?.singleOrNull()?.dealCount == 2 }
        compose.waitForIdle()

        assertTrue(normalizedTexts("brand-row:$brandId").contains("還沒聯絡過"))
    }

    @Test
    fun 點既有的紀錄可以改_也可以刪_刪除先確認() {
        seedTwoDeals()
        api.putNote(api.note("note_1", dealA, "寄了樣品", "2026-12-10"))
        openDealPage(dealA)
        clickScrolled("timeline:note_1")
        waitForTag("note-save")
        assertEquals("寄了樣品", textOf("note-input"))

        typeInto("note-input", "寄了樣品和報價")
        clickScrolled("note-save")
        awaitPresenter { presenter.ui.value.noteEditor == null }
        waitForText("寄了樣品和報價")

        clickScrolled("timeline:note_1")
        clickScrolled("note-delete")
        waitForText("刪除這筆紀錄？")
        assertEquals(1, api.serverNotes.getValue(dealA).size)
        compose.onNode(hasExactText("刪除") and hasClickable()).performClick()

        awaitPresenter { presenter.ui.value.noteEditor == null }
        waitForText("還沒有往來紀錄")
        assertEquals(0, api.serverNotes.getValue(dealA).size)
    }

    @Test
    fun 改到一半按返回_先問要不要放棄() {
        seedTwoDeals()
        openDealPage(dealA)
        openNewNote()
        typeInto("note-input", "打到一半")

        clickScrolled("note-cancel")
        waitForText("要放棄變更嗎？")
        compose.onNode(hasExactText("繼續編輯") and hasClickable()).performClick()
        assertEquals("打到一半", textOf("note-input"))

        clickScrolled("note-cancel")
        compose.onNode(hasExactText("放棄變更") and hasClickable()).performClick()
        awaitPresenter { presenter.ui.value.noteEditor == null }
        assertEquals(0, api.noteWrites.size)
    }

    @Test
    fun 沒有網路_紀錄存不了_字還在() {
        seedTwoDeals()
        openDealPage(dealA)
        openNewNote()
        typeInto("note-input", "打到一半")
        network.setOnline(false)
        api.offline = true
        awaitPresenter { !presenter.ui.value.sync.online }

        waitForTag("note-offline")
        compose.onNodeWithTag("note-save").assertIsNotEnabled()
        assertEquals("打到一半", textOf("note-input"))
        assertEquals(0, api.noteWrites.size)
    }

    @Test
    fun 手機更新了但雲端還沒部署_存紀錄說這個版本還不能_字還在() {
        seedTwoDeals()
        api.notesUnsupported = true
        openDealPage(dealA)
        openNewNote()
        typeInto("note-input", "寄了樣品")
        clickScrolled("note-save")

        waitForTag("note-error")
        assertTrue(normalizedTexts("note-error").contains("這個版本的雲端還不能記往來"))
        assertEquals("寄了樣品", textOf("note-input"))
    }

    @Test
    fun 存紀錄的回應遺失_再按沿用同一個編號_只有一筆() {
        seedTwoDeals()
        openDealPage(dealA)
        openNewNote()
        typeInto("note-input", "寄了樣品")
        api.dropNextNoteResponse = true

        clickScrolled("note-save")
        waitForTag("note-error")
        clickScrolled("note-save")

        awaitPresenter { presenter.ui.value.noteEditor == null }
        assertEquals(2, api.noteWrites.size)
        assertEquals(1, api.noteWrites.distinct().size)
        assertEquals(1, api.serverNotes.getValue(dealA).size)
    }

    @Test
    fun 送出中離開紀錄頁換到別的商機_晚到的結果只寫回原本那個_沒存成要講一聲() {
        seedTwoDeals()
        openDealPage(dealA)
        val gate = CompletableDeferred<Unit>()
        api.noteGate = gate
        api.dropNextNoteResponse = true
        openNewNote()
        typeInto("note-input", "寄了樣品")
        clickScrolled("note-save")
        awaitPresenter { presenter.ui.value.noteEditor?.busy == true }

        presenter.closeNote()
        presenter.backToBrand()
        clickTag("deal-open-card:$dealB")
        waitForTag("stage-ladder")
        gate.complete(Unit)

        awaitPresenter { presenter.ui.value.notice?.message == "紀錄沒有存成" }
        assertNull(presenter.ui.value.noteEditor)
        assertEquals(listOf(dealA), api.serverNotes.keys.toList())
    }

    @Test
    fun 別台改過同一筆_不蓋掉_先顯示最新的_打的字還在_再按一次才改() {
        seedTwoDeals()
        api.putNote(api.note("note_1", dealA, "寄了樣品", "2026-12-10"))
        openDealPage(dealA)
        clickScrolled("timeline:note_1")
        typeInto("note-input", "我改的內容")
        api.putNote(api.note("note_1", dealA, "別台改的內容", "2026-12-10", revision = 2))

        clickScrolled("note-save")

        waitForTag("note-conflict")
        assertTrue(normalizedTexts("note-conflict").contains("別台改的內容"))
        assertEquals("我改的內容", textOf("note-input"))
        assertEquals("別台改的內容", api.serverNotes.getValue(dealA).single().text)
        clickScrolled("note-save")
        awaitPresenter { presenter.ui.value.noteEditor == null }
        assertEquals("我改的內容", api.serverNotes.getValue(dealA).single().text)
    }

    @Test
    fun 往來上有逐字稿的會議是一個節點_寫相隔幾天_點了開那一場() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A.toBuilder().setOccurredAt(timestampOf("2026-12-11T02:00:00Z")).build())
        openDealPage(dealA)

        waitForTag("timeline:draft_a")
        assertTrue(normalizedTexts("timeline:draft_a").contains("12/11"))
        assertTrue(normalizedTexts("timeline-today").contains("3 天"))
        clickScrolled("timeline:draft_a")

        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_a" }
        waitForTag("missy-screen:Draft")
    }

    @Test
    fun 商機內容還在讀時_會被推走的區塊先不出現_讀到後點得到() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A.toBuilder().setOccurredAt(timestampOf("2026-12-11T02:00:00Z")).build())
        val snapshots = CompletableDeferred<Unit>()
        api.snapshotGate = snapshots
        openBrandPage()
        clickTag("deal-open-card:$dealA")

        // 事實和待辦一回來就長在這些上面：先出現的話，手指按下去時它已經被推走了。
        waitForTag("deal-data-loading")
        listOf("timeline:draft_a", "status-update-open", "note-add", "progress-all").forEach { assertEquals(it, 0, tagCount(it)) }

        snapshots.complete(Unit)
        clickScrolled("timeline:draft_a")

        awaitPresenter { presenter.ui.value.draft?.draftId == "draft_a" }
    }

    @Test
    fun 系統猜的歸屬改到別的商機_往來節點跟著移走() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        openDealPage(dealA)
        waitForTag("timeline:draft_a")

        openDraft("draft_a")
        clickTag("deal-change")
        clickTag("deal-action:PICK:$dealB")
        awaitPresenter { presenter.ui.value.draft?.deal?.dealId == dealB }
        flushDeals()
        awaitPresenter { vault.draft("draft_a").dealId == dealB }

        presenter.openBrand(brandId)
        presenter.openDeal(dealA)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealA && presenter.ui.value.dealPage?.timeline.isNullOrEmpty() }
        presenter.openBrand(brandId)
        presenter.openDeal(dealB)
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealB }
        waitForTag("timeline:draft_a")
    }

    @Test
    fun 更新狀況出現在往來_點了看當時套用的項目() {
        seedTwoDeals()
        api.appliedUpdates[dealA] = mutableListOf(
            com.toptomcruise.missy.v2.DealUpdateSuggestion.newBuilder()
                .setSuggestionId("upd_1")
                .setDealId(dealA)
                .setCreatedAt(timestampOf("2026-12-12T02:00:00Z"))
                .addItems(
                    com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setAddTodo(
                        com.toptomcruise.missy.v2.DealUpdateAddTodo.newBuilder().setText("週五前寄合約"),
                    ),
                )
                .build(),
        )
        openDealPage(dealA)
        waitForTag("timeline:upd_1")
        assertTrue(normalizedTexts("timeline:upd_1").contains("套用了 1 項"))

        clickScrolled("timeline:upd_1")

        waitForTag("update-record")
        val texts = normalizedTexts("update-record")
        assertTrue(texts, texts.contains("新增待辦") && texts.contains("週五前寄合約"))
    }

    @Test
    fun 沒有備註不顯示加備註_有備註顯示在品牌名稱下並可改() {
        // 票 #538：沒有備註時不顯示「加備註」；已有備註照舊顯示、可改。
        seedTwoDeals()
        openBrandPage()
        waitForTag("brand-title")
        compose.onAllNodes(tagMatcher("brand-note-add")).assertCountEquals(0)
        compose.onAllNodes(tagMatcher("brand-note")).assertCountEquals(0)

        api.changeBrandNoteExternally(brandId, "付款走月結 30 天")
        vault.upsertBrandCache(api.brands.getValue(brandId))
        presenter.refreshHome()
        presenter.openBrand(brandId)
        waitForTag("brand-note")
        assertTrue(normalizedTexts("brand-note").contains("付款走月結 30 天"))
        clickTag("brand-note")
        typeInto("brand-note-input", "付款走月結 60 天")
        clickTag("brand-note-save")

        awaitPresenter { presenter.ui.value.brandNotePanel == null }
        awaitPresenter { normalizedTexts("brand-note").contains("付款走月結 60 天") }
        compose.onAllNodes(tagMatcher("brand-note-add")).assertCountEquals(0)
    }

    @Test
    fun 別台改過備註_不蓋掉_先顯示最新的_再按一次才改() {
        seedTwoDeals()
        api.changeBrandNoteExternally(brandId, "原本的備註")
        openBrandPage()
        clickTag("brand-note")
        typeInto("brand-note-input", "我寫的")
        api.changeBrandNoteExternally(brandId, "別台寫的")

        clickTag("brand-note-save")

        waitForTag("brand-note-conflict")
        assertTrue(normalizedTexts("brand-note-conflict").contains("別台寫的"))
        assertEquals("我寫的", textOf("brand-note-input"))
        assertEquals("別台寫的", api.brands.getValue(brandId).note)
        clickTag("brand-note-save")
        awaitPresenter { presenter.ui.value.brandNotePanel == null }
        assertEquals("我寫的", api.brands.getValue(brandId).note)
    }

    @Test
    fun 手機更新了但雲端還沒部署_寫備註說這個版本還不能() {
        seedTwoDeals()
        api.changeBrandNoteExternally(brandId, "原本的備註")
        api.brandNoteUnsupported = true
        openBrandPage()
        clickTag("brand-note")
        typeInto("brand-note-input", "付款走月結")
        clickTag("brand-note-save")

        waitForTag("brand-note-error")
        assertTrue(normalizedTexts("brand-note-error").contains("這個版本的雲端還不能寫備註"))
        assertEquals("付款走月結", textOf("brand-note-input"))
    }

    @Test
    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    fun 日期點開日期選擇_不能選未來_按確定收起() {
        val dates = upToToday(java.time.LocalDate.parse("2026-12-14"))
        assertTrue(dates.isSelectableDate(timestampOf("2026-12-14T00:00:00Z").seconds * 1_000))
        assertFalse(dates.isSelectableDate(timestampOf("2026-12-15T00:00:00Z").seconds * 1_000))
        seedTwoDeals()
        openDealPage(dealA)
        openNewNote()

        clickScrolled("note-date")
        waitForText("確定")
        compose.onNode(hasExactText("確定") and hasClickable()).performClick()

        compose.onAllNodes(hasExactText("確定")).assertCountEquals(0)
        assertTrue(normalizedTexts("note-date"), normalizedTexts("note-date").contains("12月14日"))
    }

    @Test
    fun 更新狀況紀錄_品牌改名不寫成新名改成新名() {
        seedTwoDeals()
        seedAppliedUpdate(
            com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setRenameBrand(
                com.toptomcruise.missy.v2.DealUpdateRenameBrand.newBuilder().setBrandId(brandId).setNewName("晴禾選品"),
            ),
        )

        val texts = openAppliedUpdate()

        assertTrue(texts, texts.contains("改品牌名稱") && texts.contains("晴禾選品"))
        assertFalse(texts, texts.contains("晴禾選品 → 晴禾選品"))
    }

    @Test
    fun 更新狀況紀錄_只改待辦期限要看得到改成哪一天() {
        seedTwoDeals()
        seedAppliedUpdate(
            com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setUpdateTodo(
                com.toptomcruise.missy.v2.DealUpdateUpdateTodo.newBuilder().setTodoId("${dealA}_todo_0").setDueDate("2026-12-18"),
            ),
        )

        val texts = openAppliedUpdate()

        assertTrue(texts, texts.contains("改待辦") && texts.contains("整理 POS 欄位對照表"))
        assertTrue(texts, texts.contains("12月18日"))
    }

    @Test
    fun 備註打到一半關掉面板_先問要不要放棄() {
        seedTwoDeals()
        api.changeBrandNoteExternally(brandId, "原本的備註")
        openBrandPage()
        clickTag("brand-note")
        typeInto("brand-note-input", "付款走月結 60 天")

        compose.onNode(SemanticsMatcher("關閉") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == "關閉" }
        }).performClick()

        waitForText("繼續編輯")
    }

    @Test
    fun 更新狀況紀錄_新增待辦要看得到期限() {
        seedTwoDeals()
        seedAppliedUpdate(
            com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setAddTodo(
                com.toptomcruise.missy.v2.DealUpdateAddTodo.newBuilder().setText("寄樣品").setDueDate("2026-12-18"),
            ),
        )

        val texts = openAppliedUpdate()

        assertTrue(texts, texts.contains("新增待辦") && texts.contains("寄樣品") && texts.contains("12月18日"))
    }

    @Test
    fun 更新狀況紀錄_改待辦內容只寫一次() {
        seedTwoDeals()
        // 套用之後，那張待辦現在的文字就是新內容。
        seedAppliedUpdate(
            com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setUpdateTodo(
                com.toptomcruise.missy.v2.DealUpdateUpdateTodo.newBuilder().setTodoId("${dealA}_todo_0").setText("整理 POS 欄位對照表"),
            ),
        )

        val texts = openAppliedUpdate()

        assertEquals(texts, 1, texts.split("整理 POS 欄位對照表").size - 1)
    }

    @Test
    fun 更新狀況紀錄_改信稿寫出改了什麼() {
        seedTwoDeals()
        seedAppliedUpdate(
            com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setReviseLetter(
                com.toptomcruise.missy.v2.DealUpdateReviseLetter.newBuilder()
                    .setLetterId("letter_x").setSubject("新版報價與時程").setBody("改成 12 月 18 日寄樣品。"),
            ),
        )

        val texts = openAppliedUpdate()

        assertTrue(texts, texts.contains("主旨改成") && texts.contains("新版報價與時程"))
        assertTrue(texts, texts.contains("內文改成") && texts.contains("改成 12 月 18 日寄樣品。"))
    }

    @Test
    fun 更新狀況紀錄_待辦後來做完了還看得到是哪一件() {
        seedTwoDeals()
        api.seedDeal(
            api.serverDeals.getValue(dealA),
            todos = listOf(
                dealTodo("${dealA}_todo_0", "own_$dealA", "整理 POS 欄位對照表")
                    .toBuilder().setState(TodoState.TODO_STATE_DONE).build(),
            ),
        )
        seedAppliedUpdate(
            com.toptomcruise.missy.v2.DealUpdateItem.newBuilder().setUpdateTodo(
                com.toptomcruise.missy.v2.DealUpdateUpdateTodo.newBuilder().setTodoId("${dealA}_todo_0").setDueDate("2026-12-18"),
            ),
        )

        val texts = openAppliedUpdate()

        assertTrue(texts, texts.contains("整理 POS 欄位對照表"))
    }

    @Test
    fun 備註放棄確認_繼續編輯字還在_放棄才關_沒改直接關() {
        seedTwoDeals()
        api.changeBrandNoteExternally(brandId, "原本的備註")
        openBrandPage()
        clickTag("brand-note")
        typeInto("brand-note-input", "付款走月結 60 天")
        clickClose()
        clickText("繼續編輯")
        assertTrue(normalizedTexts("brand-note-input"), "付款走月結 60 天" in normalizedTexts("brand-note-input"))

        clickClose()
        clickText("放棄變更")
        awaitPresenter { presenter.ui.value.brandNotePanel == null }

        clickTag("brand-note")
        waitForTag("brand-note-input")
        clickClose()
        awaitPresenter { presenter.ui.value.brandNotePanel == null }
        assertTrue(api.noteWrites.isEmpty())
    }

    @Test
    fun 備註打到一半按返回鍵_面板留著先問_字還在() {
        seedTwoDeals()
        api.changeBrandNoteExternally(brandId, "原本的備註")
        openBrandPage()
        clickTag("brand-note")
        typeInto("brand-note-input", "付款走月結 60 天")

        // 面板是自己的視窗，返回鍵送到它身上。
        compose.runOnUiThread {
            (ShadowDialog.getLatestDialog() as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()

        clickText("繼續編輯")
        compose.onNodeWithTag("brand-note-input").assertIsDisplayed()
        assertTrue(normalizedTexts("brand-note-input"), "付款走月結 60 天" in normalizedTexts("brand-note-input"))
    }

    private fun clickClose() {
        compose.onNode(SemanticsMatcher("關閉") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == "關閉" }
        }).performClick()
        compose.waitForIdle()
    }

    private fun clickText(text: String) {
        waitForText(text)
        compose.onNode(hasExactText(text) and hasClickable()).performClick()
        compose.waitForIdle()
    }

    private fun seedAppliedUpdate(item: com.toptomcruise.missy.v2.DealUpdateItem.Builder) {
        api.appliedUpdates[dealA] = mutableListOf(
            com.toptomcruise.missy.v2.DealUpdateSuggestion.newBuilder()
                .setSuggestionId("upd_1").setDealId(dealA)
                .setCreatedAt(timestampOf("2026-12-12T02:00:00Z"))
                .addItems(item)
                .build(),
        )
    }

    private fun openAppliedUpdate(): String {
        openDealPage(dealA)
        clickScrolled("timeline:upd_1")
        waitForTag("update-record")
        return normalizedTexts("update-record")
    }

    private fun openNewNote() {
        clickScrolled("note-add")
        waitForTag("note-save")
    }

    private fun timestampOf(iso: String) = timestampFromEpochMillis(Instant.parse(iso).toEpochMilli())

    private fun openDealPage(dealId: String) {
        openBrandPage()
        clickTag("deal-open-card:$dealId")
        waitForTag("stage-ladder")
        compose.waitForDealLoaded()
    }

    private fun ladderOrNull(): String? = compose.onAllNodes(tagMatcher("stage-ladder"))
        .fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()?.let(::normalize)

    private fun ladder(): String = requireNotNull(ladderOrNull())

    private fun openStageSheet() {
        clickTag("stage-ladder")
        waitForTag("stage-submit")
    }

    private fun changeStageTo(stage: String) {
        openStageSheet()
        clickTag("stage-choice:$stage")
        clickTag("stage-submit")
    }

    private fun bar(stage: String): String = compose.onNodeWithTag("stage-bar:$stage")
        .fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString().let(::normalize)

    private fun top(tag: String): Float {
        waitForTag(tag)
        return compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
    }

    private fun clickScrolled(tag: String) {
        waitForTag(tag)
        compose.onNodeWithTag(tag).performScrollTo()
        clickTag(tag)
    }

    private fun openBrandList() {
        show()
        presenter.openBrands()
        waitForTag("stage-bar:PROSPECT")
        awaitPresenter { presenter.ui.value.brandList?.rows?.size == 4 }
        compose.waitForIdle()
    }

    /** 晴禾＝進行中（提案＋潛在）、山嵐＝潛在、星森＝已結束（成交）、空白品牌＝還沒有商機。 */
    private fun seedStageBrands() {
        seedDeal(dealA, "五店擴點")
        seedDeal(dealB, "品牌官網改版")
        api.serverDeals[dealA] = api.changedStage(api.serverDeals[dealA]!!, DealStage.DEAL_STAGE_PROPOSAL)
        seedDeal("deal_shanlan", "門市導入", brandId = "brand_shanlan", brandDisplayName = "山嵐茶屋")
        seedDeal("deal_xingsen", "年度合作", brandId = "brand_xingsen", brandDisplayName = "星森書店")
        api.serverDeals["deal_xingsen"] = api.changedStage(api.serverDeals["deal_xingsen"]!!, DealStage.DEAL_STAGE_WON)
        api.brands["brand_empty"] = com.toptomcruise.missy.v2.brand {
            brandId = "brand_empty"
            displayName = "空白品牌"
            revision = 1
            createdAt = timestampFromEpochMillis(1)
            updatedAt = timestampFromEpochMillis(1)
        }
    }

    private fun openBrandPage() {
        show()
        presenter.openBrand(brandId)
        waitForTag("deal-add")
    }

    private fun createDealNamed(name: String, status: String = "") {
        clickTag("deal-add")
        typeInto("deal-name-input", name)
        if (status.isNotEmpty()) typeInto("deal-status-input", status)
        clickTag("deal-name-submit")
    }

    private fun inputUnder(tag: String): SemanticsMatcher = hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(tagMatcher(tag))

    private fun typeInto(tag: String, text: String) {
        compose.waitUntilAtLeastOneExists(inputUnder(tag), 10_000)
        compose.onNode(inputUnder(tag)).performTextReplacement(text)
        compose.waitForIdle()
    }

    private fun textOf(tag: String): String? =
        compose.onNode(inputUnder(tag)).fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text

    private fun show() {
        compose.setContent {
            MissyTheme { T1App(presenter) }
        }
        compose.waitForIdle()
    }

    private fun openDraft(draftId: String) {
        presenter.openDraftById(draftId, DraftTab.Summary)
        awaitPresenter { presenter.ui.value.draft?.draftId == draftId }
        compose.waitForIdle()
    }

    /**
     * 歸案現在是連網送出（票 #111）：按下去只改記憶體，跨過 4 秒窗才送；
     * 送出後補拉一次讓畫面以雲端為準。舊佇列的 flush 留著，升級前的列照樣要送得出去。
     */
    private fun flushDeals() {
        clock.now += 4_000
        runBlocking { sender.drain() }
        runBlocking { repository.flushOnlineAssignments() }
    }

    private fun clickTag(tag: String) {
        compose.waitUntilAtLeastOneExists(tagMatcher(tag), 10_000)
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun waitForTag(tag: String) {
        compose.waitUntilAtLeastOneExists(tagMatcher(tag), 10_000)
    }

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun hasSetText(): SemanticsMatcher =
        SemanticsMatcher("可以輸入") { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.SetText) != null }

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
    }

    private fun editableText(): String =
        compose.onAllNodes(hasSetText()).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private fun textsUnder(tag: String): List<String> {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return collectTexts(node)
    }

    private fun collectTexts(node: SemanticsNode): List<String> = buildList {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(it.text) }
        node.config.getOrNull(SemanticsProperties.EditableText)?.let { add(it.text) }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(it) }
        node.children.forEach { addAll(collectTexts(it)) }
    }

    private fun normalize(text: String): String = text.replace("\u2060", "").replace('\u00A0', ' ')

    private fun normalizedTexts(tag: String): String =
        textsUnder(tag).joinToString("\n") { normalize(it) }

    private fun hasExactText(text: String): SemanticsMatcher = SemanticsMatcher("文字等於 $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { normalize(it.text) } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let(::normalize))
        values.any { it == text }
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

    private fun hasText(needle: String): SemanticsMatcher = SemanticsMatcher("文字包含 $needle") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        values.any { normalize(it).contains(normalize(needle)) }
    }

    private fun hasClickable(): SemanticsMatcher = SemanticsMatcher("可點") {
        it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick) != null
    }

    // ---------------------------------------------------------------- 票 #509 會後直接記到商機

    private fun autoProgressAction(
        draftId: String,
        itemId: String = "signing_date",
        date: String = "2027-01-08",
        quote: String = "講定 1 月 8 日簽約",
        state: DraftAutoState = DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
    ): DraftAutoAction = DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS)
        .setDraftId(draftId)
        .setItemId(itemId)
        .setQuote(quote)
        .setOccurredAt(timestampOf("2026-12-11T06:00:00Z"))
        .setState(state)
        .setDealId(dealA)
        .setTerm(com.toptomcruise.missy.v2.DealTermValue.newBuilder().setDate(date))
        .build()

    private fun autoCheckAction(
        draftId: String,
        itemId: String = "proposal_and_quote_sent",
        quote: String = "方案和報價今天都送出去了",
        state: DraftAutoState = DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
    ): DraftAutoAction = DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS)
        .setDraftId(draftId)
        .setItemId(itemId)
        .setQuote(quote)
        .setOccurredAt(timestampOf("2026-12-11T06:00:00Z"))
        .setState(state)
        .setDealId(dealA)
        .setDone(true)
        .build()

    private fun autoStageAction(
        draftId: String,
        stage: DealStage = DealStage.DEAL_STAGE_PROPOSAL,
        quote: String = "今天已經正式送提案了",
        state: DraftAutoState = DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
    ): DraftAutoAction = DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE)
        .setDraftId(draftId)
        .setQuote(quote)
        .setOccurredAt(timestampOf("2026-12-11T06:00:00Z"))
        .setState(state)
        .setDealId(dealA)
        .setStage(stage.number)
        .build()

    private fun autoCloseAction(
        draftId: String,
        date: String = "2027-01-08",
        quote: String = "一月中簽約",
        state: DraftAutoState = DraftAutoState.DRAFT_AUTO_STATE_APPLIED,
    ): DraftAutoAction = DraftAutoAction.newBuilder()
        .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE)
        .setDraftId(draftId)
        .setQuote(quote)
        .setOccurredAt(timestampOf("2026-12-11T06:00:00Z"))
        .setState(state)
        .setDealId(dealA)
        .setText(date)
        .build()

    private fun seedDirectDraft(
        actions: List<DraftAutoAction> = listOf(
            autoProgressAction("draft_direct"),
            autoStageAction("draft_direct"),
            autoCloseAction("draft_direct"),
        ),
    ): Draft {
        val draft = draftLabel(
            "draft_direct",
            dealA,
            "五店擴點",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
        ).toBuilder()
            .setAutoActionsEnabled(true)
            .addAllAutoActions(actions)
            .build()
        seedDraft(draft)
        return draft
    }

    @Test
    fun 草稿頁_直接記的推進階段成交日收在同一份摘要_附原話可復原() {
        seedTwoDeals()
        seedDirectDraft()
        show()
        openDraft("draft_direct")

        waitForTag("draft-auto-summary")
        assertTrue(normalizedTexts("draft-auto-summary").contains("3 項已記到商機"))
        clickTag("draft-auto-expand")
        waitForTag("draft-auto-fields")
        val details = normalizedTexts("draft-auto-fields")
        assertTrue(details, details.contains("「講定 1 月 8 日簽約」"))
        assertTrue(details, details.contains("「今天已經正式送提案了」"))
        assertTrue(details, details.contains("「一月中簽約」"))
        assertTrue(details, details.contains("已記到商機"))

        clickScrolled("draft-progress:signing_date:restore")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS &&
                api.undoAutoCalls.last().itemId == "signing_date" &&
                presenter.ui.value.draft?.autoActions?.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS }?.state == DraftAutoState.DRAFT_AUTO_STATE_UNDONE
        }
        waitForText("已復原這項推進")
        assertTrue(normalizedTexts("draft-auto-summary").contains("2 項已記到商機"))

        clickScrolled("auto-action-undo:stage")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_STAGE &&
                presenter.ui.value.draft?.autoActions?.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE }?.state == DraftAutoState.DRAFT_AUTO_STATE_UNDONE
        }
        clickScrolled("auto-action-undo:close")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_EXPECTED_CLOSE &&
                presenter.ui.value.draft?.autoActions?.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE }?.state == DraftAutoState.DRAFT_AUTO_STATE_UNDONE
        }
    }

    @Test
    fun 草稿頁_待確認的階段留目前或按用這次才改_離線不能按() {
        seedTwoDeals()
        seedDirectDraft(listOf(autoStageAction("draft_direct", DealStage.DEAL_STAGE_WON, "合約今天簽回來了", DraftAutoState.DRAFT_AUTO_STATE_PENDING)))
        show()
        openDraft("draft_direct")
        waitForTag("draft-auto-summary")
        assertTrue(normalizedTexts("draft-auto-summary").contains("1 件待確認"))
        clickTag("draft-auto-expand")
        waitForTag("auto-action:stage")
        assertTrue(normalizedTexts("auto-action:stage").contains("先不要"))
        assertTrue(normalizedTexts("auto-action:stage").contains("確認"))

        network.setOnline(false)
        awaitPresenter { !presenter.ui.value.sync.online }
        compose.onNodeWithTag("auto-action-use:stage").assertIsNotEnabled()
        compose.onNodeWithTag("auto-action-keep:stage").assertIsNotEnabled()
        network.setOnline(true)
        awaitPresenter { presenter.ui.value.sync.online }

        clickScrolled("auto-action-use:stage")
        awaitPresenter {
            api.dealStageCalls.lastOrNull()?.stage == DealStage.DEAL_STAGE_WON &&
                presenter.ui.value.draft?.autoActions?.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE }?.state == DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED
        }
        waitForText("改到「成交」了")
    }

    @Test
    fun 商機頁_直接記的推進階段成交日看得到原話_一鍵復原且回到原樣() {
        seedTwoDeals()
        seedClose(dealA, "2027-01-08")
        api.serverCloses[dealA] = api.serverCloses[dealA]!!.toBuilder()
            .setOrigin(com.toptomcruise.missy.v2.ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY)
            .setBasis(
                com.toptomcruise.missy.v2.ExpectedCloseBasis.newBuilder()
                    .setDraftId("draft_direct")
                    .setQuote("一月中簽約")
                    .setOccurredAt(timestampOf("2026-12-11T06:00:00Z")),
            )
            .build()
        api.changeProgress(dealA, "proposal_and_quote_sent") { it.setDone(true) }
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        seedDirectDraft(listOf(
            autoCheckAction("draft_direct"),
            autoStageAction("draft_direct"),
            autoCloseAction("draft_direct"),
        ))
        openDealPage(dealA)

        // 平常：沒有另外一份自動項目區，只在各項自己身上看得出是 Missy 記的；原話與復原預設收起（票 #538）。
        assertTrue(compose.onAllNodes(tagMatcher("deal-auto-actions")).fetchSemanticsNodes().isEmpty())
        waitForTag("stage-missy")
        assertTrue(closeRow(), closeRow().contains("Missy 估"))
        assertEquals("預期成交日原話預設收起", 0, tagCount("close-basis"))
        assertEquals("預期成交日復原預設收起", 0, tagCount("close-auto-undo"))
        assertEquals("票 #543：商機頁不再有推進清單", 0, tagCount("deal-progress"))

        // 點開階段紀錄面板看推進那一項：看得到會議日期、原話、開那一場草稿與復原。
        openStageSheet()
        waitForTag("stage-recorded-auto:proposal_and_quote_sent")
        clickScrolled("stage-recorded-auto:proposal_and_quote_sent")
        waitForTag("auto-basis:stage-recorded:proposal_and_quote_sent")
        val basis = normalizedTexts("auto-basis:stage-recorded:proposal_and_quote_sent")
        assertTrue(basis, basis.contains("「方案和報價今天都送出去了」"))
        assertTrue(basis, basis.contains("12月11日"))
        assertTrue(basis, basis.contains("會後草稿"))
        clickScrolled("auto-undo:stage-recorded:proposal_and_quote_sent")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS &&
                presenter.ui.value.dealPage?.progress?.entries?.containsKey("proposal_and_quote_sent") != true
        }
        waitForText("已復原這項推進")
        presenter.dismissDealStage()

        // 預期成交日：點開「Missy 記的」才看得到原句、出處與復原。
        expandCloseBasis()
        assertTrue(normalizedTexts("close-basis"), normalizedTexts("close-basis").contains("「一月中簽約」"))
        waitForTag("close-auto-undo")
        clickScrolled("close-auto-undo")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_EXPECTED_CLOSE &&
                presenter.ui.value.dealPage?.expectedClose?.date.isNullOrEmpty()
        }
        waitForText("已復原預期成交日")

        // 階段：點進度條上的「Missy 記的」看原話與復原。
        clickScrolled("stage-missy")
        waitForTag("auto-basis:stage")
        assertTrue(normalizedTexts("auto-basis:stage").contains("「今天已經正式送提案了」"))
        clickScrolled("auto-undo:stage")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_STAGE &&
                presenter.ui.value.dealPage?.stage == DealPhase.PROSPECT
        }
    }

    @Test
    fun 商機頁_原話出處可以打開那一場的會後草稿() {
        seedTwoDeals()
        api.changeProgress(dealA, "proposal_and_quote_sent") { it.setDone(true) }
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        seedDirectDraft(listOf(autoCheckAction("draft_direct")))
        openDealPage(dealA)
        openStageSheet()
        clickScrolled("stage-recorded-auto:proposal_and_quote_sent")
        waitForTag("auto-open:stage-recorded:proposal_and_quote_sent")
        clickScrolled("auto-open:stage-recorded:proposal_and_quote_sent")
        awaitPresenter { presenter.ui.value.screen == T1Screen.Draft && presenter.ui.value.draft?.draftId == "draft_direct" }
    }

    @Test
    fun 商機頁_待確認的階段直接看得到_不用點開() {
        seedTwoDeals()
        seedDirectDraft(listOf(autoStageAction("draft_direct", DealStage.DEAL_STAGE_WON, "合約今天簽回來了", DraftAutoState.DRAFT_AUTO_STATE_PENDING)))
        openDealPage(dealA)
        waitForTag("stage-auto-decision")
        val card = normalizedTexts("stage-auto-decision")
        assertTrue(card, card.contains("合約今天簽回來了") && card.contains("先不要") && card.contains("確認"))
    }

    @Test
    fun 商機頁_推進跟他自己填的不同_直接放在那一項旁邊_留目前就不動() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        val current = api.serverProgress[dealA] ?: com.toptomcruise.missy.v2.DealProgress.getDefaultInstance()
        api.serverProgress[dealA] = current.toBuilder().addCandidates(
            com.toptomcruise.missy.v2.DealProgressCandidate.newBuilder()
                .setDraftId("draft_direct")
                .setItemId("proposal_and_quote_sent")
                .setQuote("方案和報價今天都送出去了")
                .setOccurredAt(timestampOf("2026-12-11T06:00:00Z"))
                .setState(com.toptomcruise.missy.v2.DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING)
                .build(),
        ).build()
        seedDirectDraft(emptyList())
        openDealPage(dealA)
        waitForTag("progress-decision:proposal_and_quote_sent")
        val decision = normalizedTexts("progress-decision:proposal_and_quote_sent")
        assertTrue(decision, decision.contains("方案和報價今天都送出去了") && decision.contains("留目前") && decision.contains("用這次"))
        clickScrolled("progress-decision-keep:proposal_and_quote_sent")
        awaitPresenter {
            api.serverProgress[dealA]!!.candidatesList.first().state ==
                com.toptomcruise.missy.v2.DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_KEPT
        }
        awaitPresenter { compose.onAllNodes(tagMatcher("progress-decision:proposal_and_quote_sent")).fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun 商機頁_三場會議同一項只出現一次_是最新那場的原話與復原() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        val base = Instant.parse("2026-12-11T06:00:00Z").toEpochMilli()
        fun meetingAction(draftId: String, quote: String, at: Long, state: DraftAutoState): DraftAutoAction =
            autoCheckAction(draftId, quote = quote, state = state).toBuilder()
                .setOccurredAt(timestampFromEpochMillis(at))
                .build()
        listOf(
            "draft_m1" to meetingAction("draft_m1", "第一場送方案", base, DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED),
            "draft_m2" to meetingAction("draft_m2", "第二場又送一次", base + 60_000, DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED),
            "draft_m3" to meetingAction("draft_m3", "第三場送最終方案", base + 120_000, DraftAutoState.DRAFT_AUTO_STATE_APPLIED),
        ).forEach { (draftId, action) ->
            val d = draftLabel(draftId, dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
                .toBuilder().setAutoActionsEnabled(true).addAutoActions(action).build()
            seedDraft(d)
        }
        api.changeProgress(dealA, "proposal_and_quote_sent") { it.setDone(true) }
        openDealPage(dealA)
        openStageSheet()
        assertEquals(1, tagCount("stage-recorded-auto:proposal_and_quote_sent"))
        clickScrolled("stage-recorded-auto:proposal_and_quote_sent")
        val basis = normalizedTexts("auto-basis:stage-recorded:proposal_and_quote_sent")
        assertTrue(basis, basis.contains("「第三場送最終方案」"))
        assertFalse(basis, basis.contains("第一場送方案"))
        clickScrolled("auto-undo:stage-recorded:proposal_and_quote_sent")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.draftId == "draft_m3" &&
                api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS
        }
    }

    @Test
    fun 商機頁_較新那場已復原_較舊那場的Missy記的仍看得到() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        val base = Instant.parse("2026-12-11T06:00:00Z").toEpochMilli()
        fun action(draftId: String, quote: String, at: Long, state: DraftAutoState): DraftAutoAction =
            autoCheckAction(draftId, quote = quote, state = state).toBuilder()
                .setOccurredAt(timestampFromEpochMillis(at))
                .build()
        seedDraft(
            draftLabel("draft_m1", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
                .toBuilder().setAutoActionsEnabled(true)
                .addAutoActions(action("draft_m1", "第一場送方案", base, DraftAutoState.DRAFT_AUTO_STATE_APPLIED)).build(),
        )
        seedDraft(
            draftLabel("draft_m2", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
                .toBuilder().setAutoActionsEnabled(true)
                .addAutoActions(action("draft_m2", "第二場已復原", base + 60_000, DraftAutoState.DRAFT_AUTO_STATE_UNDONE)).build(),
        )
        api.changeProgress(dealA, "proposal_and_quote_sent") { it.setDone(true) }
        openDealPage(dealA)
        openStageSheet()
        waitForTag("stage-recorded-auto:proposal_and_quote_sent")
        assertEquals(1, tagCount("stage-recorded-auto:proposal_and_quote_sent"))
        clickScrolled("stage-recorded-auto:proposal_and_quote_sent")
        val basis = normalizedTexts("auto-basis:stage-recorded:proposal_and_quote_sent")
        assertTrue(basis, basis.contains("「第一場送方案」"))
        assertFalse(basis, basis.contains("第二場已復原"))
        clickScrolled("auto-undo:stage-recorded:proposal_and_quote_sent")
        awaitPresenter {
            api.undoAutoCalls.lastOrNull()?.draftId == "draft_m1" &&
                api.undoAutoCalls.lastOrNull()?.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS
        }
    }

    @Test
    fun 商機頁_留目前後較舊那場的待決不再出現() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        val base = Instant.parse("2026-12-11T06:00:00Z").toEpochMilli()
        fun pending(draftId: String, quote: String, at: Long, state: com.toptomcruise.missy.v2.DealProgressCandidateState): com.toptomcruise.missy.v2.DealProgressCandidate =
            com.toptomcruise.missy.v2.DealProgressCandidate.newBuilder()
                .setDraftId(draftId)
                .setItemId("proposal_and_quote_sent")
                .setQuote(quote)
                .setOccurredAt(timestampFromEpochMillis(at))
                .setState(state)
                .build()
        val current = api.serverProgress[dealA] ?: com.toptomcruise.missy.v2.DealProgress.getDefaultInstance()
        api.serverProgress[dealA] = current.toBuilder()
            .addCandidates(pending("draft_m1", "第一場送方案", base, com.toptomcruise.missy.v2.DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING))
            .addCandidates(pending("draft_m2", "第二場留目前", base + 60_000, com.toptomcruise.missy.v2.DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_KEPT))
            .build()
        seedDirectDraft(emptyList())
        openDealPage(dealA)
        waitForTag("stage-ladder")
        assertEquals(0, tagCount("deal-progress"))
        assertEquals(0, tagCount("progress-decision:proposal_and_quote_sent"))
    }

    // ---------------------------------------------------------------- 票 #538 商機頁重新排序與收合

    @Test
    fun 商機頁新順序_階段預期成交日待辦往來MEDDIC客戶在意的事聯絡人推進() {
        seedTwoDeals()
        seedMeddicDraft()
        openDealPage(dealA)
        waitForTag("deal-facts")
        waitForTag("deal-timeline")
        waitForTag("deal-todos")
        waitForTag("contacts-section")

        assertTrue("階段要在預期成交日上面", top("stage-ladder") < top("expected-close"))
        assertTrue("預期成交日要在待辦上面", top("expected-close") < top("deal-todos"))
        assertTrue("待辦要在更新狀況上面", top("deal-todos") < top("status-update-open"))
        assertTrue("更新狀況要在往來上面", top("status-update-open") < top("deal-timeline"))
        assertTrue("往來要在 MEDDIC 上面", top("deal-timeline") < top("deal-meddic"))
        assertTrue("MEDDIC 要在客戶在意的事上面", top("deal-meddic") < top("deal-facts"))
        assertTrue("客戶在意的事要在聯絡人上面", top("deal-facts") < top("contacts-section"))
        assertEquals("票 #543：推進清單已從商機頁移到階段紀錄面板", 0, tagCount("deal-progress"))
    }

    @Test
    fun 往來超過三筆先列三筆_點開看到全部再收起() {
        seedTwoDeals()
        (1..5).forEach { i ->
            val date = "2026-12-${(10 - i).toString().padStart(2, '0')}"
            api.putNote(api.note("note_$i", dealA, "第 $i 筆往來紀錄", date))
        }
        openDealPage(dealA)
        waitForTag("timeline:note_1")
        assertEquals(1, tagCount("timeline:note_2"))
        assertEquals(1, tagCount("timeline:note_3"))
        assertEquals("第 4 筆預設收起", 0, tagCount("timeline:note_4"))
        assertEquals("第 5 筆預設收起", 0, tagCount("timeline:note_5"))
        assertTrue(normalizedTexts("timeline-toggle").contains("看更多往來（還有 2 筆）"))

        clickScrolled("timeline-toggle")
        waitForTag("timeline:note_4")
        waitForTag("timeline:note_5")
        assertTrue(normalizedTexts("timeline-toggle").contains("收起較早的往來"))

        clickScrolled("timeline-toggle")
        awaitPresenter { tagCount("timeline:note_4") == 0 && tagCount("timeline:note_5") == 0 }
    }

    @Test
    fun 客戶在意的事超過三件先列三件_點開才看其餘與原話出處() {
        seedTwoDeals()
        seedHopeFacts(5)
        openDealPage(dealA)
        waitForTag("fact-card:fact_1")
        assertEquals(1, tagCount("fact-card:fact_2"))
        assertEquals(1, tagCount("fact-card:fact_3"))
        assertEquals("第 4 件預設收起", 0, tagCount("fact-card:fact_4"))
        assertEquals("第 5 件預設收起", 0, tagCount("fact-card:fact_5"))
        assertFalse("原話預設收起", normalizedTexts("fact-card:fact_1").contains("原話第 1 句"))
        assertTrue(normalizedTexts("facts-toggle").contains("還有 2 件"))

        clickScrolled("fact-toggle:fact_1")
        awaitPresenter { normalizedTexts("fact-card:fact_1").contains("原話第 1 句") }

        clickScrolled("facts-toggle")
        waitForTag("fact-card:fact_4")
        waitForTag("fact-card:fact_5")
        assertTrue(normalizedTexts("facts-toggle").contains("收起其餘 2 件"))
    }

    @Test
    fun 客戶在意的事_超過三件的失敗項目收合狀態仍看得到重試() {
        seedTwoDeals()
        seedHopeFacts(5)
        openDealPage(dealA)
        clickScrolled("facts-toggle")
        waitForTag("fact-swipe:fact_4")
        compose.swipeCard("fact-swipe:fact_4", right = true)
        clock.now += 4_000
        api.offline = true
        network.setOnline(false)
        runBlocking { repository.flushOnlineFactActions() }
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == "fact_4" }
                ?.sync?.state == MutationSyncStateUi.REJECTED
        }

        // 收起清單後失敗那件仍看得到，正常的第 5 件照常收起。
        clickScrolled("facts-toggle")
        waitForTag("fact-retry:fact_4")
        awaitPresenter { tagCount("fact-card:fact_5") == 0 }
    }

    @Test
    fun 商機頁_推進要他決定的收合時放在上面_展開後回到那一項旁邊() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        val current = api.serverProgress[dealA] ?: com.toptomcruise.missy.v2.DealProgress.getDefaultInstance()
        api.serverProgress[dealA] = current.toBuilder().addCandidates(
            com.toptomcruise.missy.v2.DealProgressCandidate.newBuilder()
                .setDraftId("draft_direct")
                .setItemId("proposal_and_quote_sent")
                .setQuote("方案和報價今天都送出去了")
                .setOccurredAt(timestampOf("2026-12-11T06:00:00Z"))
                .setState(com.toptomcruise.missy.v2.DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING),
        ).build()
        seedDirectDraft(emptyList())
        openDealPage(dealA)

        val decision = "progress-decision:proposal_and_quote_sent"
        assertTrue("待決定要在更新狀況上面", top(decision) < top("status-update-open"))
        assertTrue(normalizedTexts("missy-screen:Deal").contains("目前：未完成"))
        assertEquals("票 #543：商機頁不再有推進清單", 0, tagCount("deal-progress"))
        assertEquals("同一件只出現一次", 1, tagCount(decision))
    }

    @Test
    fun 商機頁_建議進入下一階_推進收合時就在上面看得到() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_NEGOTIATION)
        seedNegotiationDone(dealA)
        openDealPage(dealA)

        assertTrue("建議要在更新狀況上面", top("progress-suggestion") < top("status-update-open"))
        assertEquals(0, tagCount("progress-all"))
    }

    @Test
    fun 商機頁_兩場會議記同一項推進_收合那一行只算一項() {
        seedTwoDeals()
        seedStage(dealA, DealStage.DEAL_STAGE_PROPOSAL)
        seedDirectDraft(listOf(autoCheckAction("draft_direct"), autoCheckAction("draft_other", quote = "第二次說送出了")))
        api.changeProgress(dealA, "proposal_and_quote_sent") { it.setDone(true) }
        openDealPage(dealA)
        openStageSheet()
        waitForTag("stage-recorded-auto:proposal_and_quote_sent")
        assertEquals(1, tagCount("stage-recorded-auto:proposal_and_quote_sent"))
    }

    @Test
    fun 客戶在意的事_收起來的還沒確認_寫出幾件() {
        seedTwoDeals()
        seedHopeFacts(5)
        openDealPage(dealA)
        waitForTag("facts-toggle")

        assertTrue(normalizedTexts("facts-toggle"), normalizedTexts("facts-toggle").contains("還有 2 件，2 件等你確認"))
    }

    @Test
    fun 客戶在意的事_展開後後面那件送出失敗_留在原位() {
        seedTwoDeals()
        seedHopeFacts(5)
        openDealPage(dealA)
        clickScrolled("facts-toggle")
        waitForTag("fact-swipe:fact_5")

        compose.swipeCard("fact-swipe:fact_5", right = true)
        clock.now += 4_000
        api.offline = true
        network.setOnline(false)
        runBlocking { repository.flushOnlineFactActions() }
        waitForTag("fact-retry:fact_5")

        assertTrue("仍在第 4 件下面", top("fact-card:fact_4") < top("fact-card:fact_5"))
    }

    @Test
    fun 復原一場草稿的自動項目_不會清掉別場的自動項目() {
        seedTwoDeals()
        val m1 = autoCheckAction("draft_m1", quote = "第一場送方案")
        val m2 = autoCheckAction("draft_m2", quote = "第二場送方案")
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test").setDealId(dealA).setBrandId(brandId)
            .setShortName("五店擴點").setRevision(1).build()
        vault.saveDealSnapshot(
            com.toptomcruise.missy.v2.DealSnapshot.newBuilder()
                .setWorkspaceId("ws_test").setDeal(deal)
                .addAutoActions(m1).addAutoActions(m2).build(),
        )
        val undone = m1.toBuilder().setState(DraftAutoState.DRAFT_AUTO_STATE_UNDONE).build()
        val draft = draftLabel("draft_m1", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .toBuilder().setAutoActionsEnabled(true).addAutoActions(undone).build()
        vault.applyDraftAutoUndoResult(
            com.toptomcruise.missy.v2.UndoDraftAutoActionsResult.newBuilder()
                .setDraft(draft).addAutoActions(undone).build(),
            "ws_test",
            0,
        )
        val actions = vault.dealSnapshot(dealA)!!.autoActionsList
        assertEquals(2, actions.size)
        assertEquals(DraftAutoState.DRAFT_AUTO_STATE_UNDONE, actions.first { it.draftId == "draft_m1" }.state)
        assertEquals(DraftAutoState.DRAFT_AUTO_STATE_APPLIED, actions.first { it.draftId == "draft_m2" }.state)
        assertEquals("第二場送方案", actions.first { it.draftId == "draft_m2" }.quote)
    }

    @Test
    fun 復原解除其中一場_快取裡合併的那張卡換成只剩另一場的出處() {
        seedTwoDeals()
        fun card(revision: Long, vararg draftIds: String) = com.toptomcruise.missy.v2.BrandFact.newBuilder()
            .setWorkspaceId("ws_test").setBrandFactId("fact_merged").setBrandId(brandId).setDealId(dealA)
            .setText("五店同月上線").setRevision(revision)
            .addAllSources(draftIds.map { com.toptomcruise.missy.v2.BrandFactSource.newBuilder().setDraftId(it).build() })
            .build()
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test").setDealId(dealA).setBrandId(brandId)
            .setShortName("五店擴點").setRevision(1).build()
        vault.saveDealSnapshot(
            com.toptomcruise.missy.v2.DealSnapshot.newBuilder()
                .setWorkspaceId("ws_test").setDeal(deal).addFacts(card(2, "draft_m2", "draft_m1")).build(),
        )
        vault.applyDraftAutoUndoResult(
            com.toptomcruise.missy.v2.UndoDraftAutoActionsResult.newBuilder()
                .setDraft(draftLabel("draft_m1", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED))
                .setDeal(deal).addFacts(card(3, "draft_m2")).build(),
            "ws_test",
            0,
        )
        val fact = vault.dealSnapshot(dealA)!!.factsList.single()
        assertEquals(listOf("draft_m2"), fact.sourcesList.map { it.draftId })
    }

    // ---------------------------------------------------------------- 種資料

    private fun seedDeal(
        dealId: String,
        shortName: String,
        brandId: String = this.brandId,
        brandDisplayName: String = "晴禾選品",
        facts: List<String> = emptyList(),
        todos: List<String> = emptyList(),
    ) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandDisplayName)
            .setShortName(shortName)
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        val factModels = facts.mapIndexed { index, text -> dealFact("${dealId}_fact_$index", brandId, text) }
        val todoModels = todos.mapIndexed { index, text -> dealTodo("${dealId}_todo_$index", "own_$dealId", text) }
        api.seedDeal(deal, factModels, todoModels)
    }

    private fun seedHopeFacts(count: Int) {
        val facts = (1..count).map { i ->
            com.toptomcruise.missy.v2.BrandFact.newBuilder()
                .setWorkspaceId("ws_test")
                .setBrandFactId("fact_$i")
                .setBrandId(brandId)
                .setDealId(dealA)
                .setText("客戶在意第 $i 件事")
                .setState(com.toptomcruise.missy.v2.BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE)
                .setSource(
                    com.toptomcruise.missy.v2.BrandFactSource.newBuilder()
                        .setKind(com.toptomcruise.missy.v2.BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING)
                        .setDraftId("draft_fact")
                        .setQuote("原話第 $i 句")
                        .setStartMs(i * 10_000L),
                )
                .setRevision(1)
                .build()
        }
        api.seedDeal(api.serverDeals.getValue(dealA), facts = facts)
    }

    private fun seedTwoDeals() {
        seedDeal(dealA, "五店擴點", facts = listOf("五店：第一階段展店範圍"), todos = listOf("整理 POS 欄位對照表", "安排首週遠端協助匯入"))
        seedDeal(dealB, "品牌官網改版", facts = listOf("官網改版範圍：首頁＋商品頁", "會員系統：改版後一起接上"), todos = listOf("寄改版報價給林經理", "整理現有商品頁清單"))
    }

    private val SUGGESTED_A = draftLabel(
        "draft_a",
        dealA,
        "五店擴點",
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
        suggested = "門市導入",
    )

    private val UNASSIGNED_BRAND = draftLabel(
        "draft_u",
        "",
        "",
        DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        suggested = "通路聯名",
    )

    private fun seedDraft(
        draft: Draft,
        brandId: String = this.brandId,
        movedTodo: String? = null,
        movedFact: String? = null,
        suggested: String? = null,
    ) {
        val resolvedBrandId = draft.brandId.ifBlank { brandId }
        val enrichedBrand = draft.toBuilder()
            .setBrandId(resolvedBrandId)
            .setBrandDisplayName(
                draft.brandDisplayName.ifBlank {
                    if (resolvedBrandId == this.brandId) "晴禾選品" else "未命名品牌"
                },
            )
            .build()
        var enriched = if (suggested != null) enrichedBrand.toBuilder().setSuggestedDealShortName(suggested).build() else enrichedBrand
        if (movedTodo != null) {
            enriched = enriched.toBuilder()
                .addTodos(dealTodo("todo_moved_${draft.draftId}", draft.draftId, movedTodo))
                .build()
        }
        if (movedFact != null) {
            enriched = enriched.toBuilder()
                .addBrandFacts(dealFact("fact_moved_${draft.draftId}", brandId, movedFact, pendingId = "pending_${draft.draftId}"))
                .build()
        }
        vault.saveDraft(enriched)
        api.seedDraft(enriched)
    }

    private fun draftLabel(
        draftId: String,
        dealId: String,
        dealShortName: String,
        status: DraftAssignmentStatus,
        suggested: String = "",
        todos: List<String> = emptyList(),
        brandId: String = this.brandId,
        brandDisplayName: String = "晴禾選品",
    ) = dealLabelDraft(
        draftId = draftId,
        dealId = dealId,
        dealShortName = dealShortName,
        status = status,
        suggestedShortName = suggested,
        todoList = todos.mapIndexed { index, text -> dealTodo("todo_${draftId}_$index", draftId, text) },
        brandId = brandId,
        brandDisplayName = brandDisplayName,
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
}
