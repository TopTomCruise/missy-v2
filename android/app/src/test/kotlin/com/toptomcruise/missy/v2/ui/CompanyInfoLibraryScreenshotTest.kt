package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** 票 #526：公司資料頁各狀態在 360dp、100%／130% 字級各拍一張。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CompanyInfoLibraryScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.CI_LIST)
    private val generation = mutableIntStateOf(0)
    private val out = File("build/reports/company-info-526")

    @Test
    fun captureAt100() = captureAll(1f)

    @Test
    fun captureAt130() = captureAll(1.3f)

    private fun captureAll(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        compose.setContent { key(state.value, generation.intValue) { T1CatalogApp(state.value) } }
        out.mkdirs()
        val percent = (fontScale * 100).toInt()
        T1StateId.entries.filter { it.group == COMPANY_INFO_CATALOG_GROUP }.forEach { id ->
            state.value = id
            generation.intValue++
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(600)
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread {
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.draw(canvas)
            }
            File(out, "${id.name.removePrefix("CI_").lowercase()}-$percent.png")
                .outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
