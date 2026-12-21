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

/** 票 #232：C4、C5、C6、C9、C10 對應畫面 100% 與 130% 截圖（412dp 寬），不錄影、不進版控。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallBrandScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.CALL_C4)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureCallBrandStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/call-brand-232").apply { mkdirs() }
        listOf(
            T1StateId.CALL_C4 to "C4",
            T1StateId.CALL_C5 to "C5",
            T1StateId.CALL_C6 to "C6",
            T1StateId.CALL_C9 to "C9",
            T1StateId.CALL_C10 to "C10",
        ).forEach { (id, name) ->
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
        }
        println("Call brand screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面要有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
        if (dialog != null && dialog.width > 0 && dialog.height > 0) {
            val sheet = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread {
                val canvas = Canvas(sheet)
                view.draw(canvas)
                dialog.draw(canvas)
            }
            File(out, "$name-sheet.png").outputStream().use { stream -> sheet.compress(Bitmap.CompressFormat.PNG, 100, stream) }
        }
    }
}
