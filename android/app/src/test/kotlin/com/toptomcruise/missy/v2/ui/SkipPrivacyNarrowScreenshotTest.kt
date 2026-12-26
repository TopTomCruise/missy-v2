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

/** 票 #477：360dp 窄螢幕、100% 與 130% 截圖。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SkipPrivacyNarrowScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.SKIP_B2)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureNarrowSkipStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/skip-privacy-477-360").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            listOf(T1StateId.SKIP_B2, T1StateId.SKIP_B3, T1StateId.SKIP_B12, T1StateId.SKIP_R1, T1StateId.SKIP_R2)
                .forEach { id ->
                    state.value = id
                    generation.intValue++
                    compose.waitForIdle()
                    if (id in setOf(T1StateId.SKIP_B3, T1StateId.SKIP_R1, T1StateId.SKIP_R2)) {
                        compose.onNodeWithTag("skip-rules").performScrollTo()
                        compose.waitForIdle()
                    }
                    val view = compose.activity.window.decorView
                    assertTrue(view.width > 0 && view.height > 0)
                    val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                    compose.runOnUiThread { view.draw(Canvas(bitmap)) }
                    File(out, "${id.name}-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
                    }
                }
        }
        println("Skip privacy narrow screenshots: ${out.absolutePath}")
    }
}
