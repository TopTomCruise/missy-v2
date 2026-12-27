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
import androidx.compose.ui.test.performClick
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
import org.robolectric.shadows.ShadowDialog

/** 票 #484：412dp 與 360dp、100%／130% 字級的草稿刪除畫面截圖（輸出到 build/reports）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
open class DraftDeleteScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val state = mutableStateOf(T1StateId.D1)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    open fun captureDraftDeleteStatesAt100And130() {
        captureAll("draft-delete-484")
    }

    protected fun captureAll(folder: String) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                key(state.value, generation.intValue) { T1CatalogApp(state.value) }
            }
        }
        val out = File("build/reports/$folder").apply { mkdirs() }
        val states = listOf(
            T1StateId.D1, T1StateId.D1B, T1StateId.D2, T1StateId.D2B,
            T1StateId.D2D, T1StateId.D2M, T1StateId.SKIP_D2, T1StateId.SKIP_D3,
            T1StateId.SKIP_D4, T1StateId.SKIP_D5, T1StateId.SKIP_D8,
        )
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            states.forEach { id ->
                ShadowDialog.reset()
                state.value = id
                generation.intValue++
                compose.waitForIdle()
                if (id in setOf(T1StateId.D1, T1StateId.D1B)) {
                    compose.onNodeWithTag("draft-card-delete:${catalogUi(id).home.drafts.first().draftId}")
                        .performScrollTo()
                    compose.waitForIdle()
                }
                capture(out, "${id.name}-${(fontScale * 100).toInt()}")
            }
        }
        // 截一張面板剛打開的真實狀態（不只是目錄預開）
        scale.floatValue = 1f
        ShadowDialog.reset()
        state.value = T1StateId.D2M
        generation.intValue++
        compose.waitForIdle()
        captureDialog(out, "D2M-dialog-100")
        println("Draft delete screenshots: ${out.absolutePath}")
    }

    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 截圖尺寸 > 0", view.width > 0 && view.height > 0)
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
            if (dialog != null && dialog.width > 0 && dialog.height > 0) {
                canvas.translate(0f, (view.height - dialog.height).toFloat())
                dialog.draw(canvas)
            }
        }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }

    private fun captureDialog(out: File, name: String) {
        val dialog = requireNotNull(ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView) {
            "$name 預期刪除確認面板，但對話框沒有出現"
        }
        assertTrue("$name 對話框大小 > 0", dialog.width > 0 && dialog.height > 0)
        val bitmap = Bitmap.createBitmap(dialog.width, dialog.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { dialog.draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
    }
}

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftDeleteNarrowScreenshotTest : DraftDeleteScreenshotTest() {
    override fun captureDraftDeleteStatesAt100And130() {
        captureAll("draft-delete-484-360")
    }
}
