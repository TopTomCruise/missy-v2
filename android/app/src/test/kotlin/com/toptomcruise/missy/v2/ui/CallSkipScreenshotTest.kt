package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #339 合成截圖：412×915dp、100% 與 130% 字級的全部略過狀態（含底部提示面板）。
 * 只輸出 PNG 到 android/app/build/reports/call-skip-339/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallSkipScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.SKIP_A2)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureSkipStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/call-skip-339").apply { mkdirs() }
        T1StateId.entries.filter { it.group == SKIP_CATALOG_GROUP }.forEach { id ->
            listOf(1f, 1.3f).forEach { fontScale ->
                ShadowDialog.reset()
                scale.floatValue = fontScale
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                // 「略過 N 通」在首頁最下面：捲到底才拍得到。
                if (id in listOf(T1StateId.SKIP_A2, T1StateId.SKIP_A3, T1StateId.SKIP_A4)) {
                    compose.onNodeWithTag("skipped-entry").performScrollTo().assertIsDisplayed()
                    compose.waitForIdle()
                }
                // 通話自動錄音頁的清單在最下面。
                if (id == T1StateId.SKIP_R2) {
                    compose.onNodeWithTag("skip-rules").performScrollTo().assertIsDisplayed()
                    compose.waitForIdle()
                }
                val view = compose.activity.window.decorView
                assertTrue("$id 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
                compose.runOnUiThread {
                    val canvas = Canvas(bitmap)
                    view.draw(canvas)
                    // 底部面板是另一個視窗：疊在主畫面上。
                    if (dialog != null) {
                        canvas.translate(0f, (view.height - dialog.height).toFloat())
                        dialog.draw(canvas)
                    }
                }
                val file = File(out, "${id.name}-${(fontScale * 100).toInt()}.png")
                file.outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
            }
        }
    }

    /** 票 #548 合成截圖：設定「通話自動錄音」頁的「已略過的通話」入口，以及只有短通話時的首頁底部（100%／130%）。 */
    @Test
    fun captureShortCallHomeAndSettingsEntryAt100And130() {
        val currentUi = mutableStateOf(catalogUi(T1StateId.H8))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(generation.intValue) { T1CatalogScreen(currentUi.value) }
            }
        }
        val out = File("build/reports/short-call-home-548").apply { mkdirs() }
        val homeOnlyShort = catalogUi(T1StateId.D1).let { it.copy(home = it.home.copy(skippedCount = 0)) }
        listOf(1f, 1.3f).forEach { fontScale ->
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale

            listOf(
                "settings-entry-empty" to catalogUi(T1StateId.H8),
                "settings-entry-rules" to catalogUi(T1StateId.SKIP_R2),
            ).forEach { (name, ui) ->
                ShadowDialog.reset()
                currentUi.value = ui
                generation.intValue++
                compose.waitForIdle()
                compose.onNodeWithTag("call-helper-skipped").performScrollTo().assertIsDisplayed()
                compose.waitForIdle()
                captureView(File(out, "$name-$percent.png"))
            }

            ShadowDialog.reset()
            currentUi.value = homeOnlyShort
            generation.intValue++
            compose.waitForIdle()
            compose.onAllNodes(hasTestTag("skipped-entry")).assertCountEquals(0)
            repeat(3) {
                compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                    .performTouchInput { swipeUp() }
                compose.waitForIdle()
            }
            captureView(File(out, "short-call-home-$percent.png"))
        }
    }

    private fun captureView(file: File) {
        val view = compose.activity.window.decorView
        assertTrue("${file.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        file.outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
    }
}
