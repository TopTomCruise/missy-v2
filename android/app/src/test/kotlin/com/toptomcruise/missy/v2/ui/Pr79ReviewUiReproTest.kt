package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.createDealForDraft
import android.app.Application
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.ZoneId

/**
 * PR #79 歸案 UI 行為與佈局回歸測試（由審查重現測試搬入正式測試）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class Pr79ReviewUiReproTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-14T00:00:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun REPRO_UI_1_未歸案點選品牌或案子中的他牌案子要整場搬到那個品牌() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val api = DealFakeCloud()
        val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val deals = DealCoordinator(vault, api, clock, { taipei }, onNotice = { notices.tryEmit(it) })
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = object : SessionAccess {
                private var s: SessionPair? = SessionPair("tok", "ws_test")
                override fun session() = s
                override fun deviceId() = "dev_test"
                override fun save(session: SessionPair) { s = session }
                override fun clear() { s = null }
            },
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val dir = TestDatabaseDirs.newDir("pr79-ui-")
        try {
            val repo = MissyRepository(
                vault = vault,
                editor = editor,
                processor = ProcessingCoordinator(vault, api, SegmentUploader(api) { emptyList() }, clock, { taipei.id }),
                clock = clock,
                appContext = context,
                connectivity = object : NetworkMonitor {
                    override val online: Flow<Boolean> = MutableStateFlow(true)
                    override fun isOnlineNow() = true
                },
                workspaceId = "ws_test",
                deviceId = { "dev_test" },
                auth = auth,
                recovery = RecordingRecovery(dir, vault),
                scope = scope,
                zone = { taipei },
                deals = deals,
                dealNoticesFlow = notices,
            )
            // 既有品牌晴禾選品的案子（不同品牌，不可出現在新品牌的選案面板）
            val dealQinghe = Deal.newBuilder()
                .setWorkspaceId("ws_test")
                .setDealId("deal_wudian")
                .setBrandId("brand_qinghe")
                .setBrandDisplayName("晴禾選品")
                .setShortName("五店擴點")
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(1))
                .build()
            vault.saveDeal(dealQinghe)
            api.seedDeal(dealQinghe)
            // 同品牌（新品牌）已存在的案子才應該列出來、而且點了真的要能歸入
            val dealShanwu = Deal.newBuilder()
                .setWorkspaceId("ws_test")
                .setDealId("deal_shanwu_old")
                .setBrandId("brand_shanwu_rec1")
                .setBrandDisplayName("未命名品牌")
                .setShortName("山霧舊案")
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(1))
                .build()
            vault.saveDeal(dealShanwu)
            api.seedDeal(dealShanwu)

            // 第一次見的新品牌草稿（雲端給的穩定品牌 id 與晴禾選品不同）
            val unassigned = dealLabelDraft(
                "draft_shanwu", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                suggestedShortName = "品牌合作",
                brandId = "brand_shanwu_rec1",
                brandDisplayName = "未命名品牌",
            )
            vault.saveDraft(unassigned)
            api.seedDraft(unassigned)

            val presenter = T1Presenter(repo, auth, context, scope)
            compose.setContent { MissyTheme { T1App(presenter) } }
            presenter.openDraftById("draft_shanwu", DraftTab.Summary)
            awaitCondition { presenter.ui.value.draft?.draftId == "draft_shanwu" }

            compose.onNodeWithTag("deal-pick").performClick()
            compose.waitUntilAtLeastOneExists(tagMatcher("deal-action:PICK:deal_shanwu_old"), 5_000)
            // 票 #94：面板依品牌分組列出所有品牌的案子，他牌案子不再是靜默按鈕，點了整場搬過去。
            compose.waitUntilAtLeastOneExists(tagMatcher("deal-pick-group:brand_qinghe"), 5_000)
            compose.onNodeWithTag("deal-pick-row:deal_wudian").performClick()
            compose.waitForIdle()
            shadowOf(android.os.Looper.getMainLooper()).idle()
            awaitCondition { presenter.ui.value.draft?.deal?.brandId == "brand_qinghe" }
            assertEquals("brand_qinghe", presenter.ui.value.draft?.deal?.brandId)
            assertEquals("五店擴點", presenter.ui.value.draft?.deal?.shortName)
            assertEquals(DealAssignmentStateUi.CONFIRMED, presenter.ui.value.draft?.deal?.status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun REPRO_UI_2_未歸案開新案四秒快訊按復原不該顯示復原失敗() {
        val vault = Vault(testDatabase(), clock, { taipei })
        val api = DealFakeCloud()
        val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val deals = DealCoordinator(vault, api, clock, { taipei }, onNotice = { notices.tryEmit(it) })
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val auth = AuthRepository(
            api = FakeCloudApi(),
            session = object : SessionAccess {
                private var s: SessionPair? = SessionPair("tok", "ws_test")
                override fun session() = s
                override fun deviceId() = "dev_test"
                override fun save(session: SessionPair) { s = session }
                override fun clear() { s = null }
            },
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val dir = TestDatabaseDirs.newDir("pr79-ui2-")
        try {
            val repo = MissyRepository(
                vault = vault,
                editor = editor,
                processor = ProcessingCoordinator(vault, api, SegmentUploader(api) { emptyList() }, clock, { taipei.id }),
                clock = clock,
                appContext = context,
                connectivity = object : NetworkMonitor {
                    override val online: Flow<Boolean> = MutableStateFlow(true)
                    override fun isOnlineNow() = true
                },
                workspaceId = "ws_test",
                deviceId = { "dev_test" },
                auth = auth,
                recovery = RecordingRecovery(dir, vault),
                scope = scope,
                zone = { taipei },
                deals = deals,
                dealNoticesFlow = notices,
            )
            val unassigned = dealLabelDraft(
                "draft_s3", "", "", DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED,
                suggestedShortName = "品牌合作",
                brandId = "brand_shanwu",
                brandDisplayName = "未命名品牌",
            )
            vault.saveDraft(unassigned)
            api.seedDraft(unassigned)

            val presenter = T1Presenter(repo, auth, context, scope)
            compose.setContent { MissyTheme { T1App(presenter) } }
            presenter.openDraftById("draft_s3", DraftTab.Summary)
            awaitCondition { presenter.ui.value.draft?.draftId == "draft_s3" }

            presenter.createDealForDraft("draft_s3", "品牌合作")
            awaitCondition { presenter.ui.value.notice?.undo != null }
            val undoId = presenter.ui.value.notice!!.undo!!.clientMutationId
            // 四秒內點「復原」
            presenter.undo(undoId)
            shadowOf(android.os.Looper.getMainLooper()).idle()

            assertEquals(
                "既然畫面上給了四秒復原按鈕，4 秒內按復原就不該回失敗訊息（notice=${presenter.ui.value.notice?.message}）",
                null,
                presenter.ui.value.notice?.message?.takeIf { it.contains("沒有復原") },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun HomeDraftCard_button_afterScrollNotOverlappedByBottomNav() {
        compose.setContent {
            MissyTheme {
                T1CatalogApp(T1StateId.D1)
            }
        }
        compose.waitForIdle()
        // 展開首頁草稿卡明細（對應 T1JourneyTest.homeItemCountsUseEmailLettersAndMatchThePager）
        compose.onNode(hasContentDescription("展開明細") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        val pagerBtn = compose.onNode(hasText("逐項處理", substring = true) and hasClickAction())
            .performScrollTo()
            .fetchSemanticsNode()
            .boundsInRoot
        val navBrands = compose.onNodeWithTag("nav-brands").fetchSemanticsNode().boundsInRoot
        val center = pagerBtn.center
        val overlappedByNavBrands = center.x in navBrands.left..navBrands.right && center.y in navBrands.top..navBrands.bottom
        assertTrue(
            "按鈕捲動後仍被底部導覽列遮住（按鈕=$pagerBtn，品牌分頁=$navBrands）",
            !overlappedByNavBrands,
        )
        assertTrue("按鈕中心應在導覽列上方（按鈕=$pagerBtn，品牌分頁=$navBrands）", center.y < navBrands.top)
    }

    @Test
    fun BottomNav_外框攔截空白處觸控不穿透_分頁仍可點() {
        var underClicks = 0
        var brandsClicks = 0
        compose.setContent {
            MissyTheme {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(120.dp)
                            .clickable { underClicks++ }
                            .testTag("under-nav"),
                    )
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        BottomNav(onMissy = {}, onBrands = { brandsClicks++ })
                    }
                }
            }
        }
        compose.waitForIdle()
        val next = compose.onNodeWithTag("nav-next").fetchSemanticsNode().boundsInRoot
        val brands = compose.onNodeWithTag("nav-brands").fetchSemanticsNode().boundsInRoot
        // 點在分頁和中間 Missy 按鈕之間的空白處：事件要被導覽列外框吃掉，不可穿透到底層可點區。
        val missy = compose.onNodeWithTag("nav-missy").fetchSemanticsNode().boundsInRoot
        assertTrue("要真的有空白可點", missy.left - next.right > 2f)
        val blankX = (next.right + missy.left) / 2f
        compose.onRoot().performTouchInput { click(Offset(blankX, next.center.y)) }
        compose.waitForIdle()
        assertEquals("導覽列空白處的觸控穿透到底層", 0, underClicks)
        compose.onNodeWithTag("nav-brands").performClick()
        compose.waitForIdle()
        assertEquals("品牌分頁仍要可點", 1, brandsClicks)
    }

    private fun tagMatcher(tag: String): SemanticsMatcher =
        SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun awaitCondition(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            compose.waitForIdle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時", predicate())
    }
}
