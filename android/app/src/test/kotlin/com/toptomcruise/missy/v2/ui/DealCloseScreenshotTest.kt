package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseBasis
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.ExpectedCloseSuggestion
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.LocalDate

/**
 * 票 #412：360dp、100% 與 130% 字級的預期成交日列與面板，輸出對照截圖到 build/reports/deal-close/（不進版控）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealCloseScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val page = mutableStateOf("deal")
    private val sheet = mutableStateOf(false)

    private fun basis(quote: String, draftId: String = "draft_shot") = ExpectedCloseBasis.newBuilder()
        .setDraftId(draftId)
        .setQuote(quote)
        .setOccurredAt(com.google.protobuf.Timestamp.newBuilder().setSeconds(1_796_868_000L))

    private fun close(date: String, origin: ExpectedCloseOrigin, basis: ExpectedCloseBasis.Builder) =
        ExpectedClose.newBuilder().setDate(date).setOrigin(origin).setRevision(1).setBasis(basis)

    private val quote = "林經理說董事會通過後，預計 1 月 30 日簽約"
    private val human = ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN
    private val missy = ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY

    private val filled = close("2027-01-30", human, basis(quote, draftId = "")).build()
    private val estimate = close("2027-01-30", missy, basis(quote)).build()
    private val deleted = close("2027-01-30", missy, basis("")).build()
    private val suggested = ExpectedClose.newBuilder()
        .setDate("2027-01-15")
        .setOrigin(human)
        .setRevision(2)
        .setSuggestion(ExpectedCloseSuggestion.newBuilder().setDate("2027-01-30").setBasis(basis(quote)))
        .build()

    private fun deal(close: ExpectedClose) = DealSummaryView(
        dealId = "deal_wudian",
        shortName = "五店擴點",
        facts = emptyList(),
        todos = emptyList(),
        stage = DealPhase.PROPOSAL,
        expectedClose = close,
    )

    @Composable
    private fun Rows(vararg closes: ExpectedClose) = closes.forEach {
        ExpectedCloseRow(deal(it), online = true, busy = false, actions = object : T1Actions {})
    }

    /** DESIGN §1：一屏一顆實心主鈕。商機頁那顆是階段建議的「確認」，成交日建議的「改用」固定是次要樣式。 */
    @Test
    fun 成交日建議的改用不是實心鈕() {
        page.value = "suggestion"
        show()
        val bounds = compose.onNodeWithTag("close-suggestion-adopt").fetchSemanticsNode().boundsInWindow
        // 膠囊左緣往內一點：還沒到文字，讀到的就是按鈕底色。
        val background = draw().getPixel((bounds.left + 6 * compose.density.density).toInt(), bounds.center.y.toInt())
        assertNotEquals(MissyColors.textPrimary.toArgb(), background)
    }

    @Test
    fun 三六零寬_百分百與一三零字級() {
        show()
        val out = File("build/reports/deal-close").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            for ((name, shown, open) in listOf(
                Triple("deal", "deal", false),
                Triple("estimate", "estimate", false),
                Triple("suggestion", "suggestion", false),
                Triple("sheet", "deal", true),
                Triple("sheet-adopt", "estimate", true),
            )) {
                sheet.value = false
                compose.waitForIdle()
                page.value = shown
                sheet.value = open
                compose.waitForIdle()
                capture(out, "$name-$percent")
            }
        }
    }

    private fun show() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    Column(
                        Modifier.fillMaxSize().background(MissyColors.canvas).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
                    ) {
                        BrandStageLadder(DealPhase.PROPOSAL) {}
                        when (page.value) {
                            "deal" -> Rows(filled, ExpectedClose.getDefaultInstance())
                            "estimate" -> Rows(estimate, deleted)
                            else -> Rows(suggested)
                        }
                    }
                    if (sheet.value) {
                        ExpectedCloseSheet(
                            ExpectedClosePanelView(
                                1, "deal_wudian", "2027-01-30", estimate.basis, missy = page.value == "estimate",
                                today = LocalDate.of(2026, 12, 14), online = true,
                            ),
                            object : T1Actions {},
                        )
                    }
                }
            }
        }
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val bitmap = draw()
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(): Bitmap {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { sheet.value && it.isShowing }?.window?.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            dialog?.draw(canvas)
        }
        return bitmap
    }
}
