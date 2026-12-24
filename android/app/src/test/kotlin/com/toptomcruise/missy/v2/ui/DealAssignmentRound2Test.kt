package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * PR #79 第二輪審查回歸測試（由 ZzReview79ProbeTest 改寫成行為命名）：
 * 右滑排除區、品牌頁待查最新事實、短名稱 24 字上限與輸入錯誤样式。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealAssignmentRound2Test {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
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

    @Test
    fun 在開新案短名稱輸入框右滑_不觸發卡片右滑確認() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.openNewDealPanel()
        waitForTag("deal-new-input")
        compose.onNode(hasSetText()).performTextReplacement("通路聯名")
        compose.waitForIdle()

        compose.onNode(hasSetText()).performTouchInput { swipeRight() }
        settleUi()

        val saved = vault.draft("draft_a")
        assertEquals(
            "在新增商機輸入框右滑後 status=${saved.assignmentStatus} deal=${saved.dealShortName} 佇列=${vault.legacyWrites().size} notice=${presenter.ui.value.notice?.message}",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            saved.assignmentStatus,
        )
        assertNothingSent("draft_a", "在新增商機輸入框右滑")
    }

    @Test
    fun 在改選目標案子列右滑_不觸發卡片右滑確認() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        clickTag("deal-change")
        waitForTag("deal-action:PICK:$dealB")

        compose.onNodeWithTag("deal-action:PICK:$dealB").performTouchInput { swipeRight() }
        settleUi()

        val saved = vault.draft("draft_a")
        assertEquals(
            "在改選列右滑後 status=${saved.assignmentStatus} deal=${saved.dealShortName} notice=${presenter.ui.value.notice?.message}",
            DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
            saved.assignmentStatus,
        )
        assertNothingSent("draft_a", "在改選列右滑")
    }

    @Test
    fun 手機答完待查後_品牌頁顯示剛答的最新事實() {
        seedTwoDeals()
        val pending = PendingQuestion.newBuilder()
            .setWorkspaceId("ws_test")
            .setPendingId("p_budget")
            .setDraftId("draft_a")
            .setReason("沒有提到預算由誰核准")
            .setStatus(PendingStatus.PENDING_STATUS_OPEN)
            .setRevision(1)
            .build()
        val draft = draftLabel(
            "draft_a", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
        ).toBuilder().addPending(pending).build()
        seedDraft(draft)
        show()
        openDraft("draft_a")

        val answer = "預算三百萬由總部核准"
        assertNotNull(editor.answerPending("p_budget", PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, answer))
        flushDeals()
        assertTrue("待查回覆要已送達：${vault.legacyWrites()}", vault.legacyWrites().isEmpty())

        val server = api.serverDrafts["draft_a"]!!
        api.serverDrafts["draft_a"] = server.toBuilder()
            .setPending(0, pending.toBuilder().setStatus(PendingStatus.PENDING_STATUS_ANSWERED).setRevision(2))
            .addBrandFacts(dealFact("fact_budget", brandId, answer, pendingId = "p_budget"))
            .build()
        assertTrue(api.snapshot(dealA).factsList.any { it.text == answer })

        presenter.openBrand(brandId)
        awaitPresenter { vault.dealSnapshot(dealA)?.factsList?.any { it.text == answer } == true }
        openDealFromBrand(dealA)
        val shown = normalizedTexts("missy-screen:Deal")
        val projected = DealProjection.brandPage(vault, brandId, clock.nowMs(), taipei)
            .deals.first { it.dealId == dealA }.facts
        assertTrue(
            "雲端快照已含〈$answer〉，品牌頁卻看不到。投影 facts=$projected 畫面=${shown.replace("\n", "｜")}",
            shown.contains(answer),
        )
    }

    /** 票 #367：事實在商機頁，品牌頁只列名稱與下一步。 */
    private fun openDealFromBrand(dealId: String) {
        waitForTag("deal-open-card:$dealId")
        clickTag("deal-open-card:$dealId")
        waitForTag("missy-screen:Deal")
        compose.waitForDealLoaded()
        settleUi()
    }

    @Test
    fun 手機重答待查後_品牌頁顯示新答案且不顯示舊答案() {
        seedTwoDeals()
        val pending = PendingQuestion.newBuilder()
            .setWorkspaceId("ws_test")
            .setPendingId("p_budget")
            .setDraftId("draft_a")
            .setReason("沒有提到預算由誰核准")
            .setStatus(PendingStatus.PENDING_STATUS_ANSWERED)
            .setRevision(1)
            .build()
        val old = "預算兩百萬"
        val draft = draftLabel(
            "draft_a", dealA, "五店擴點", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
        ).toBuilder().addPending(pending)
            .addBrandFacts(dealFact("fact_budget", brandId, old, pendingId = "p_budget"))
            .build()
        seedDraft(draft)
        show()
        openDraft("draft_a")

        val answer = "預算三百萬"
        assertNotNull(editor.answerPending("p_budget", PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, answer))
        flushDeals()
        assertTrue("待查回覆要已送達：${vault.legacyWrites()}", vault.legacyWrites().isEmpty())
        val server = api.serverDrafts["draft_a"]!!
        api.serverDrafts["draft_a"] = server.toBuilder()
            .setBrandFacts(0, dealFact("fact_budget", brandId, answer, pendingId = "p_budget"))
            .build()

        presenter.openBrand(brandId)
        awaitPresenter { vault.dealSnapshot(dealA)?.factsList?.any { it.text == answer } == true }
        openDealFromBrand(dealA)
        val shown = normalizedTexts("missy-screen:Deal")
        assertTrue(
            "雲端快照已是〈$answer〉，品牌頁畫面=${shown.replace("\n", "｜")}",
            shown.contains(answer) && !shown.contains(old),
        )
    }

    @Test
    fun 短名稱超過24字時_建立新案按鈕不可按且輸入框顯示錯誤() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.openNewDealPanel()
        waitForTag("deal-new-input")
        val name = "晴禾選品二零二七年全台門市導入與會員系統整合第二期"
        assertEquals(25, name.codePointCount(0, name.length))
        compose.onNode(hasSetText()).performTextReplacement(name)
        compose.waitForIdle()
        val button = compose.onNodeWithTag("deal-action:NEW:draft_a").fetchSemanticsNode()
        assertTrue(
            "25 字短名稱時建立商機按鈕仍可按",
            button.config.contains(SemanticsProperties.Disabled),
        )
        val input = compose.onNode(hasSetText()).fetchSemanticsNode()
        assertTrue(
            "超過 24 字時輸入框應顯示錯誤狀態（紅框／無障礙錯誤）",
            input.config.contains(SemanticsProperties.Error),
        )
        clickTag("deal-action:NEW:draft_a")
        settleUi()
        assertNothingSent("draft_a", "25 字按不下去")
    }

    @Test
    fun 猜到品牌和案子時_改選列出所有品牌的案子且猜到的品牌排第一組() {
        seedDeal("deal_other", "週年活動", brandId = "brand_hongyu", brandDisplayName = "泓宇科技")
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        clickTag("deal-change")
        waitForTag("deal-pick-row:deal_other")
        fun top(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y
        assertTrue("猜到的品牌排第一組", top("deal-pick-group:$brandId") < top("deal-pick-group:brand_hongyu"))

        compose.onNodeWithTag("deal-pick-row:deal_other").performScrollTo().performClick()
        compose.waitForIdle()
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        awaitPresenter { vault.draft("draft_a").dealId == "deal_other" }
        assertEquals("品牌跟著換", "brand_hongyu", vault.draft("draft_a").brandId)
    }

    @Test
    fun 改選面板裡點原本猜的那一案等於確認() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        clickTag("deal-change")
        clickTag("deal-action:PICK:$dealA")
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        awaitPresenter {
            vault.draft("draft_a").assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }
        assertEquals(dealA, vault.draft("draft_a").dealId)
    }

    @Test
    fun 只選了品牌沒選案子時_草稿看得到品牌名且不寫第一次看到() {
        seedTwoDeals()
        seedDraft(draftLabel("draft_a", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED))
        show()
        openDraft("draft_a")
        waitForTag("deal-unassigned")
        val card = hasAnyAncestor(hasTestTag("deal-unassigned"))
        compose.onNode(shows("晴禾選品") and card, useUnmergedTree = true).assertExists("卡上要看得到歸到哪一家")
        compose.onNode(shows("第一次看到這個品牌"), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun 改選到還沒有會議的品牌時_草稿馬上顯示選的那一家而不是原本猜的() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        vault.replaceBrandCache(
            listOf(com.toptomcruise.missy.v2.Brand.newBuilder().setBrandId("brand_new").setDisplayName("新光茶飲").build()),
        )
        show()
        openDraft("draft_a")
        clickTag("deal-change")
        waitForTag("brand-pick-brand:brand_new")
        compose.onNodeWithTag("brand-pick-brand:brand_new").performScrollTo().performClick()
        waitForTag("deal-unassigned")

        val card = normalizedTexts("deal-unassigned")
        assertTrue("卡上要寫剛選的品牌，實際：$card", card.contains("新光茶飲"))
        assertTrue("不能還寫原本猜的品牌，實際：$card", !card.contains("晴禾選品"))
    }

    @Test
    fun 品牌還沒認出來時_照舊說第一次看到() {
        seedTwoDeals()
        seedDraft(
            draftLabel("draft_a", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED, brandId = "", brandDisplayName = ""),
            brandId = "brand_unknown",
        )
        show()
        openDraft("draft_a")
        waitForTag("deal-unassigned")
        compose.onNode(shows("第一次看到這個品牌"), useUnmergedTree = true).assertExists()
    }

    @Test
    fun 短名稱剛好24字時_建立新案可按並成功排入佇列() {
        seedTwoDeals()
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        compose.openNewDealPanel()
        waitForTag("deal-new-input")
        val name24 = "晴禾選品二零二七年全台門市導入與會員系統整合第二"
        assertEquals(24, name24.codePointCount(0, name24.length))
        compose.onNode(hasSetText()).performTextReplacement(name24)
        compose.waitForIdle()
        val button = compose.onNodeWithTag("deal-action:NEW:draft_a").fetchSemanticsNode()
        assertTrue(
            "24 字短名稱時建立商機按鈕應可按",
            !button.config.contains(SemanticsProperties.Disabled),
        )
        val input = compose.onNode(hasSetText()).fetchSemanticsNode()
        assertTrue(
            "24 字短名稱不應標成錯誤狀態",
            !input.config.contains(SemanticsProperties.Error),
        )
        clickTag("deal-action:NEW:draft_a")
        awaitPresenter { presenter.ui.value.draft?.deal?.shortName == name24 }
        // 票 #111：建立新案是連網送出，按下只改記憶體，不寫佇列也不先改本機。
        assertTrue("連網送出不進佇列", vault.legacyWrites().isEmpty())
        assertEquals(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED, vault.draft("draft_a").assignmentStatus)
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        awaitPresenter {
            vault.draft("draft_a").assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
        }
        val created = api.serverDeals.values.single { it.shortName == name24 }
        assertEquals(created.dealId, vault.draft("draft_a").dealId)
    }

    @Test
    fun 案子很多時_手指落在案子列上往上滑_選案面板要能捲動() {
        for (i in 1..30) seedDeal("deal_$i", "商機編號$i")
        seedDraft(draftLabel("draft_a", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED))
        show()
        openDraft("draft_a")
        clickTag("deal-pick")
        settleUi()
        val rows = compose.onAllNodes(
            SemanticsMatcher("商機列") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.let { tag -> tag.startsWith("deal-pick-row:") || tag.startsWith("deal-action:PICK:") } == true
            },
        )
        val all = rows.fetchSemanticsNodes()
        assertTrue("要有商機列：${all.size}", all.size >= 10)
        val body = compose.onNode(
            SemanticsMatcher("面板內容捲動區") { n ->
                // 票 #94：案子列改成依品牌分組（組是案子列的父層），往下找一層以上都算。
                n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null &&
                    collectTags(n).any { tag -> tag.startsWith("deal-pick-row:") || tag.startsWith("deal-action:PICK:") }
            },
        ).fetchSemanticsNode()
        val range = body.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("面板要長到需要捲動：max=${range.maxValue()}", range.maxValue() > 0f)
        assertEquals(0f, range.value(), 0.5f)
        val tag = all[3].config[SemanticsProperties.TestTag]
        compose.onNodeWithTag(tag).performTouchInput {
            down(center)
            repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, -20f)) }
            up()
        }
        settleUi()
        assertNothingSent(
            "draft_a",
            "在商機列上往上滑",
            card = DealAssignmentStateUi.UNASSIGNED,
            saved = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
        )
        assertTrue(
            "手指落在商機列上往上滑，面板沒有捲動：scroll=${range.value()} / max=${range.maxValue()}",
            range.value() > 0f,
        )
    }

    @Test
    fun 改選面板_手指落在案子列上往上滑_面板要能捲動() {
        seedDeal(dealA, "五店擴點")
        for (i in 1..12) seedDeal("deal_$i", "商機編號$i")
        seedDraft(SUGGESTED_A)
        show()
        openDraft("draft_a")
        clickTag("deal-change")
        settleUi()
        val page = compose.onNode(
            SemanticsMatcher("改選面板捲動區") { n ->
                n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null &&
                    collectTags(n).any { tag -> tag.startsWith("deal-action:PICK:") }
            },
        ).fetchSemanticsNode()
        val range = page.config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("面板要長到需要捲動：max=${range.maxValue()}", range.maxValue() > 0f)
        assertEquals(0f, range.value(), 0.5f)
        val tag = collectTags(page).first { it.startsWith("deal-action:PICK:") }
        compose.onNodeWithTag(tag).performTouchInput {
            down(center)
            repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(0f, -20f)) }
            up()
        }
        settleUi()
        assertNothingSent("draft_a", "在改選列上往上滑")
        assertTrue(
            "手指落在改選列上往上滑，面板沒有捲動：scroll=${range.value()} / max=${range.maxValue()}",
            range.value() > 0f,
        )
    }

    /**
     * 「不該送出」要看得出來：佇列在 4 秒窗內本來就是空的，光看舊庫看不出誤收。
     * 先看畫面與資料層有沒有收下這一筆，再跨過 4 秒窗 flush，確認雲端一次都沒被呼叫。
     */
    private fun assertNothingSent(
        draftId: String,
        label: String,
        card: DealAssignmentStateUi = DealAssignmentStateUi.SUGGESTED,
        saved: DraftAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED,
    ) {
        assertNull("$label：資料層不該收下這一筆", deals.onlineAssignment(draftId))
        assertEquals("$label：卡片要停在原本那一張", card, presenter.ui.value.draft?.deal?.status)
        assertTrue("$label：沒有進佇列 ${vault.legacyWrites()}", vault.legacyWrites().isEmpty())
        clock.now += 4_000
        runBlocking { repository.flushOnlineAssignments() }
        assertTrue("$label：雲端零呼叫（${api.assignCalls.size}）", api.assignCalls.isEmpty())
        assertEquals("$label：本機也沒變", saved, vault.draft(draftId).assignmentStatus)
    }

    private fun collectTags(node: SemanticsNode): List<String> = buildList {
        node.config.getOrNull(SemanticsProperties.TestTag)?.let { add(it) }
        node.children.forEach { addAll(collectTags(it)) }
    }

    // ---------------------------------------------------------------- 旅程駕駛

    private fun buildRepository(
        vault: Vault,
        api: DealFakeCloud,
        deals: DealCoordinator,
        notices: MutableSharedFlow<String>,
        workspaceId: String,
    ): MissyRepository {
        val temp = TestDatabaseDirs.newDir("deal-r2-")
        cleanup += { temp.deleteRecursively() }
        return MissyRepository(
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
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = com.toptomcruise.missy.v2.data.recording.RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
    }

    private fun show() {
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
    }

    private fun openDraft(draftId: String) {
        presenter.openDraftById(draftId, DraftTab.Summary)
        awaitPresenter { presenter.ui.value.draft?.draftId == draftId }
        compose.waitForIdle()
    }

    private fun flushDeals() {
        clock.now += 4_000
        runBlocking { sender.drain() }
    }

    private fun clickTag(tag: String) {
        compose.waitUntilAtLeastOneExists(tagMatcher(tag), 10_000)
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun waitForTag(tag: String) {
        compose.waitUntilAtLeastOneExists(tagMatcher(tag), 10_000)
    }

    /** 畫面文字為了不留孤字塞了不換行字元，比對前先拿掉。 */
    private fun shows(part: String): SemanticsMatcher =
        SemanticsMatcher("畫面文字含 $part") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                .any { it.text.replace("\u2060", "").replace("\u00A0", " ").contains(part) }
        }

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun hasSetText(): SemanticsMatcher =
        SemanticsMatcher("可以輸入") { it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.SetText) != null }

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

    private fun settleUi() {
        repeat(30) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            Thread.sleep(20)
        }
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
        override fun session() = current
        override fun deviceId() = "dev_test"
        override fun save(session: SessionPair) { current = session }
        override fun clear() { current = null }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = true
    }
}
