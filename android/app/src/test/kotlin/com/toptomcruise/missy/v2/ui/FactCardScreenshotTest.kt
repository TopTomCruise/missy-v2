package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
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
 * 票 #58 截圖驗收：412dp 寬、100% 與 130% 字級，
 * 已確認（S9C）、希望（S9）、稍後中（S9L）、失敗（S9F）四種狀態各一張 PNG（不錄影）。
 * 同時開 LocalTextOverflowProbe，任何文字被截斷就失敗。圖輸出到 build/reports/hope-58/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class FactCardScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.S9C)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)
    private val overflow = mutableStateListOf<String>()

    @Test
    fun captureConfirmedHopeSnoozedFailedAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale.floatValue),
                LocalTextOverflowProbe provides overflow,
            ) {
                key(current.value, generation.intValue) {
                    T1CatalogScreen(catalogUi(current.value), testTag = "hope-58-shot")
                }
            }
        }
        val out = File("build/reports/hope-58").apply { mkdirs() }
        val states = listOf(
            "confirmed" to T1StateId.S9C,
            "hope" to T1StateId.S9,
            "snoozed" to T1StateId.S9L,
            "failed" to T1StateId.S9F,
        )
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            for ((name, id) in states) {
                overflow.clear()
                current.value = id
                generation.intValue++
                compose.waitForIdle()
                assertTrue("$name @$percent 有文字被截斷：${overflow.joinToString(" | ")}", overflow.isEmpty())
                capture(out, "$name-$percent")
            }
        }
        println("Fact card screenshots: ${out.absolutePath}")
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
