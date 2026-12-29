package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSource
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.laterUntilOrNull
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #58 畫面那一半：案情卡的已確認與客戶希望（S9）走真的資料層與畫面。
 * 雲端用 [DealFakeCloud] 替身；時鐘、時區固定在台北，才能驗「明天 09:00」的絕對時間。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class FactCardUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()) // 12月14日 08:00 台北
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork()
    private val cleanup = mutableListOf<() -> Unit>()
    private var idCounter = 0

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    private val brandId = "brand_qinghe"
    private val brandName = "晴禾選品"
    private val dealId = "deal_wudian"
    private val confirmedId = "bfact_confirmed"
    private val hopeId = "bfact_hope"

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
            scheduleFlush = {},
            ids = ClientIds { "cm_fact_${++idCounter}" },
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
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
            onDealReceipt = { mutation, result -> deals.applyReceipt(mutation, result) },
            onDealConflict = { mutation, result -> deals.onConflict(mutation, result) },
            onDealRejected = { mutation, revision -> deals.onRejected(mutation, revision) },
        )
        val temp = TestDatabaseDirs.newDir("fact-card-ui-")
        cleanup += { temp.deleteRecursively() }
        auth = AuthRepository(
            api = FakeCloudApi(),
            session = FakeSession(SessionPair("tok", "ws_test")),
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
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
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(temp, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
        presenter = T1Presenter(repository, auth, context, scope, clock = clock)
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    // ---------------------------------------------------------------- 1. 兩種狀態一眼分得出來

    @Test
    fun 已確認與客戶希望用標籤圖示和原句來源區分() {
        seedFacts(
            listOf(
                confirmedFact(confirmedId, "五店：第一階段展店範圍"),
                hopeFact(hopeId, "五店同月上線", quote = "希望五店同月上線", startMs = 12_000),
            ),
        )
        show()
        openDeal()

        waitForTag("fact-confirmed:$confirmedId")
        waitForTag("fact-hope:$hopeId")

        val confirmedTexts = textsUnder("fact-card:$confirmedId")
        assertTrue("已確認卡要有「已確認」字樣：$confirmedTexts", confirmedTexts.contains("已確認"))
        assertTrue("已確認卡要顯示事實內容：$confirmedTexts", confirmedTexts.contains("五店：第一階段展店範圍"))
        assertTrue("已確認卡不能出現「客戶在意的事」：$confirmedTexts", "客戶在意的事" !in confirmedTexts)

        // 票 #538：原話與出處預設收起，點開才看得到。
        val collapsedHopeTexts = textsUnder("fact-card:$hopeId")
        assertTrue("希望卡要有「客戶在意的事」字樣：$collapsedHopeTexts", collapsedHopeTexts.contains("客戶在意的事"))
        assertTrue("希望卡要顯示事實內容：$collapsedHopeTexts", collapsedHopeTexts.contains("五店同月上線"))
        assertFalse("收合時不攤開原句：$collapsedHopeTexts", collapsedHopeTexts.contains("「希望五店同月上線」"))
        clickTag("fact-toggle:$hopeId")
        val hopeTexts = textsUnder("fact-card:$hopeId")
        assertTrue("展開後要有客戶原句前後加「」：$hopeTexts", hopeTexts.contains("「希望五店同月上線」"))
        assertTrue("展開後旁邊要有來源 chip：$hopeTexts", hopeTexts.contains("會議 00:12"))
        assertTrue("希望卡不能只剩「已確認」字樣：$hopeTexts", "已確認" !in hopeTexts)

        assertTrue(
            "已確認與客戶希望要用不同圖示（不只看顏色）",
            existsTag("fact-icon-confirmed:$confirmedId", unmerged = true) &&
                existsTag("fact-icon-hope:$hopeId", unmerged = true),
        )
        assertTrue(
            "希望卡要能稍後與改成已確認",
            compose.cardActions("fact-swipe:$hopeId").containsAll(setOf("稍後", "改成已確認")),
        )
    }

    @Test
    fun 從品牌頁進商機頁_兩種事實用文字與圖示分開() {
        seedFacts(listOf(confirmedFact(confirmedId, "五店：第一階段展店範圍"), hopeFact(hopeId, "五店同月上線", "希望五店同月上線", 12_000)))
        show()
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.dealId == dealId } == true }
        openDeal()
        val texts = textsUnder("missy-screen:Deal")
        assertTrue("商機頁要標出已確認：$texts", texts.contains("已確認"))
        assertTrue("商機頁要標出客戶在意的事：$texts", texts.contains("客戶在意的事"))
    }

    // ---------------------------------------------------------------- 2. 改成已確認與復原

    @Test
    fun 按改成已確認原地變已確認出現四秒復原_按復原回到希望來源還在() {
        seedFacts(
            listOf(
                confirmedFact(confirmedId, "五店：第一階段展店範圍"),
                hopeFact(hopeId, "五店同月上線", quote = "希望五店同月上線", startMs = 12_000),
            ),
        )
        show()
        openDeal()
        compose.awaitCardAction("fact-swipe:$hopeId", "改成已確認", available = true)

        compose.swipeCard("fact-swipe:$hopeId", right = true)
        waitForText("已改成已確認")
        waitForText("復原")
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }?.state == DealFactStateUi.CONFIRMED
        }
        waitForTag("fact-confirmed:$hopeId")
        compose.waitUntil(5_000) { !existsTag("fact-hope:$hopeId") }
        assertTrue("4 秒復原窗內還不能送雲端", api.factCalls.isEmpty())
        assertEquals(
            "資料庫在回執回來之前不能改",
            BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE,
            vault.dealSnapshot(dealId)?.factsList?.first { it.brandFactId == hopeId }?.state,
        )

        clickUndo()
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.state == DealFactStateUi.CUSTOMER_HOPE && fact.asksNow
        }
        waitForTag("fact-hope:$hopeId")
        compose.waitUntil(5_000) { !existsTag("fact-confirmed:$hopeId") }
        clickTag("fact-toggle:$hopeId")
        val restored = textsUnder("fact-card:$hopeId")
        assertTrue("復原後要回到希望的樣子：$restored", restored.contains("客戶在意的事"))
        assertTrue("復原後客戶原句還在：$restored", restored.contains("「希望五店同月上線」"))
        assertTrue("復原後來源 chip 還在：$restored", restored.contains("會議 00:12"))

        clock.now += 4_000
        runBlocking { repository.flushOnlineFactActions() }
        assertTrue("復原後不可再送確認", api.factCalls.isEmpty())
        assertEquals(
            BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE,
            vault.dealSnapshot(dealId)?.factsList?.first { it.brandFactId == hopeId }?.state,
        )
    }

    @Test
    fun 右滑希望卡與按鈕同效_也要有無障礙說明() {
        seedFacts(listOf(confirmedFact(confirmedId, "五店：第一階段展店範圍"), hopeFact(hopeId, "五店同月上線", "希望五店同月上線", 12_000)))
        show()
        openDeal()
        waitForTag("fact-swipe:$hopeId")

        val swipeNode = compose.onNodeWithTag("fact-swipe:$hopeId").fetchSemanticsNode()
        val labels = swipeNode.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { it.label }.toSet()
        assertEquals("兩個方向的 TalkBack 自訂動作都要有", setOf("改成已確認", "稍後"), labels)
        assertEquals(
            "客戶在意的事卡，可右滑改成已確認、左滑稍後",
            swipeNode.config.getOrNull(SemanticsProperties.StateDescription),
        )

        compose.onNodeWithTag("fact-swipe:$hopeId").performTouchInput { swipeRight() }
        waitForText("已改成已確認")
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }?.state == DealFactStateUi.CONFIRMED
        }
        waitForTag("fact-confirmed:$hopeId")
        clickUndo()
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.state == DealFactStateUi.CUSTOMER_HOPE && fact.asksNow
        }
        waitForTag("fact-hope:$hopeId")
    }

    @Test
    fun 多張待決希望卡時動作都是次要_案子頁唯一實心主鈕是更新狀況() {
        seedFacts(
            listOf(
                confirmedFact(confirmedId, "五店：第一階段展店範圍"),
                hopeFact("bfact_hope_a", "五店同月上線", "希望五店同月上線", 12_000),
                hopeFact("bfact_hope_b", "會員系統一起接上", "會員系統希望一起接上", 20_000),
            ),
        )
        show()
        openDeal()
        compose.awaitCardAction("fact-swipe:bfact_hope_a", "改成已確認", available = true)
        compose.awaitCardAction("fact-swipe:bfact_hope_b", "改成已確認", available = true)

        val primaryNodes = compose.onAllNodes(
            SemanticsMatcher("實心主鈕") { node ->
                node.config.getOrNull(SemanticsProperties.StateDescription) == "主要動作" &&
                    node.config.getOrNull(SemanticsActions.OnClick) != null
            },
        ).fetchSemanticsNodes()
        assertEquals("同一屏只能有一顆實心主鈕：${primaryNodes.size}", 1, primaryNodes.size)
        // 票 #224：案子頁唯一實心主鈕是「更新狀況」，希望卡動作是次要膠囊。
        assertTrue(
            "唯一實心主鈕要是更新狀況",
            compose.onAllNodes(hasTestTag("status-update-open")).fetchSemanticsNodes().isNotEmpty(),
        )
        for (id in listOf("bfact_hope_a", "bfact_hope_b")) {
            assertFalse("希望卡上沒有按鈕", existsTag("fact-action:PROMOTE:$id"))
        }
    }

    @Test
    fun 稍後中的希望卡照樣列出但不排在待決位置() {
        val laterUntil = clock.now + 24 * 60 * 60_000L
        seedFacts(
            listOf(
                confirmedFact(confirmedId, "五店：第一階段展店範圍"),
                hopeFact("bfact_hope_later", "週年活動一起談", "週年活動看能不能一起談", 20_000, laterUntilMs = laterUntil),
                hopeFact("bfact_hope_now", "五店同月上線", "希望五店同月上線", 12_000),
            ),
        )
        show()
        openDeal()
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.map { it.factId } ==
                listOf(confirmedId, "bfact_hope_now", "bfact_hope_later")
        }
        waitForTag("fact-hope:bfact_hope_now")
        waitForTag("fact-snoozed:bfact_hope_later")
        assertTrue("待決的希望卡要能按", "改成已確認" in compose.cardActions("fact-swipe:bfact_hope_now"))
        assertFalse("稍後中的卡不給動作", "改成已確認" in compose.cardActions("fact-swipe:bfact_hope_later"))
    }

    // ---------------------------------------------------------------- 3. 稍後與到期

    @Test
    fun 按稍後卡片仍列為希望但沒動作_到明天九點後動作回來() {
        seedFacts(listOf(confirmedFact(confirmedId, "五店：第一階段展店範圍"), hopeFact(hopeId, "五店同月上線", "希望五店同月上線", 12_000)))
        show()
        openDeal()
        compose.awaitCardAction("fact-swipe:$hopeId", "稍後", available = true)
        val tomorrowNine = Instant.parse("2026-12-15T01:00:00Z").toEpochMilli() // 台北 12月15日 09:00

        compose.swipeCard("fact-swipe:$hopeId", right = false)
        waitForText("已稍後，明天 09:00 再問你")
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.state == DealFactStateUi.CUSTOMER_HOPE && !fact.asksNow && fact.laterUntilMs == tomorrowNine
        }
        waitForTag("fact-snoozed:$hopeId")
        compose.waitUntil(5_000) { !existsTag("fact-hope:$hopeId") }
        assertFalse("稍後中不給改成已確認", "改成已確認" in compose.cardActions("fact-swipe:$hopeId"))
        assertFalse("稍後中不給稍後", "稍後" in compose.cardActions("fact-swipe:$hopeId"))
        clickTag("fact-toggle:$hopeId")
        val snoozedTexts = textsUnder("fact-card:$hopeId")
        assertTrue("稍後中仍是希望的樣子：$snoozedTexts", snoozedTexts.contains("客戶在意的事"))
        assertTrue("稍後中仍看得到原句：$snoozedTexts", snoozedTexts.contains("「希望五店同月上線」"))
        assertTrue("稍後中仍看得到來源：$snoozedTexts", snoozedTexts.contains("會議 00:12"))
        assertTrue("稍後中要寫什麼時候再問：$snoozedTexts", snoozedTexts.contains("明天 09:00 再問你一次"))
        assertTrue("4 秒復原窗內還不能送雲端", api.factCalls.isEmpty())

        clock.now += 4_000
        runBlocking { repository.flushOnlineFactActions() }
        awaitPresenter {
            vault.dealSnapshot(dealId)?.factsList?.firstOrNull { it.brandFactId == hopeId }
                ?.laterUntilOrNull?.toEpochMs() == tomorrowNine
        }
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }?.asksNow == false
        }

        // 時鐘推過到期時間（停在同一畫面）：資料層與畫面一起回到要問的狀態。
        clock.now = tomorrowNine
        presenter.refreshHome()
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.asksNow == true && fact.actions.promote && fact.actions.snooze
        }
        waitForTag("fact-hope:$hopeId")
        compose.awaitCardAction("fact-swipe:$hopeId", "改成已確認", available = true)
        compose.awaitCardAction("fact-swipe:$hopeId", "稍後", available = true)
    }

    @Test
    fun 左滑希望卡稍後一樣有復原_按復原所有動作回來() {
        seedFacts(listOf(confirmedFact(confirmedId, "五店：第一階段展店範圍"), hopeFact(hopeId, "五店同月上線", "希望五店同月上線", 12_000)))
        show()
        openDeal()
        waitForTag("fact-swipe:$hopeId")

        compose.onNodeWithTag("fact-swipe:$hopeId").performTouchInput { swipeLeft() }
        waitForText("已稍後，明天 09:00 再問你")
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.state == DealFactStateUi.CUSTOMER_HOPE && !fact.asksNow
        }
        waitForTag("fact-snoozed:$hopeId")
        compose.awaitCardAction("fact-swipe:$hopeId", "改成已確認", available = false)

        clickUndo()
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.asksNow == true && fact.actions.promote && fact.actions.snooze
        }
        waitForTag("fact-hope:$hopeId")
        compose.awaitCardAction("fact-swipe:$hopeId", "改成已確認", available = true)
        compose.awaitCardAction("fact-swipe:$hopeId", "稍後", available = true)
        clock.now += 4_000
        runBlocking { repository.flushOnlineFactActions() }
        assertTrue("復原後不可再送稍後", api.factCalls.isEmpty())
    }

    // ---------------------------------------------------------------- 4. 斷網失敗與重試／放棄

    @Test
    fun 斷網送出失敗卡片回到希望並顯示重試與放棄_按放棄回原狀() {
        seedFacts(listOf(confirmedFact(confirmedId, "五店：第一階段展店範圍"), hopeFact(hopeId, "五店同月上線", "希望五店同月上線", 12_000)))
        show()
        openDeal()
        compose.awaitCardAction("fact-swipe:$hopeId", "改成已確認", available = true)
        compose.swipeCard("fact-swipe:$hopeId", right = true)
        waitForText("已改成已確認")
        clock.now += 4_000
        api.offline = true
        network.setOnline(false)
        runBlocking { repository.flushOnlineFactActions() }

        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
                ?.sync?.state == MutationSyncStateUi.REJECTED
        }
        waitForTag("fact-failed:$hopeId")
        clickTag("fact-toggle:$hopeId")
        val failedTexts = textsUnder("fact-card:$hopeId")
        assertTrue("失敗要回到希望的樣子：$failedTexts", failedTexts.contains("客戶在意的事"))
        assertTrue("失敗後原句還在：$failedTexts", failedTexts.contains("「希望五店同月上線」"))
        assertTrue("失敗後來源還在：$failedTexts", failedTexts.contains("會議 00:12"))
        assertFalse("失敗時不給改成已確認", "改成已確認" in compose.cardActions("fact-swipe:$hopeId"))
        assertTrue("失敗要顯示重試", existsTag("fact-retry:$hopeId"))
        assertTrue("失敗要顯示放棄", existsTag("fact-discard:$hopeId"))
        assertTrue(
            "放棄圖示的無障礙說明是「放棄」",
            compose.onAllNodes(hasContentDescription("放棄")).fetchSemanticsNodes().isNotEmpty(),
        )
        compose.onNodeWithTag("fact-retry:$hopeId").assertIsNotEnabled()

        clickTag("fact-discard:$hopeId")
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.state == DealFactStateUi.CUSTOMER_HOPE && fact.asksNow && fact.sync == null
        }
        waitForTag("fact-hope:$hopeId")
        // 還沒連回來：拉不動。
        compose.assertCardActionUnavailable("fact-swipe:$hopeId", "改成已確認")
        assertTrue("放棄不送任何東西", api.appliedFacts.isEmpty())
        // 連回來按鈕恢復可按（亮著 ⇔ 資料層收得下）。
        network.setOnline(true)
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.actions?.promote == true && fact.actions.snooze
        }
        compose.awaitCardAction("fact-swipe:$hopeId", "改成已確認", available = true)
        compose.awaitCardAction("fact-swipe:$hopeId", "稍後", available = true)
    }

    @Test
    fun 斷網失敗後連回來按重試_同一個id只生效一次() {
        seedFacts(listOf(confirmedFact(confirmedId, "五店：第一階段展店範圍"), hopeFact(hopeId, "五店同月上線", "希望五店同月上線", 12_000)))
        show()
        openDeal()
        compose.swipeCard("fact-swipe:$hopeId", right = true)
        waitForText("已改成已確認")
        clock.now += 4_000
        api.offline = true
        network.setOnline(false)
        runBlocking { repository.flushOnlineFactActions() }
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
                ?.sync?.state == MutationSyncStateUi.REJECTED
        }
        waitForTag("fact-retry:$hopeId")
        compose.onNodeWithTag("fact-retry:$hopeId").assertIsNotEnabled()
        assertEquals(1, api.factCalls.size)
        val firstId = api.factCalls.single().clientMutationId

        api.offline = false
        network.setOnline(true)
        awaitPresenter {
            presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }?.sync?.retryEnabled == true
        }
        clickTag("fact-retry:$hopeId")
        awaitPresenter {
            val fact = presenter.ui.value.dealPage?.facts?.firstOrNull { it.factId == hopeId }
            fact?.state == DealFactStateUi.CONFIRMED && fact.sync == null
        }
        waitForTag("fact-confirmed:$hopeId")
        assertEquals("重試用同一個 client_mutation_id", 2, api.factCalls.size)
        assertEquals(firstId, api.factCalls.last().clientMutationId)
        assertEquals("雲端只生效一次", listOf(firstId), api.appliedFacts)
    }

    // ---------------------------------------------------------------- 駕駛

    private fun clickTag(tag: String) {
        waitForTag(tag)
        // 事實卡在商機頁「推進」下面（票 #413），先捲進畫面。
        runCatching { compose.onNodeWithTag(tag).performScrollTo() }
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun clickUndo() {
        waitForText("復原")
        compose.onNode(hasText("復原") and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(hasText(text), 10_000)
    }

    private fun hasContentDescription(text: String): SemanticsMatcher =
        SemanticsMatcher("desc $text") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { normalize(it) == normalize(text) }
        }

    private fun show() {
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
    }

    private fun openDeal() {
        presenter.openBrand(brandId)
        awaitPresenter { presenter.ui.value.brandPage?.deals?.any { it.dealId == dealId } == true }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-open-card:$dealId"), 10_000)
        compose.onNodeWithTag("deal-open-card:$dealId").performClick()
        awaitPresenter { presenter.ui.value.dealPage?.dealId == dealId }
        compose.waitForDealLoaded()
    }

    private fun hasText(text: String): SemanticsMatcher = SemanticsMatcher("文字包含 $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { normalize(it.text) } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let(::normalize))
        values.any { it.contains(normalize(text)) }
    }

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun existsTag(tag: String, unmerged: Boolean = false): Boolean =
        compose.onAllNodes(tagMatcher(tag), useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun waitForTag(tag: String) {
        compose.waitUntilAtLeastOneExists(tagMatcher(tag), 10_000)
    }

    private fun textsUnder(tag: String): List<String> {
        val node = compose.onNodeWithTag(tag).fetchSemanticsNode()
        return collectTexts(node)
    }

    private fun collectTexts(node: SemanticsNode): List<String> = buildList {
        node.config.getOrNull(SemanticsProperties.Text)?.forEach { add(normalize(it.text)) }
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.forEach { add(normalize(it)) }
        node.children.forEach { addAll(collectTexts(it)) }
    }

    private fun normalize(text: String): String = text.replace("\u2060", "").replace('\u00A0', ' ')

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

    private fun seedFacts(facts: List<BrandFact>) {
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId(dealId)
            .setBrandId(brandId)
            .setBrandDisplayName(brandName)
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        api.seedDeal(deal, facts)
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId("ws_test")
                .setDeal(deal)
                .addAllFacts(facts)
                .build(),
        )
    }

    private fun confirmedFact(id: String, text: String): BrandFact = BrandFact.newBuilder()
        .setWorkspaceId("ws_test")
        .setBrandId(brandId)
        .setBrandFactId(id)
        .setDealId(dealId)
        .setText(text)
        .setCreatedAt(timestampFromEpochMillis(1))
        .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
        .setRevision(1)
        .build()

    private fun hopeFact(
        id: String,
        text: String,
        quote: String,
        startMs: Long,
        laterUntilMs: Long? = null,
    ): BrandFact {
        val builder = BrandFact.newBuilder()
            .setWorkspaceId("ws_test")
            .setBrandId(brandId)
            .setBrandFactId(id)
            .setDealId(dealId)
            .setText(text)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setState(BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE)
            .setRevision(1)
            .setSource(
                BrandFactSource.newBuilder()
                    .setKind(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING)
                    .setDraftId("draft_mon")
                    .setQuote(quote)
                    .setStartMs(startMs)
                    .setOccurredAt(timestampFromEpochMillis(1)),
            )
        if (laterUntilMs != null) builder.setLaterUntil(timestampFromEpochMillis(laterUntilMs))
        return builder.build()
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }

    private class FakeSession(private var current: SessionPair? = SessionPair("tok", "ws_test")) : SessionAccess {
        override fun session() = current
        override fun deviceId() = "dev_test"
        override fun save(session: SessionPair) {
            current = session
        }

        override fun clear() {
            current = null
        }
    }
}
