package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #74 截圖驗收：412dp、100% 字級，每條共享路徑過場中途一張 PNG（Compose 測試截圖，不錄影）。
 * 圖只輸出到 build/reports/ui74/，再複製到 ui74-shots/，不進版控。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T74ScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1Ui())
    private val driver = Driver(state)
    private val brandPage = catalogUi(T1StateId.S4).brandPage!!

    private fun render(ui: T1Ui) {
        state.value = ui
        compose.setContent { T1CatalogScreen(state.value, actions = driver) }
        compose.waitForIdle()
    }

    private fun advanceMid(frames: Int = 7) {
        compose.waitForIdle()
        repeat(frames) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val out = File("build/reports/ui74").apply { mkdirs() }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }

    @Test
    fun homeToBrandMid() {
        render(catalogUi(T1StateId.D1).copy(brandPage = brandPage))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("nav-brands").performClick()
        advanceMid()
        capture("ui74-home-brand-mid")
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun brandToHomeMid() {
        render(catalogUi(T1StateId.D1).copy(screen = T1Screen.Brand, brandPage = brandPage))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("nav-next").performClick()
        advanceMid()
        capture("ui74-brand-home-mid")
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun draftToBrandMid() {
        render(catalogUi(T1StateId.S2).copy(brandPage = brandPage))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("deal-open-brand").performClick()
        advanceMid()
        capture("ui74-draft-brand-mid")
        compose.mainClock.autoAdvance = true
    }

    private class Driver(private val state: MutableState<T1Ui>) : T1Actions {
        override fun openDraftById(draftId: String, tab: DraftTab) {
            state.value = state.value.copy(screen = T1Screen.Draft, tab = tab)
        }

        override fun backHome() {
            state.value = state.value.copy(screen = T1Screen.Home)
        }

        override fun openBrand(brandId: String) {
            state.value = state.value.copy(screen = T1Screen.Brand)
        }

        override fun openBrands() {
            state.value = state.value.copy(screen = T1Screen.Brand)
        }
    }
}
