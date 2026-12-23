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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * 票 #411：360dp 寬、100% 與 130% 字級下的 MEDDIC 小蛇卡、六格與來源面板；
 * 同時輸出對照截圖到 build/reports/deal-meddic/（不進版控）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DealMeddicScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf(T1StateId.K33)
    private val scale = mutableFloatStateOf(1f)
    private val generation = mutableIntStateOf(0)

    @Test
    fun 三六零寬_百分百與一三零字級_小蛇卡六格與來源不截字() {
        val overflow = mutableListOf<String>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, scale.floatValue),
                LocalTextOverflowProbe provides overflow,
            ) {
                key(current.value, generation.intValue) { T1CatalogApp(current.value) }
            }
        }
        val out = File("build/reports/deal-meddic").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            val percent = (fontScale * 100).toInt()
            show(T1StateId.S9, fontScale)
            waitTag("deal-meddic")
            capture(out, "card-$percent")
            compose.onNodeWithTag("deal-meddic").performClick()
            waitTag("meddic-cell-C")
            // 剛展開的缺口框只亮 1.2 秒，截圖要的是平常的樣子。
            compose.mainClock.advanceTimeBy(2_000)
            capture(out, "cells-$percent")
            compose.onNodeWithTag("meddic-cell-E").performClick()
            waitTag("meddic-source-draft_meddic_10")
            capture(out, "sources-$percent")
            assertEquals("@$percent% 截字或拆詞", emptyList<String>(), overflow.distinct())
        }
    }

    private fun show(id: T1StateId, fontScale: Float) {
        scale.floatValue = fontScale
        current.value = id
        generation.intValue++
        compose.waitForIdle()
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            10_000,
        )
    }

    /** 底部面板是另一個視窗：有面板時多存一張「頁面＋面板」。 */
    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        save(out, name, view.width, view.height) { view.draw(it) }
        val sheet = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView ?: return
        save(out, "$name-sheet", view.width, view.height) {
            view.draw(it)
            sheet.draw(it)
        }
    }

    private fun save(out: File, name: String, width: Int, height: Int, draw: (Canvas) -> Unit) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { draw(Canvas(bitmap)) }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
