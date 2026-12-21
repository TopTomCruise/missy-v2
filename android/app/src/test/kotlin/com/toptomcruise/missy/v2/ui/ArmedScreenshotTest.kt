package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #257：待錄頁 B4、B5、B13 與首頁 A1、A2 的 412dp × 100%／130% 截圖（只放 build/）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ArmedScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.ARM_A1)
    private val scale = mutableFloatStateOf(1f)

    @Test
    fun captureArmedStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                T1CatalogApp(state.value)
            }
        }
        val out = File("build/reports/armed-257").apply { mkdirs() }
        listOf(T1StateId.ARM_A1, T1StateId.ARM_A2, T1StateId.ARM_B4, T1StateId.ARM_B5, T1StateId.ARM_B13).forEach { id ->
            state.value = id
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                shadowOf(Looper.getMainLooper()).idle()
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("${id.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                val name = when (id) {
                    T1StateId.ARM_A1 -> "A1"
                    T1StateId.ARM_A2 -> "A2"
                    T1StateId.ARM_B4 -> "B4"
                    T1StateId.ARM_B5 -> "B5"
                    T1StateId.ARM_B13 -> "B13"
                    else -> id.name
                }
                File(out, "$name-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
        listOf("A1", "A2", "B4", "B5", "B13").forEach { name ->
            listOf("100", "130").forEach { size -> assertTrue("$name-$size.png 沒有產生", File(out, "$name-$size.png").isFile) }
        }
        println("Armed screenshots: ${out.absolutePath}")
    }

    @Test
    fun captureJudgementStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                T1CatalogApp(state.value)
            }
        }
        val out = File("build/reports/armed-258").apply { mkdirs() }
        listOf(T1StateId.ARM_B2, T1StateId.ARM_B4, T1StateId.ARM_B12).forEach { id ->
            state.value = id
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                shadowOf(Looper.getMainLooper()).idle()
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("${id.name} 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                val name = when (id) {
                    T1StateId.ARM_B2 -> "B2"
                    T1StateId.ARM_B4 -> "B4"
                    T1StateId.ARM_B12 -> "B12"
                    else -> id.name
                }
                File(out, "$name-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                }
            }
        }
        listOf("B2", "B4", "B12").forEach { name ->
            listOf("100", "130").forEach { size -> assertTrue("$name-$size.png 沒有產生", File(out, "$name-$size.png").isFile) }
        }
        println("Armed judgement screenshots: ${out.absolutePath}")
    }
}
