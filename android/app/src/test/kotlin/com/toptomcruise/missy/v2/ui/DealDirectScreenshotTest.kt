package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #509：360×800、100% 與 130% 的草稿頁與商機頁截圖（輸出到 build/reports/deal-direct-509）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealDirectScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val state = mutableFloatStateOf(0f)

    private fun texts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.children.flatMap { texts(it) }

    private fun capture(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val out = File("build/reports/deal-direct-509").apply { mkdirs() }

    private fun setCatalog(id: T1StateId) {
        state.floatValue = id.ordinal.toFloat()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme { key(state.floatValue, scale.floatValue) { T1CatalogApp(id) } }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun 草稿頁_百分百與一三零字級_首屏仍看得到結論開頭() {
        scale.floatValue = 1f
        setCatalog(T1StateId.S5)
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            if (fontScale == 1f) {
                val conclusion = compose.onNode(
                    androidx.compose.ui.test.SemanticsMatcher("結論開頭在首屏") { node ->
                        node.config.getOrNull(SemanticsProperties.Text).orEmpty()
                            .any { it.text.startsWith("先以兩家旗艦門市導入") }
                    },
                ).fetchSemanticsNode()
                val view = compose.activity.window.decorView
                assertTrue(
                    "360×800 首屏要看得到結論開頭（top=${conclusion.boundsInRoot.top}, height=${view.height}）",
                    conclusion.boundsInRoot.top < view.height && conclusion.boundsInRoot.bottom > 0f,
                )
            }
            capture("draft-direct-${(fontScale * 100).toInt()}.png")
            if (fontScale == 1f) {
                compose.onNodeWithTag("draft-auto-expand").performScrollTo()
                compose.onNodeWithTag("draft-auto-expand").performClick()
                compose.waitForIdle()
                capture("draft-direct-details-100.png")
                compose.onNodeWithTag("draft-auto-fields").performScrollTo()
                compose.waitForIdle()
                capture("draft-direct-fields-100.png")
            }
        }
    }

    @Test
    fun 商機頁_平常的樣子_百分百與一三零字級() {
        scale.floatValue = 1f
        setCatalog(T1StateId.S38)
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            capture("deal-normal-${(fontScale * 100).toInt()}.png")
            compose.onNodeWithTag("deal-progress").performScrollTo()
            compose.waitForIdle()
            capture("deal-normal-progress-${(fontScale * 100).toInt()}.png")
        }
    }

    @Test
    fun 商機頁_點開一項看原話與復原_百分百與一三零字級() {
        scale.floatValue = 1f
        setCatalog(T1StateId.S38)
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            compose.onNodeWithTag("progress-section-toggle").performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("progress-missy:payment_terms").performScrollTo()
            compose.onNodeWithTag("progress-missy:payment_terms").performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("auto-basis:progress:payment_terms").performScrollTo()
            compose.waitForIdle()
            capture("deal-item-${(fontScale * 100).toInt()}.png")
        }
    }

    @Test
    fun 商機頁_有一項等他決定_百分百與一三零字級() {
        scale.floatValue = 1f
        setCatalog(T1StateId.S39)
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            compose.onNodeWithTag("stage-auto-decision").performScrollTo()
            compose.waitForIdle()
            capture("deal-pending-${(fontScale * 100).toInt()}.png")
        }
    }
}
