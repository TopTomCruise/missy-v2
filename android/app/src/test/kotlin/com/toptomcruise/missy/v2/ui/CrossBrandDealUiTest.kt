package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.recipient
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.designsystem.noOrphan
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #94：歸案清單依品牌分組列出所有品牌的案子（S3），點別的品牌那一案就整場搬過去。
 * 沒網路時別的品牌組變灰：點了只閃離線圖示，雲端什麼都不會收到；同品牌照原路排隊。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CrossBrandDealUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val network = FakeNetwork(online = true)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun 面板依品牌分組_猜到的品牌排第一組() {
        launch()
        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_wudian"), 5_000)
        compose.waitForIdle()
        val groups = groupOrder()
        assertEquals(
            "猜到的品牌（這場的品牌）排第一組，其餘照雲端給的商機順序",
            listOf("brand_shanwu", "brand_qinghe"),
            groups,
        )
        // 每一組只列自己的案子：晴禾選品那一組是五店擴點，山霧設計那一組是山霧舊案。
        assertTrue(row("deal-pick-row:deal_wudian"))
        assertTrue(row("deal-action:PICK:deal_shanwu_old"))
    }

    @Test
    fun 點別的品牌那一案_這一場跟著搬到那個品牌() {
        launch()
        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_wudian"), 5_000)
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        settle()

        val deal = presenter.ui.value.draft?.deal
        assertEquals("整場搬到選定的品牌", "brand_qinghe", deal?.brandId)
        assertEquals("晴禾選品", deal?.brandDisplayName)
        assertEquals("五店擴點", deal?.shortName)
        assertEquals(DealAssignmentStateUi.CONFIRMED, deal?.status)
        assertTrue(
            "要有「已歸到」快訊與 4 秒復原（${presenter.ui.value.notice?.message}）",
            presenter.ui.value.notice?.message?.contains("已歸到") == true &&
                presenter.ui.value.notice?.undo != null,
        )
    }

    @Test
    fun 沒網路時點別的品牌案子_不搬也不排隊_只閃離線圖示() {
        network.setOnline(false)
        launch()
        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_wudian"), 5_000)
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        compose.waitForIdle()

        assertEquals("沒網路時不能搬品牌", "brand_shanwu", presenter.ui.value.draft?.deal?.brandId)
        assertEquals(DealAssignmentStateUi.UNASSIGNED, presenter.ui.value.draft?.deal?.status)
        assertTrue("點了要閃離線圖示", row("deal-pick-offline", unmerged = true))
        assertTrue(
            "不可留在本機或排進佇列（${vault.legacyWrites().size}）",
            vault.legacyWrites().isEmpty(),
        )
    }

    /**
     * 票 #171：跨品牌歸案的重試圖示只看 `retrying` 的話，斷網時還亮著。
     * 圖示的可按與資料層 `canRetryRejected` 同一個答案：斷網＝灰，連回來＝亮。
     */
    @Test
    fun retryIconOffline() {
        launch()
        selectCrossBrandAndFail()
        assertTrue("前提：第一次失敗留下重試", row("deal-cross-retry"))
        awaitCondition { presenter.ui.value.draft?.deal?.crossBrand?.retryEnabled == true }
        compose.onNodeWithTag("deal-cross-retry").assertIsEnabled()

        network.setOnline(false)
        awaitCondition { presenter.ui.value.draft?.deal?.crossBrand?.retryEnabled == false }
        compose.onNodeWithTag("deal-cross-retry").assertIsNotEnabled()

        network.setOnline(true)
        awaitCondition { presenter.ui.value.draft?.deal?.crossBrand?.retryEnabled == true }
        compose.onNodeWithTag("deal-cross-retry").assertIsEnabled()
    }

    // ---------------------------------------------------------------- 退修：重試要有回應、被拒要能放棄

    @Test
    fun 重試再失敗_畫面要有可見的回應() {
        launch()
        selectCrossBrandAndFail()
        assertTrue("前提：第一次失敗留下重試", row("deal-cross-retry"))
        // 選案當下的「已歸到」快訊還亮著：等它自己收掉，才分得出重試有沒有回應。
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
        settle()
        assertTrue("前提：舊快訊已收掉（notice=${presenter.ui.value.notice?.message}）", presenter.ui.value.notice == null)

        // 再按一次重試，雲端還是回 500。
        api.brandAssignFailures += ApiException("internal", 500, "boom")
        compose.onNodeWithTag("deal-cross-retry").performClick()
        awaitCondition { api.brandAssignCalls.size == 2 }
        settle()

        val message = presenter.ui.value.notice?.message
        assertTrue("按了重試、也再失敗了，但畫面上沒有任何回應（notice=$message）", message != null)
        assertTrue("回應要說這次沒有送出（notice=$message）", message!!.contains("送出") || message.contains("連不上"))
        assertTrue("重試失敗要把重試留著（notice=$message）", row("deal-cross-retry"))
        assertEquals("本機維持原狀", "brand_shanwu", presenter.ui.value.draft?.deal?.brandId)
    }

    @Test
    fun 被拒時可以放棄_回到原狀() {
        launch()
        selectCrossBrandAndFail(status = 404, code = "not_found")
        assertTrue("前提：被拒也留著重試", row("deal-cross-retry"))
        assertTrue("被拒要給放棄的路（沒有 deal-cross-discard）", row("deal-cross-discard"))
        assertEquals("被拒時本機維持原狀", "brand_shanwu", presenter.ui.value.draft?.deal?.brandId)

        compose.onNodeWithTag("deal-cross-discard").performClick()
        settle()
        assertTrue("放棄後不能再亮著重試", !row("deal-cross-retry"))
        assertTrue("放棄後也不該留著放棄", !row("deal-cross-discard"))
        assertEquals("放棄後回到原本的商機", "brand_shanwu", presenter.ui.value.draft?.deal?.brandId)
        assertEquals(DealAssignmentStateUi.UNASSIGNED, presenter.ui.value.draft?.deal?.status)
        assertTrue(
            "放棄之後要有交代（notice=${presenter.ui.value.notice?.message}）",
            presenter.ui.value.notice?.message != null,
        )
    }

    /**
     * 退修：原本未歸案 → 選別的品牌 → 送出 500 → 按重試成功 → 按復原。
     * 雲端把這一場退回未歸（沒有案子），本機也要照回執寫：草稿頁回到「這場是哪個案子？」，
     * 「選品牌或案子」入口要回來，不能卡在「已歸到一個空案子」直到補拉。
     */
    @Test
    fun 重試成功後復原到原本未歸案_草稿頁回到這場是哪個案子() {
        launch()
        selectCrossBrandAndFail()
        // 重試成功（這一輪新增的「送出後可復原」入口就在這裡）。
        compose.onNodeWithTag("deal-cross-retry").performClick()
        awaitCondition { api.appliedBrandAssignments.size == 1 }
        settle()
        assertTrue(
            "前提：重試成功要給復原（notice=${presenter.ui.value.notice?.message}）",
            presenter.ui.value.notice?.undo != null,
        )

        // 快訊的復原就是畫面上唯一的「復原」（排版會把兩個字綁在一起，用 noOrphan 對）。
        compose.onNodeWithText(noOrphan("復原")).performClick()
        clock.now += 10
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()

        val deal = presenter.ui.value.draft?.deal
        assertEquals(
            "雲端是未歸案，本機也要是未歸案（實際 status=${deal?.status} deal='${deal?.dealId}'）",
            DealAssignmentStateUi.UNASSIGNED,
            deal?.status,
        )
        assertEquals("未歸案就沒有商機", "", deal?.dealId)
        assertEquals("品牌回到原本那一個", "brand_shanwu", deal?.brandId)
        assertTrue("草稿頁要回到「這場是哪個商機？」", row("deal-pick"))
        assertTrue("要走未歸案那一張卡（不是已歸到）", row("deal-unassigned"))
    }

    // ---------------------------------------------------------------- 票 #314：收件人跟著雲端

    @Test
    fun 改選品牌後_畫面收件人跟著雲端更新() {
        launch(listOf(mailToShanwu))
        api.refitLetter = ::clearedByCloud
        awaitCondition { mailTo() == listOf("林玉芬" to "yufen@shanwu.example") }

        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_wudian"), 5_000)
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        awaitCondition { presenter.ui.value.draft?.deal?.brandId == "brand_qinghe" }
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()

        awaitCondition { mailTo() == listOf("林玉芬" to "") }
    }

    @Test
    fun 別台先改了品牌_衝突後畫面收件人跟著雲端() {
        launch(listOf(mailToShanwu))
        awaitCondition { mailTo() == listOf("林玉芬" to "yufen@shanwu.example") }
        // 另一台已經把品牌改掉，雲端的信稿也跟著改了；這一台還不知道。
        val server = api.serverDrafts.getValue("draft_s3")
        api.serverDrafts["draft_s3"] = server.toBuilder()
            .setBrandId("brand_qinghe")
            .setBrandDisplayName("晴禾選品")
            .setRevision(server.revision + 1)
            .clearLetters()
            .addLetters(clearedByCloud(mailToShanwu))
            .build()

        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_wudian"), 5_000)
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        awaitCondition { presenter.ui.value.draft?.deal?.brandId == "brand_qinghe" }
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()

        awaitCondition { mailTo() == listOf("林玉芬" to "") }
    }

    // ---------------------------------------------------------------- 底座

    private val mailToShanwu = letter {
        workspaceId = "ws_test"
        letterId = "letter_s3"
        draftId = "draft_s3"
        channel = LetterChannel.LETTER_CHANNEL_EMAIL
        subject = "下週三對欄位"
        revision = 1
        to.add(recipient { name = "林玉芬"; email = "yufen@shanwu.example" })
        paragraphs.add(letterParagraph { text = "下週三再對一次欄位。" })
    }

    private fun clearedByCloud(letter: Letter): Letter = letter.toBuilder()
        .clearTo()
        .addTo(recipient { name = "林玉芬" })
        .setRevision(letter.revision + 1)
        .build()

    private fun mailTo(): List<Pair<String, String>>? =
        presenter.ui.value.draft?.letters?.firstOrNull()?.to?.map { it.name to it.email }

    private lateinit var vault: Vault
    private lateinit var api: DealFakeCloud
    private lateinit var notices: MutableSharedFlow<String>
    private lateinit var deals: com.toptomcruise.missy.v2.data.deal.DealCoordinator
    private lateinit var editor: DraftEditor
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter
    private var dir: File? = null

    private fun launch(letters: List<Letter> = emptyList()) {
        vault = Vault(testDatabase(), clock, { taipei })
        api = DealFakeCloud()
        notices = MutableSharedFlow(extraBufferCapacity = 8)
        deals = com.toptomcruise.missy.v2.data.deal.DealCoordinator(
            vault,
            api,
            clock,
            { taipei },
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
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = object : SessionAccess {
                private var s: SessionPair? = SessionPair("tok", "ws_test")
                override fun session() = s
                override fun deviceId() = "dev_test"
                override fun save(session: SessionPair) {
                    s = session
                }

                override fun clear() {
                    s = null
                }
            },
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        dir = TestDatabaseDirs.newDir("cross-brand-ui-")
        val repo = MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(vault, api, SegmentUploader(api) { emptyList() }, clock, { taipei.id }),
            clock = clock,
            appContext = context,
            connectivity = network,
            workspaceId = "ws_test",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir!!, vault),
            scope = scope,
            zone = { taipei },
            deals = deals,
            dealNoticesFlow = notices,
        )
        repository = repo
        // 別的品牌（晴禾選品）已有一個案子；這一場的品牌（山霧設計）也有一個舊案。
        seedDeal("deal_wudian", "五店擴點", "brand_qinghe", "晴禾選品", order = 0)
        seedDeal("deal_shanwu_old", "山霧舊案", "brand_shanwu", "山霧設計", order = 1)
        // 第一次見的品牌：歸案猜不出來（S3）。
        val unassigned = dealLabelDraft(
            "draft_s3", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
            suggestedShortName = "品牌合作",
            brandId = "brand_shanwu",
            brandDisplayName = "山霧設計",
        ).toBuilder().addAllLetters(letters).build()
        vault.saveDraft(unassigned)
        api.seedDraft(unassigned)

        presenter = T1Presenter(repo, auth, context, scope)
        compose.setContent { MissyTheme { T1App(presenter) } }
        presenter.openDraftById("draft_s3", DraftTab.Summary)
        awaitCondition { presenter.ui.value.draft?.draftId == "draft_s3" }
        // 歸案清單要從雲端補拉所有品牌的案子（不是只看本機快取）。
        assertTrue(runBlockingRefresh(repo))
        awaitCondition { presenter.ui.value.draft?.deal?.brandGroups?.isNotEmpty() == true }
    }

    /** 開面板選〈晴禾選品・五店擴點〉，4 秒後送出失敗：卡上回到山霧設計並留重試。 */
    private fun selectCrossBrandAndFail(status: Int = 500, code: String = "internal") {
        api.brandAssignFailures += ApiException(code, status, "boom")
        compose.onNodeWithTag("deal-pick").performClick()
        compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-row:deal_wudian"), 5_000)
        compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
        awaitCondition { presenter.ui.value.draft?.deal?.brandId == "brand_qinghe" }
        clock.now += 4_000
        runBlocking { repository.flushCrossBrandAssignments() }
        settle()
        awaitCondition { row("deal-cross-retry") }
    }

    private fun seedDeal(dealId: String, shortName: String, brandId: String, brandDisplayName: String, order: Long) {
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
        vault.saveDeal(deal, sortOrder = order)
        api.seedDeal(deal)
    }

    private fun runBlockingRefresh(repo: MissyRepository): Boolean =
        kotlinx.coroutines.runBlocking { repo.refreshAllDeals() }

    private fun groupOrder(): List<String> = compose
        .onAllNodes(
            SemanticsMatcher("選案分組") {
                it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("deal-pick-group:") == true
            },
        )
        .fetchSemanticsNodes()
        .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag)?.removePrefix("deal-pick-group:") }

    private fun row(tag: String, unmerged: Boolean = false): Boolean =
        compose.onAllNodes(tagMatcher(tag), useUnmergedTree = unmerged).fetchSemanticsNodes().isNotEmpty()

    private fun settle() {
        repeat(3) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
    }

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun awaitCondition(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時", predicate())
    }

    private class FakeNetwork(online: Boolean) : NetworkMonitor {
        private val state = MutableStateFlow(online)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow() = state.value
        fun setOnline(value: Boolean) {
            state.value = value
        }
    }
}
