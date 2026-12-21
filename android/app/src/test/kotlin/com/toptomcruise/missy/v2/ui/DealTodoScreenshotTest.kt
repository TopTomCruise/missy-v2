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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 票 #244 截圖驗收：案子頁待辦（S27）、滑動中（S27H）、復原提示（S27U）、
 * 草稿頁已加入清單（D12A），412dp 寬、100% 與 130% 各一張；只輸出到 build/reports/deal-todos-244/。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealTodoScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.S27)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureDealTodoStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, generation.intValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/deal-todos-244").apply { mkdirs() }
        val states = listOf(T1StateId.S27, T1StateId.S27H, T1StateId.S27U, T1StateId.D12A)
        for (id in states) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                current.value = id
                generation.intValue++
                compose.waitForIdle()
                capture(out, "${id.name}-${(fontScale * 100).toInt()}")
            }
        }
        println("Deal todo screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
