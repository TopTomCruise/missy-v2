package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.MorningBriefActionKind
import com.toptomcruise.missy.v2.MorningBriefItem
import com.toptomcruise.missy.v2.SuppressionReason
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
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.createDealTodo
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #431 首頁「今天先追」走真的資料層：Vault／MissyRepository／T1Presenter＋假雲端、假時鐘。
 * 驗收只看畫面、Vault 與雲端收到什麼。挑哪幾家與半夜整理在雲端測試。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeBriefJourneyTest {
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
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private lateinit var auth: AuthRepository

    private val caseTodo = todo("todo_case", "寄兩個同規模的案例給陳店長", dueDate = "2026-12-12")

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        api = FakeCloudApi()
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val deals = DealCoordinator(vault = vault, api = api, clock = clock, zone = { taipei })
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val temp = TestDatabaseDirs.newDir("home-brief-journey-")
        cleanup += { temp.deleteRecursively() }
        repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = FakeCloudApi(),
                uploader = SegmentUploader(FakeCloudApi()) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_a",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            cloudApi = api,
            deals = deals,
        )
        vault.saveDealSnapshot(dealSnapshot("a", "山霧美業", "會員系統"))
        vault.saveDealSnapshot(dealSnapshot("b", "晨光髮藝", "線上預約", caseTodo))
        vault.saveDealSnapshot(dealSnapshot("c", "小島餐飲", "POS 導入"))
        api.brief = brief(
            item("a", "山霧美業", "會員系統", "報價 12/19 寄出，6 天沒有新往來", "打給林經理，問報價看得怎麼樣"),
            item("b", "晨光髮藝", "線上預約", "「寄兩個同規模的案例給陳店長」逾期 2 天", "寄兩個同規模的案例給陳店長", caseTodo),
            item("c", "小島餐飲", "POS 導入", "談到議價，但沒有下一步", "約下週和老闆談價格與上線日"),
        )
        this.auth = auth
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
    fun 首頁最上面列出三家品牌商機與下一步_收合不超半螢幕且不露出理由() {
        show()
        awaitCard("brief_c")

        waitForText("今天先追")
        waitForText("3 家")
        waitForText("山霧美業・會員系統")
        waitForText("打給林經理，問報價看得怎麼樣")
        compose.onAllNodes(textContains("報價 12/19 寄出，6 天沒有新往來")).assertCountEquals(0)
        compose.onAllNodes(textContains("看這個商機")).assertCountEquals(0)
        assertEquals(
            "已收合",
            compose.onNodeWithTag("brief-card:brief_a").fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )
        val tops = listOf("brief_a", "brief_b", "brief_c").map {
            compose.onNodeWithTag("brief-card:$it").fetchSemanticsNode().positionInRoot.y
        }
        assertEquals("照雲端給的先後", tops.sorted(), tops)
        val firstTop = compose.onNodeWithTag("brief-card:brief_a").getUnclippedBoundsInRoot().top
        val lastBottom = compose.onNodeWithTag("brief-card:brief_c").getUnclippedBoundsInRoot().bottom
        val totalHeightDp = (lastBottom - firstTop).value
        assertTrue(
            "三張收合在 Pixel 7 100% 不超過半個螢幕 (457.5dp)，實測 ${totalHeightDp}dp",
            totalHeightDp <= 457.5f,
        )
    }

    private fun strangerMail() {
        api.brief = brief().toBuilder().addPendingMails(
            com.toptomcruise.missy.v2.PendingMailItem.newBuilder()
                .setMailId("pm_1")
                .setKind(com.toptomcruise.missy.v2.PendingMailKind.PENDING_MAIL_KIND_UNKNOWN)
                .setSenderName("陳店長")
                .setSenderEmail("chen@newshop.example")
                .setReceivedOn("2026-12-14")
                .setExcerpt("想詢問門市導入費用"),
        ).build()
    }

    @Test
    fun 待確認來信的日期寫成中文日期() {
        strangerMail()
        show()
        waitForText("陳店長")
        compose.onAllNodes(textContains("2026-12-14")).assertCountEquals(0)
        waitForText("12月14日")
    }

    @Test
    fun 待確認來信按不是客戶_送到雲端並收掉() {
        strangerMail()
        show()
        waitForText("陳店長")
        compose.onNodeWithTag("pending-mail-dismiss:pm_1").performScrollTo().performClick()
        awaitPresenter { api.pendingMailActions.size == 1 }
        assertEquals("pm_1", api.pendingMailActions.single().first)
        assertTrue(api.pendingMailActions.single().second.contains("NOT_CUSTOMER"))
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("pending-mail:pm_1")).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun 刪前提醒只有背景讀早報不算已看_畫面顯示後才ack() {
        api.brief = brief().toBuilder().setGmailExpiryNotice("Gmail 授權已過期，7 天後將自動刪除從信讀來的紀錄；重新連接即可保留。").build()
        runBlocking { repository.deals!!.brief.refresh() }
        assertEquals(0, api.gmailExpiryAcks)
        show()
        waitForText("Gmail 提醒")
        awaitPresenter { api.gmailExpiryAcks == 1 }
    }

    @Test
    fun 來信重點顯示Missy整理不加引號_客戶原話才加引號() {
        api.brief = brief().toBuilder()
            .addPendingMails(
                com.toptomcruise.missy.v2.PendingMailItem.newBuilder()
                    .setMailId("pm_sum")
                    .setKind(com.toptomcruise.missy.v2.PendingMailKind.PENDING_MAIL_KIND_UNKNOWN)
                    .setSenderName("林經理")
                    .setSenderEmail("lin@mist.example")
                    .setReceivedOn("2026-12-14")
                    .setExcerpt("詢問報價時間")
                    .setExcerptIsSummary(true),
            )
            .addPendingMails(
                com.toptomcruise.missy.v2.PendingMailItem.newBuilder()
                    .setMailId("pm_raw")
                    .setKind(com.toptomcruise.missy.v2.PendingMailKind.PENDING_MAIL_KIND_UNKNOWN)
                    .setSenderName("陳店長")
                    .setSenderEmail("chen@newshop.example")
                    .setReceivedOn("2026-12-14")
                    .setExcerpt("請問何時方便通話？")
                    .setExcerptIsSummary(false),
            )
            .build()
        show()
        waitForText("Missy 整理：詢問報價時間")
        waitForText("「請問何時方便通話？」")
        compose.onAllNodes(textContains("「詢問報價時間」")).assertCountEquals(0)
    }

    @Test
    fun 早報按新增品牌後_下一封歸到品牌馬上看到新品牌() {
        api.brief = brief().toBuilder()
            .addPendingMails(
                com.toptomcruise.missy.v2.PendingMailItem.newBuilder()
                    .setMailId("pm_1")
                    .setKind(com.toptomcruise.missy.v2.PendingMailKind.PENDING_MAIL_KIND_UNKNOWN)
                    .setSenderName("新店美學")
                    .setSenderEmail("new@shop.example")
                    .setReceivedOn("2026-12-14")
                    .setExcerpt("詢問導入")
                    .setExcerptIsSummary(true),
            )
            .addPendingMails(
                com.toptomcruise.missy.v2.PendingMailItem.newBuilder()
                    .setMailId("pm_2")
                    .setKind(com.toptomcruise.missy.v2.PendingMailKind.PENDING_MAIL_KIND_UNKNOWN)
                    .setSenderName("王小姐")
                    .setSenderEmail("wang@other.example")
                    .setReceivedOn("2026-12-14")
                    .setExcerpt("詢問合作")
                    .setExcerptIsSummary(true),
            )
            .build()
        show()
        waitForText("新店美學")
        compose.onNodeWithTag("pending-mail-create:pm_1").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasTestTag("pending-mail:pm_1")).fetchSemanticsNodes().isEmpty()
        }
        awaitPresenter { repository.knownBrands().any { it.name == "新店美學" } }
        compose.onNodeWithTag("pending-mail-pick:pm_2").performScrollTo().performClick()
        waitForText("新店美學")
    }

    @Test
    fun 只有一家就只列一家() {
        api.brief = brief(api.brief.getItems(0))
        show()
        awaitCard("brief_a")
        waitForText("1 家")
        compose.onAllNodes(hasTestTag("brief-card:brief_c")).assertCountEquals(0)
    }

    @Test
    fun 沒有要追的整段不出現() {
        api.brief = brief()
        show()
        waitForText("今天的草稿")
        awaitPresenter { api.brief.day == "2026-12-14" && vault.setting("morning_brief") != null }
        compose.waitForIdle()
        compose.onAllNodes(textContains("今天先追")).assertCountEquals(0)
    }

    @Test
    fun 右滑把建議下一步加入今天的待辦四秒後才送而且只送一次() {
        show()
        awaitCard("brief_a")
        compose.swipeCard(swipe("brief_a"), right = true)

        cardGone("brief_a")
        waitForText("已加入今天的待辦")
        send(after = 0)
        assertTrue("4 秒內不送", api.createdTodos.isEmpty())

        send()
        send()
        val request = api.createdTodos.single()
        assertEquals("brief-add:brief_a", request.mutation.clientMutationId)
        assertEquals("打給林經理，問報價看得怎麼樣", request.text)
        assertEquals("2026-12-14", request.dueDate)
        assertEquals("deal_a", request.mutation.entityId)
        cardGone("brief_a")
    }

    @Test
    fun 右滑後按復原什麼都不送卡回來() {
        show()
        awaitCard("brief_a")
        compose.swipeCard(swipe("brief_a"), right = true)
        cardGone("brief_a")

        undo()
        awaitCard("brief_a")
        send()
        assertTrue(api.createdTodos.isEmpty())
    }

    @Test
    fun 本來就是待辦的卡右滑是完成() {
        show()
        awaitCard("brief_b")
        compose.awaitCardAction(swipe("brief_b"), "完成", available = true)
        compose.swipeCard(swipe("brief_b"), right = true)

        cardGone("brief_b")
        send()
        awaitPresenter { vault.todo("todo_case")?.state == TodoState.TODO_STATE_DONE }
        assertTrue("不另外建一件", api.createdTodos.isEmpty())
        assertTrue(api.briefActions.isEmpty())
    }

    @Test
    fun 左滑明天再提不改待辦期限() {
        show()
        awaitCard("brief_b")
        compose.awaitCardAction(swipe("brief_b"), "明天再提", available = true)
        compose.swipeCard(swipe("brief_b"), right = false)

        cardGone("brief_b")
        waitForText("明天早上再提")
        assertNotListedAsDue("todo_case")
        send()
        cardGone("brief_b")
        assertEquals(MorningBriefActionKind.MORNING_BRIEF_ACTION_KIND_SNOOZE, api.briefActions.single().kind)
        assertEquals("2026-12-12", vault.todo("todo_case")?.due?.dueDate)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_case")?.state)
        assertTrue(api.sentMutations.isEmpty())
    }

    @Test
    fun 左滑後按復原卡回來也不送() {
        show()
        awaitCard("brief_a")
        compose.swipeCard(swipe("brief_a"), right = false)
        cardGone("brief_a")

        undo()
        awaitCard("brief_a")
        send()
        assertTrue(api.briefActions.isEmpty())
    }

    @Test
    fun 滑一半放手什麼都不做() {
        show()
        awaitCard("brief_a")
        compose.onNodeWithTag(swipe("brief_a")).performScrollTo().performTouchInput {
            down(center)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width * 0.025f, 0f), delayMillis = 60) }
            up()
        }
        compose.waitForIdle()
        send()

        awaitCard("brief_a")
        assertTrue(api.createdTodos.isEmpty())
        assertTrue(api.briefActions.isEmpty())
    }

    @Test
    fun 移除可以選以後別推這類() {
        show()
        awaitCard("brief_a")
        remove("brief_a")

        cardGone("brief_a")
        waitForText("移除了")
        compose.onNode(textContains("以後別推這類") and hasClickAction()).performClick()
        send()
        val action = api.briefActions.single()
        assertEquals(MorningBriefActionKind.MORNING_BRIEF_ACTION_KIND_REMOVE, action.kind)
        assertEquals(SuppressionReason.SUPPRESSION_REASON_DONT_SUGGEST_THIS_KIND, action.removalReason)
        assertEquals("brief_a", action.mutation.entityId)
    }

    @Test
    fun 移除不選原因也可以而且能復原() {
        show()
        awaitCard("brief_a")
        remove("brief_a")
        cardGone("brief_a")

        undo()
        awaitCard("brief_a")
        send()
        assertTrue(api.briefActions.isEmpty())

        remove("brief_a")
        cardGone("brief_a")
        send()
        assertEquals(SuppressionReason.SUPPRESSION_REASON_UNSPECIFIED, api.briefActions.single().removalReason)
    }

    @Test
    fun 移除本來是待辦的卡走待辦的移除() {
        show()
        awaitCard("brief_b")
        remove("brief_b")
        cardGone("brief_b")
        send()
        awaitPresenter { vault.todo("todo_case")?.state == TodoState.TODO_STATE_DISMISSED }
        assertTrue(api.briefActions.isEmpty())
    }

    @Test
    fun 同一件待辦只在今天先追出現一次() {
        show()
        awaitCard("brief_b")
        assertNotListedAsDue("todo_case")
    }

    @Test
    fun 整理好之後那件事做完打開首頁不再顯示() {
        show()
        awaitCard("brief_b")
        vault.saveTodo(caseTodo.toBuilder().setState(TodoState.TODO_STATE_DONE).setRevision(2).build())
        cardGone("brief_b")
        awaitCard("brief_a")
    }

    @Test
    fun 斷網顯示今天取回的那一份滑了不送() {
        show()
        awaitCard("brief_a")
        network.setOnline(false)
        compose.awaitCardAction(swipe("brief_a"), "加入待辦", available = false)
        compose.assertCardActionUnavailable(swipe("brief_a"), "明天再提")
        compose.assertCardActionUnavailable(swipe("brief_a"), "移除")
        compose.longPressCard(swipe("brief_a"))
        compose.onNodeWithTag("card-menu-item:移除").assertIsNotEnabled()
        compose.dismissCardMenu()

        compose.swipeCard(swipe("brief_a"), right = true)
        send()
        awaitCard("brief_a")
        assertTrue(api.createdTodos.isEmpty())
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun 隔天沒有新的整理不拿昨天的充當今天的() {
        show()
        awaitCard("brief_a")
        network.setOnline(false)
        clock.now += 24 * 60 * 60_000L
        presenter.refreshHome()

        cardGone("brief_a")
        compose.onAllNodes(textContains("今天先追")).assertCountEquals(0)
    }

    @Test
    fun 點卡片原地展開看完整下一步理由與看這個商機_再點收回() {
        val longNextStep = "打給林經理確認報價單有沒有收到，順便問下週二方便約主管一起看導入時程嗎"
        api.brief = brief(
            item("a", "山霧美業", "會員系統", "報價 12/19 寄出，6 天沒有新往來", longNextStep),
            api.brief.getItems(1),
            api.brief.getItems(2),
        )
        show()
        awaitCard("brief_a")
        assertCardState("brief_a", "已收合")

        compose.onNodeWithTag("brief-card:brief_a").performScrollTo().performClick()
        compose.waitUntil(5_000) { cardState("brief_a") == "已展開" }
        waitForText("報價 12/19 寄出，6 天沒有新往來")
        compose.onNodeWithTag("brief-open-deal:brief_a").performScrollTo().assertIsDisplayed()
        assertEquals(
            "完整下一步只出現一次，不重複",
            1,
            compose.onNodeWithTag("brief-card:brief_a").fetchSemanticsNode().config
                .getOrNull(SemanticsProperties.Text).orEmpty()
                .count { it.text.replace('\u00A0', ' ').replace("\u2060", "") == longNextStep },
        )
        assertCardState("brief_b", "已收合")
        assertEquals(null, presenter.ui.value.dealPage)
        assertTrue(api.createdTodos.isEmpty())
        assertTrue(api.briefActions.isEmpty())

        compose.onNodeWithTag("brief-card:brief_a").performScrollTo().performClick()
        compose.waitUntil(5_000) {
            cardState("brief_a") == "已收合" &&
                compose.onAllNodes(textContains("報價 12/19 寄出，6 天沒有新往來")).fetchSemanticsNodes().isEmpty() &&
                compose.onAllNodes(hasTestTag("brief-open-deal:brief_a")).fetchSemanticsNodes().isEmpty()
        }
        assertEquals(null, presenter.ui.value.dealPage)
        assertTrue(api.createdTodos.isEmpty())
        assertTrue(api.briefActions.isEmpty())
    }

    @Test
    fun 展開狀態下仍可左右滑復原與長按移除() {
        show()
        awaitCard("brief_a")

        compose.onNodeWithTag("brief-card:brief_a").performScrollTo().performClick()
        compose.waitUntil(5_000) { cardState("brief_a") == "已展開" }
        compose.onNodeWithTag(swipe("brief_a")).performScrollTo().performTouchInput {
            down(center)
            repeat(10) { moveBy(androidx.compose.ui.geometry.Offset(width * 0.025f, 0f), delayMillis = 60) }
            up()
        }
        compose.waitForIdle()
        assertCardState("brief_a", "已展開")
        assertTrue(api.createdTodos.isEmpty())
        assertTrue(api.briefActions.isEmpty())

        compose.swipeCard(swipe("brief_a"), right = true)
        cardGone("brief_a")
        waitForText("已加入今天的待辦")
        undo()
        awaitCard("brief_a")

        compose.onNodeWithTag("brief-card:brief_a").performScrollTo().performClick()
        compose.waitUntil(5_000) { cardState("brief_a") == "已展開" }
        compose.swipeCard(swipe("brief_a"), right = false)
        cardGone("brief_a")
        waitForText("明天早上再提")
        undo()
        awaitCard("brief_a")

        compose.onNodeWithTag("brief-card:brief_b").performScrollTo().performClick()
        compose.waitUntil(5_000) { cardState("brief_b") == "已展開" }
        remove("brief_b")
        cardGone("brief_b")
        send()
        awaitPresenter { vault.todo("todo_case")?.state == TodoState.TODO_STATE_DISMISSED }
    }

    @Test
    fun 點看這個商機打開那個商機_返回首頁保留展開狀態() {
        show()
        awaitCard("brief_c")
        compose.onNodeWithTag("brief-card:brief_c").performScrollTo().performClick()
        compose.waitUntil(5_000) { cardState("brief_c") == "已展開" }
        assertEquals(null, presenter.ui.value.dealPage)

        compose.onNodeWithTag("brief-open-deal:brief_c").performScrollTo().performClick()
        awaitPresenter { presenter.ui.value.dealPage?.dealId == "deal_c" }

        presenter.goBack()
        awaitCard("brief_c")
        assertCardState("brief_c", "已展開")
        assertCardState("brief_a", "已收合")
    }

    @Test
    fun 送出失敗卡回來給重試() {
        api.briefActionFailure = ApiException("upstream_unavailable", 502, "雲端忙線")
        show()
        awaitCard("brief_a")
        compose.swipeCard(swipe("brief_a"), right = false)
        cardGone("brief_a")
        send()
        awaitCard("brief_a")
        assertCardState("brief_a", "已收合")

        api.briefActionFailure = null
        compose.waitUntilAtLeastOneExists(hasContentDescription("重試"), 5_000)
        compose.onNode(hasContentDescription("重試")).performScrollTo().assertIsDisplayed().performClick()
        cardGone("brief_a")
        assertEquals("同一筆重送", 1, api.briefActions.map { it.mutation.clientMutationId }.distinct().size)
    }

    @Test
    fun 整理之後標成私人通話先收起整段() {
        seedDraft("draft_private")
        show()
        awaitCard("brief_a")

        repository.markPrivateCall("draft_private")

        cardGone("brief_a")
        compose.onAllNodes(textContains("今天先追")).assertCountEquals(0)
    }

    @Test
    fun 在商機頁加好下一步回到首頁那張不再顯示() {
        show()
        awaitCard("brief_c")
        // 雲端看到那一案有了待辦，就不再回這一張（cloud/test/morning-brief.test.ts「那一案多了待辦」）。
        api.brief = brief(api.brief.getItems(0), api.brief.getItems(1))
        runBlocking { repository.createDealTodo("deal_c", "約老闆週五談價格", "2026-12-18", "cm_deal_page") }
        presenter.refreshHome()

        cardGone("brief_c")
        awaitCard("brief_a")
    }

    @Test
    fun 商機改成未成交回到首頁那張不再顯示() {
        show()
        awaitCard("brief_c")
        api.brief = brief(api.brief.getItems(0), api.brief.getItems(1))
        val deal = requireNotNull(vault.deal("deal_c"))
        vault.saveDeal(deal.toBuilder().setStage(com.toptomcruise.missy.v2.DealStage.DEAL_STAGE_LOST).setRevision(2).build())
        presenter.refreshHome()

        cardGone("brief_c")
        awaitCard("brief_a")
    }

    @Test
    fun 寫了往來紀錄回到首頁那張不再顯示() {
        show()
        awaitCard("brief_c")
        api.brief = brief(api.brief.getItems(0), api.brief.getItems(1))
        val deal = requireNotNull(vault.deal("deal_c"))
        vault.saveDeal(deal.toBuilder().setNotesRevision(1).setLastNoteOn("2026-12-14").build())

        cardGone("brief_c")
        awaitCard("brief_a")
    }

    @Test
    fun 改了預期成交日而雲端說還要追那張會回來() {
        show()
        awaitCard("brief_c")
        val before = api.briefReads
        val snapshot = requireNotNull(vault.dealSnapshot("deal_c"))
        vault.saveDealSnapshot(
            snapshot.toBuilder()
                .setExpectedClose(com.toptomcruise.missy.v2.ExpectedClose.newBuilder().setDate("2027-01-31").setRevision(1))
                .build(),
        )

        awaitPresenter { api.briefReads > before }
        awaitCard("brief_c")
    }

    // ---------------------------------------------------------------- 旅程駕駛

    private fun swipe(itemId: String) = "brief-swipe:$itemId"

    private fun remove(itemId: String) {
        compose.longPressCard(swipe(itemId))
        compose.clickCardMenuItem("移除")
    }

    private fun undo() {
        compose.waitUntilAtLeastOneExists(textContains("復原") and hasClickAction(), 5_000)
        compose.onNode(textContains("復原") and hasClickAction()).performClick()
    }

    /** 過了復原窗再送；[after] 為 0＝窗還沒過。 */
    private fun send(after: Long = 4_000) {
        compose.waitForIdle()
        clock.now += after
        runBlocking { repository.flushOnlineActions() }
        compose.waitForIdle()
    }

    private fun assertNotListedAsDue(todoId: String) {
        compose.onAllNodes(hasTestTag("home-due:$todoId")).assertCountEquals(0)
        assertTrue(presenter.ui.value.home.dueTodos.none { it.todoId == todoId })
    }

    private fun show() {
        // 簡報器一建起來首頁就開始讀雲端：放到這裡，測試先擺好雲端那一份。
        presenter = T1Presenter(repository, auth, context, scope)
        compose.setContent {
            MissyTheme {
                T1App(presenter, onOpenSettings = {})
            }
        }
        compose.waitForIdle()
    }

    private fun cardState(itemId: String): String? =
        compose.onAllNodes(hasTestTag("brief-card:$itemId")).fetchSemanticsNodes().firstOrNull()
            ?.config?.getOrNull(SemanticsProperties.StateDescription)

    private fun assertCardState(itemId: String, expected: String) {
        assertEquals(expected, cardState(itemId))
    }

    private fun awaitCard(itemId: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag("brief-card:$itemId"), 10_000)
    }

    private fun cardGone(itemId: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodes(hasTestTag("brief-card:$itemId")).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(textContains(text), 10_000)
    }

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private fun brief(vararg items: MorningBriefItem): MorningBrief = MorningBrief.newBuilder()
        .setWorkspaceId("ws_a")
        .setDay("2026-12-14")
        .addAllItems(items.toList())
        .build()

    private fun item(
        key: String,
        brandName: String,
        dealName: String,
        reason: String,
        nextStep: String,
        todo: TodoCard? = null,
    ): MorningBriefItem = MorningBriefItem.newBuilder()
        .setItemId("brief_$key")
        .setDealId("deal_$key")
        .setBrandId("brand_$key")
        .setBrandName(brandName)
        .setDealName(dealName)
        .setReason(reason)
        .setNextStep(nextStep)
        .apply { todo?.let { setTodo(it) } }
        .build()

    private fun dealSnapshot(
        key: String,
        brandName: String,
        dealName: String,
        vararg todos: TodoCard,
    ): com.toptomcruise.missy.v2.DealSnapshot =
        com.toptomcruise.missy.v2.DealSnapshot.newBuilder()
            .setWorkspaceId("ws_a")
            .setDeal(
                com.toptomcruise.missy.v2.Deal.newBuilder()
                    .setWorkspaceId("ws_a")
                    .setDealId("deal_$key")
                    .setBrandId("brand_$key")
                    .setShortName(dealName)
                    .setRevision(1),
            )
            .addAllTodos(todos.toList())
            .build()
            .also {
                vault.saveDeal(it.deal)
                vault.upsertBrandCache(
                    com.toptomcruise.missy.v2.Brand.newBuilder()
                        .setWorkspaceId("ws_a")
                        .setBrandId("brand_$key")
                        .setDisplayName(brandName)
                        .build(),
                )
            }

    private fun todo(todoId: String, text: String, dueDate: String): TodoCard = todoCard {
        this.workspaceId = "ws_a"
        this.todoId = todoId
        this.dealId = "deal_b"
        this.text = text
        state = TodoState.TODO_STATE_ADDED
        revision = 1
        due = todoDue {
            state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            this.dueDate = dueDate
        }
    }

    private fun seedDraft(draftId: String) {
        val now = clock.nowMs()
        vault.saveSession(
            Recording_session(
                recording_id = "rec_$draftId",
                workspace_id = "ws_a",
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
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_a")
                .setDraftId(draftId)
                .setRecordingId("rec_$draftId")
                .setRevision(1)
                .build(),
        )
    }

    private class FakeSession : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", "ws_a")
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
