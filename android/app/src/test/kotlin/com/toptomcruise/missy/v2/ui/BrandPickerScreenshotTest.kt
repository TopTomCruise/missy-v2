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
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** 票 #245：搜尋中、新增列、已有同名、名稱不合格、沒網路，412dp 寬 100% 與 130% 截圖（不錄影）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class BrandPickerScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.S3Q)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun captureBrandPickerStatesAt100And130() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(current.value, generation.intValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/brand-picker-245").apply { mkdirs() }
        val states = listOf(
            T1StateId.S3Q, T1StateId.S3A, T1StateId.S3N, T1StateId.S3I, T1StateId.S3O,
        )
        for (id in states) {
            for (fontScale in listOf(1f, 1.3f)) {
                scale.floatValue = fontScale
                current.value = id
                generation.intValue++
                compose.waitUntilAtLeastOneExists(
                    SemanticsMatcher("tag brand-picker-search") {
                        it.config.getOrNull(SemanticsProperties.TestTag) == "brand-picker-search"
                    },
                    10_000,
                )
                compose.waitForIdle()
                capture(out, "${id.name}-${(fontScale * 100).toInt()}")
            }
        }
        println("Brand picker screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面寬高要大於 0", view.width > 0 && view.height > 0)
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
