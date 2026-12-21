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

/**
 * 票 #233 合成截圖：412dp、100% 與 130% 字級的草稿卡（D1B）與草稿頁（D2B）「可能是私人」標記。
 * 只輸出 PNG 到 android/app/build/reports/call-judgement-233/，不錄影、不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallJudgementScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.D1B)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun capturePersonalBadgeAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/call-judgement-233").apply { mkdirs() }
        listOf(
            T1StateId.D1B to "draft-card-personal",
            T1StateId.D2B to "draft-page-personal",
        ).forEach { (id, name) ->
            listOf(1f, 1.3f).forEach { fontScale ->
                scale.floatValue = fontScale
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                val view = compose.activity.window.decorView
                assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                val file = File(out, "$name-${(fontScale * 100).toInt()}.png")
                file.outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
            }
        }
        println("Call judgement screenshots: ${out.absolutePath}")
    }
}
