package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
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

/** 票 #185 截圖自查：C10–C13 在 412dp 寬、100% 與 130% 字級（只放 build/，不進版控）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CalendarScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val state = mutableStateOf(T1StateId.CAL10)

    @Test
    fun captureCalendarSettingsStates() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, scale.floatValue) {
                    T1CatalogScreen(ui = catalogUi(state.value), testTag = "shot:${state.value.name}")
                }
            }
        }
        val out = File("build/reports/calendar-185").apply { mkdirs() }
        val states = listOf(
            T1StateId.CAL10 to "C10",
            T1StateId.CAL11 to "C11",
            T1StateId.CAL12 to "C12",
            T1StateId.CAL13 to "C13",
        )
        states.forEach { (id, name) ->
            listOf(1f, 1.3f).forEach { fontScale ->
                state.value = id
                scale.floatValue = fontScale
                compose.waitForIdle()
                capture(out, "$name-${(fontScale * 100).toInt()}")
            }
        }
        states.forEach { (_, name) ->
            assertTrue("${name}-100.png 沒有產生", File(out, "$name-100.png").isFile)
            assertTrue("${name}-130.png 沒有產生", File(out, "$name-130.png").isFile)
        }
        println("Calendar screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}
