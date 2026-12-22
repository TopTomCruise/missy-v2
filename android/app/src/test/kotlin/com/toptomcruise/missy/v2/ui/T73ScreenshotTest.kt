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
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #73 截圖驗收：412dp、100% 與 130% 字級，會後草稿分頁列與一張展開中的卡各一張 PNG（不錄影）。
 * 圖只輸出到 build/reports/ui73/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T73ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.D2)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureDraftTabsAndExpandedCardAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, generation.intValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/ui73").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            val percent = (fontScale * 100).toInt()

            scale.floatValue = fontScale
            current.value = T1StateId.D2
            generation.intValue++
            compose.waitForIdle()
            capture(out, "draft-tabs-$percent")

            current.value = T1StateId.S1
            generation.intValue++
            compose.waitForIdle()
            waitTag("deal-change")
            compose.onNodeWithTag("deal-change").performClick()
            waitTag("brand-picker-search")
            compose.waitForIdle()
            compose.onNodeWithTag("brand-picker-dismiss").performClick()
            compose.onNodeWithTag("deal-new").performClick()
            waitTag("deal-new-panel")
            compose.waitForIdle()
            capture(out, "expanded-card-$percent")
        }
        println("UI73 screenshots: ${out.absolutePath}")
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            10_000,
        )
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "ui73-$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
