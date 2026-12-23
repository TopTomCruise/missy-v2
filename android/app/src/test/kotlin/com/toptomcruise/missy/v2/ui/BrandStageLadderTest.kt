package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #395：進度條與階段名。前三條搬自 V0 `R1BrandUiTest`；升階動畫看實際畫出來的點。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrandStageLadderTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val stage = mutableStateOf(DealPhase.PROSPECT)

    @Test
    fun 提案報價只能在斜線後換行() {
        val label = formatStageLabel(DealPhase.PROPOSAL)
        assertEquals("提案／報價", label.replace("\u2060", ""))
        assertFalse(label.contains("／\u2060"))
        assertTrue(label.contains("報\u2060價"))
    }

    @Test
    fun 畫面上的短標籤和念出來的一樣() {
        DealPhase.entries.forEach { assertEquals(it.label().replace("\u2060", ""), formatStageLabel(it).replace("\u2060", "")) }
    }

    @Test
    fun 進度梯四階_未成交一階都不亮() {
        assertEquals(1, stageLadderIndex(DealPhase.PROPOSAL))
        assertEquals(3, stageLadderIndex(DealPhase.WON))
        assertEquals(-1, stageLadderIndex(DealPhase.LOST))
    }

    /** 那一行字在整塊的語意裡讀不到（照 V0），看進度條有沒有長高。 */
    @Test
    fun 未成交時進度條下面多一行() {
        show(reducedMotion = true)
        val before = ladderHeight()

        moveTo(DealPhase.LOST)
        compose.mainClock.advanceTimeBy(50)
        assertTrue(ladderHeight() > before)
    }

    @Test
    fun 升階時一點一點亮起() {
        show(reducedMotion = false)
        assertEquals(listOf(true, false, false, false), litDots())

        moveTo(DealPhase.WON)
        compose.mainClock.advanceTimeBy(250)
        assertEquals(listOf(true, true, false, false), litDots())
        compose.mainClock.advanceTimeBy(600)
        assertEquals(listOf(true, true, true, true), litDots())
    }

    @Test
    fun 移除動畫時直接到位() {
        show(reducedMotion = true)

        moveTo(DealPhase.WON)
        compose.mainClock.advanceTimeBy(50)
        assertEquals(listOf(true, true, true, true), litDots())
    }

    private fun ladderHeight(): Float {
        compose.waitForIdle()
        return compose.onNodeWithTag("host").fetchSemanticsNode().boundsInWindow.height
    }

    private fun moveTo(next: DealPhase) {
        compose.runOnUiThread { stage.value = next }
        compose.waitForIdle()
    }

    private fun show(reducedMotion: Boolean) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MissyTheme {
                CompositionLocalProvider(LocalMissyReducedMotion provides reducedMotion) {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.testTag("host")) { BrandStageLadder(stage.value) {} }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(50)
    }

    /** 四個點的圓心是不是墨色（沒亮的點圓心是底色）。 */
    private fun litDots(): List<Boolean> {
        compose.waitForIdle()
        val bounds = compose.onNodeWithTag("host").fetchSemanticsNode().boundsInWindow
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val density = view.resources.displayMetrics.density
        // 上緣 8dp 留白 ＋ 14dp 高的點列取中線。
        val y = (bounds.top + 15 * density).toInt()
        return List(4) { index ->
            val x = (bounds.left + bounds.width * (index + 0.5f) / 4).toInt()
            bitmap.getPixel(x, y) == MissyColors.textPrimary.toArgb()
        }
    }
}
