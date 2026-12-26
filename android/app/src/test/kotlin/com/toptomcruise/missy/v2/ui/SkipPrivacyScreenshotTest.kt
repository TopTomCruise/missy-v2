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
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

/** 票 #477：412dp 核定稿狀態、同名面板與取消確認，100% 與 130% 截圖。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SkipPrivacyScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.SKIP_B2)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureSkipPrivacyStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/skip-privacy-477").apply { mkdirs() }
        val states = listOf(
            T1StateId.SKIP_B1, T1StateId.SKIP_B2, T1StateId.SKIP_B3, T1StateId.SKIP_B5,
            T1StateId.SKIP_B7, T1StateId.SKIP_B9, T1StateId.SKIP_B10, T1StateId.SKIP_B11,
            T1StateId.SKIP_B12, T1StateId.SKIP_R1, T1StateId.SKIP_R2,
        )
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            states.forEach { id ->
                ShadowDialog.reset()
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                if (id in setOf(T1StateId.SKIP_B3, T1StateId.SKIP_R1, T1StateId.SKIP_R2)) {
                    compose.onNodeWithTag("skip-rules").performScrollTo()
                    compose.waitForIdle()
                }
                capture(out, "${id.name}-${(fontScale * 100).toInt()}")
            }
        }

        // B12 點第二張同名卡 → 留稱呼面板。
        scale.floatValue = 1f
        state.value = T1StateId.SKIP_B12
        generation.intValue++
        compose.waitForIdle()
        compose.onNodeWithTag("skip-always:c12").performScrollTo().performClick()
        compose.waitForIdle()
        capture(out, "C7-label-sheet-100")
        captureDialog(out, "C7-label-sheet-100-dialog")

        // R1 點未命名號碼取消 → 取消確認面板。
        ShadowDialog.reset()
        state.value = T1StateId.SKIP_R1
        generation.intValue++
        compose.waitForIdle()
        compose.onNodeWithTag("skip-rules").performScrollTo()
        compose.onNodeWithTag("skip-rule-cancel:rb").performClick()
        compose.waitForIdle()
        capture(out, "C5-cancel-sheet-100")
        captureDialog(out, "C5-cancel-sheet-100-dialog")
        println("Skip privacy screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面寬高要 > 0", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
            if (dialog != null) {
                canvas.translate(0f, (view.height - dialog.height).toFloat())
                dialog.draw(canvas)
            }
        }
        File(out, "$name.png").outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
    }

    private fun captureDialog(out: File, name: String) {
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView ?: return
        val bitmap = Bitmap.createBitmap(dialog.width, dialog.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { dialog.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
    }
}
