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

/**
 * 票 #183 合成截圖：412dp 寬、100% 與 130% 字級，涵蓋設定列 E1/E12、助手六狀態與
 * 錯簽章／讀不到兩個錯誤態、下載與更新兩個說明面板（模擬器 Robolectric，不是真機）。
 * 圖只輸出到 build/reports/call-helper-183/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallHelperScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val state = mutableStateOf(T1StateId.H1)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureCallHelperStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/call-helper-183").apply { mkdirs() }
        val states = listOf(
            T1StateId.H1, T1StateId.H2, T1StateId.H3, T1StateId.H4, T1StateId.H4D,
            T1StateId.H5, T1StateId.H6, T1StateId.H6D, T1StateId.H7, T1StateId.H8,
            T1StateId.H9, T1StateId.H10,
        )
        listOf(1f, 1.3f).forEach { fontScale ->
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            states.forEach { id ->
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                compose.mainClock.advanceTimeBy(600)
                compose.waitForIdle()
                capture(out, "${id.name}-$percent")
            }
        }
        println("Call-helper screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let { dialog ->
                if (dialog.width > 0 && dialog.height > 0) dialog.draw(canvas)
            }
        }
        File(out, "call-helper-$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
