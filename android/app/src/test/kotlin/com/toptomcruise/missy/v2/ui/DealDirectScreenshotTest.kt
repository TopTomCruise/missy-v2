package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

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
    private val stageSheetOpen = mutableStateOf(false)

    private fun texts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            node.children.flatMap { texts(it) }

    private fun setFontScale(fontScale: Float) {
        scale.floatValue = fontScale
        compose.runOnUiThread {
            val config = Configuration(compose.activity.resources.configuration)
            config.fontScale = fontScale
            @Suppress("DEPRECATION")
            compose.activity.resources.updateConfiguration(config, compose.activity.resources.displayMetrics)
        }
        compose.waitForIdle()
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            10_000,
        )
    }

    private fun capture(name: String, includeSheet: Boolean = false) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            if (includeSheet) {
                ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
            }
        }
        File(out, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val out = File("build/reports/deal-direct-509").apply { mkdirs() }

    private fun setCatalog(id: T1StateId) {
        state.floatValue = id.ordinal.toFloat()
        stageSheetOpen.value = false
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(state.floatValue, scale.floatValue, stageSheetOpen.value) {
                        val base = catalogUi(id)
                        val ui = if (stageSheetOpen.value && base.dealPage != null) {
                            base.copy(
                                dealStagePanel = DealStagePanelView(
                                    token = 1,
                                    dealId = base.dealPage.dealId,
                                    current = base.dealPage.stage,
                                    online = true,
                                ),
                            )
                        } else {
                            base
                        }
                        T1CatalogScreen(ui)
                    }
                }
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
        setFontScale(1f)
        setCatalog(T1StateId.S38)
        for (fontScale in listOf(1f, 1.3f)) {
            stageSheetOpen.value = false
            setFontScale(fontScale)
            assertEquals(
                "票 #543：商機頁不再有推進清單",
                0,
                compose.onAllNodes(SemanticsMatcher("deal-progress") { it.config.getOrNull(SemanticsProperties.TestTag) == "deal-progress" })
                    .fetchSemanticsNodes().size,
            )
            capture("deal-normal-${(fontScale * 100).toInt()}.png")
            stageSheetOpen.value = true
            compose.waitForIdle()
            waitTag("stage-recorded-items")
            capture("deal-normal-progress-${(fontScale * 100).toInt()}.png", includeSheet = true)
            stageSheetOpen.value = false
            compose.waitForIdle()
        }
    }

    @Test
    fun 商機頁_點開一項看原話與復原_百分百與一三零字級() {
        setFontScale(1f)
        setCatalog(T1StateId.S38)
        for (fontScale in listOf(1f, 1.3f)) {
            stageSheetOpen.value = true
            setFontScale(fontScale)
            waitTag("stage-recorded-auto:payment_terms")
            compose.onNodeWithTag("stage-recorded-auto:payment_terms").performScrollTo().performClick()
            waitTag("auto-basis:stage-recorded:payment_terms")
            compose.onNodeWithTag("auto-basis:stage-recorded:payment_terms").performScrollTo()
            capture("deal-item-${(fontScale * 100).toInt()}.png", includeSheet = true)
            stageSheetOpen.value = false
            compose.waitForIdle()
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
