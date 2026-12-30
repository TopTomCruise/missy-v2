package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.localSourceRef
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #539 商機頁「客戶在意的事」改後截圖（412×915dp，100%／130%）。
 * 輸出到 build/reports/care-items-539/。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CareItems539ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val out by lazy { File("build/reports/care-items-539").apply { mkdirs() } }

    @Test
    fun captureAfterScreenshots() {
        val longQuoteNew =
            "我跟總部主管再確認過了，目前決定先不要一次開五間店，改成三間旗艦店先上線試營運一個月，穩定之後再把另外兩間接進去。"
        val longQuoteOld =
            "我們希望北區五間直營門市可以在明年三月底以前同一個月份一起完成 POS 系統切換與教育訓練，不然總部對帳會很麻煩而且店長也會抱怨。"
        val refNew = localSourceRef {
            deviceId = "dev_a"
            recordingId = "rec_new"
            startMs = 125_000
            endMs = 140_000
            localDigest = "dig_new"
            excerpt = longQuoteNew
        }
        val facts = listOf(
            DealFactView(
                factId = "bfact_1",
                text = "改為三店先上線",
                state = DealFactStateUi.CUSTOMER_HOPE,
                source = DealFactSourceView(
                    quote = longQuoteNew,
                    chip = "12月28日 02:05",
                    sourceRef = refNew,
                    timecode = "02:05",
                    transcriptAvailable = true,
                ),
                sources = listOf(
                    DealFactSourceView(
                        quote = longQuoteNew,
                        chip = "12月28日 02:05",
                        sourceRef = refNew,
                        timecode = "02:05",
                        transcriptAvailable = true,
                    ),
                    DealFactSourceView(
                        quote = longQuoteOld,
                        chip = "12月20日 03:10",
                        transcriptAvailable = false,
                        transcriptCleared = true,
                    ),
                ),
            ),
            DealFactView(
                factId = "bfact_2",
                text = "驗收含退換貨流程",
                state = DealFactStateUi.CUSTOMER_HOPE,
                source = DealFactSourceView(
                    quote = "驗收時一定要把門市現場退貨跟換貨整個跑一遍，確認沒問題才算通過。",
                    chip = "會議 04:12",
                    transcriptAvailable = false,
                    transcriptCleared = true,
                ),
            ),
        )
        val mergeAction = DraftAutoAction.newBuilder()
            .setKind(DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CARE_ITEM)
            .setDraftId("draft_2")
            .setItemId("bfact_1")
            .setDealId("deal_539")
            .setQuote(longQuoteNew)
            .setOccurredAt(Timestamp.newBuilder().setSeconds(1_766_900_000L))
            .setState(DraftAutoState.DRAFT_AUTO_STATE_APPLIED)
            .setText("改為三店先上線")
            .build()
        val ui = T1Ui(
            screen = T1Screen.Deal,
            home = HomeView(),
            brandPage = BrandPageView(
                brandId = "brand_qinghe",
                brandDisplayName = "晴禾選品",
                data = DealDataState.READY,
                deals = emptyList(),
            ),
            dealPage = DealSummaryView(
                dealId = "deal_539",
                shortName = "五店 POS 導入",
                data = DealDataState.READY,
                stage = DealPhase.PROPOSAL,
                stageHistory = emptyList(),
                facts = facts,
                todos = emptyList(),
                autoActions = listOf(mergeAction),
            ),
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    DealScreen(ui, object : T1Actions {})
                }
            }
        }
        compose.onNodeWithTag("fact-toggle:bfact_1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("fact-undo:bfact_1").performScrollTo()
        compose.waitForIdle()
        save("after-facts-expanded-100.png")

        scale.floatValue = 1.3f
        compose.waitForIdle()
        compose.onNodeWithTag("fact-undo:bfact_1").performScrollTo()
        compose.waitForIdle()
        save("after-facts-expanded-130.png")
    }

    private fun save(name: String) {
        val view = compose.activity.window.decorView.rootView
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        compose.runOnIdle { view.draw(Canvas(bitmap)) }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
