package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseBasis
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyTheme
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
    private val sheet = mutableStateOf(false)

    private val filled = ExpectedClose.newBuilder()
        .setDate("2027-01-30")
        .setRevision(1)
        .setBasis(ExpectedCloseBasis.newBuilder().setQuote("林經理說董事會通過後，預計 1 月 30 日簽約"))
        .build()

    private fun deal(close: ExpectedClose) = DealSummaryView(
        dealId = "deal_wudian",
        shortName = "五店擴點",
        facts = emptyList(),
        todos = emptyList(),
        stage = DealPhase.PROPOSAL,
        expectedClose = close,
    )

    @Test
    fun 三六零寬_百分百與一三零字級() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    Column(
                        Modifier.fillMaxSize().background(MissyColors.canvas).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x16),
                    ) {
                        BrandStageLadder(DealPhase.PROPOSAL) {}
                        ExpectedCloseRow(deal(filled)) {}
                        ExpectedCloseRow(deal(ExpectedClose.getDefaultInstance())) {}
                    }
                    if (sheet.value) {
                        ExpectedCloseSheet(
                            ExpectedClosePanelView(1, "deal_wudian", "2027-01-30", filled.basis.quote, LocalDate.of(2026, 12, 14), online = true),
                            object : T1Actions {},
                        )
                    }
                }
            }
        }
        val out = File("build/reports/deal-close").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            sheet.value = false
            compose.waitForIdle()
            capture(out, "deal-$percent")
            sheet.value = true
            compose.waitForIdle()
            capture(out, "sheet-$percent")
        }
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { sheet.value && it.isShowing }?.window?.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            dialog?.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
