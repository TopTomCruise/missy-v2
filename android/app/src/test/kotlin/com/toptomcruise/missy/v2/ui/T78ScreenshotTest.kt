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
 * 票 #78 截圖：412dp、100% 與 130% 字級，草稿卡收合、逐項處理第 1 件、待辦卡各一張 PNG（不錄影）。
 * 排序清單畫面在 App 尚不存在，故無截圖。圖只輸出到 build/reports/ui78/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T78ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.D1)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureDraftCollapsedPagerFirstAndTodoCardAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, scale.floatValue, generation.intValue) {
                    T1CatalogScreen(catalogUi(current.value), testTag = "ui78-shot")
                }
            }
        }
        val out = File("build/reports/ui78").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale

            // 草稿卡收合（首頁 D1）
            GestureNudgeMemory.resetForTest()
            current.value = T1StateId.D1
            generation.intValue++
            compose.waitForIdle()
            capture(out, "ui78-draft-collapsed-$percent")

            // 逐項處理第 1 件
            current.value = T1StateId.FP
            generation.intValue++
            compose.waitForIdle()
            capture(out, "ui78-pager-first-$percent")

            // 待辦卡（等首次輕推播完回到原位）
            current.value = T1StateId.D5
            generation.intValue++
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(2_000)
            compose.waitForIdle()
            capture(out, "ui78-todo-card-$percent")
        }
        println("UI78 screenshots: ${out.absolutePath}")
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
