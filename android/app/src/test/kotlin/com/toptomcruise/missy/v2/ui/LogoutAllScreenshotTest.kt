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
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** 412dp 寬、100% 與 130% 字級：設定頁與登出所有裝置確認面板截圖（不錄影）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class LogoutAllScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)
    private val sheet = mutableStateOf(false)

    @Test
    fun captureSettingsAndLogoutAllConfirm() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(scale.floatValue, sheet.value) {
                    T1CatalogScreen(
                        T1Ui(
                            screen = T1Screen.Settings,
                            home = HomeView(signedIn = true, loaded = true),
                            settings = SettingsView(logoutAllConfirmVisible = sheet.value),
                        ),
                    )
                }
            }
        }
        val out = File("build/reports/logout-all").apply { mkdirs() }
        listOf(1f, 1.3f).forEach { fontScale ->
            val suffix = (fontScale * 100).toInt()
            scale.floatValue = fontScale
            sheet.value = false
            capture(out, "settings-$suffix")
            sheet.value = true
            capture(out, "logout-all-confirm-$suffix")
        }
        println("Logout-all screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 沒有畫面", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView?.let { dialog ->
                if (dialog.width > 0 && dialog.height > 0) dialog.draw(canvas)
            }
        }
        File(out, "$name.png").outputStream().use { stream -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream) }
    }
}
