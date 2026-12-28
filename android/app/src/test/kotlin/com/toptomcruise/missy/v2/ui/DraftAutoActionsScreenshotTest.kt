package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 票 #508：360dp、100% 與 130% 字級的「Missy 直接歸到＋加入待辦＋逐項／全部復原」截圖（輸出到 build/reports/draft-auto-508）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftAutoActionsScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val scale = mutableFloatStateOf(1f)

    @Test
    fun 自動歸案與待辦_百分百與一三零字級() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                MissyTheme {
                    key(scale.floatValue) { T1CatalogApp(T1StateId.S5) }
                }
            }
        }
        val out = File("build/reports/draft-auto-508").apply { mkdirs() }
        for (fontScale in listOf(1f, 1.3f)) {
            scale.floatValue = fontScale
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            assertTrue("畫面還沒有尺寸", view.width > 0 && view.height > 0)
            if (fontScale == 1f) {
                val conclusion = compose.onNode(
                    androidx.compose.ui.test.SemanticsMatcher("結論開頭在首屏") { node ->
                        node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty()
                            .any { it.text.startsWith("先以兩家旗艦門市導入") }
                    },
                ).fetchSemanticsNode()
                assertTrue(
                    "360×800 首屏要看得到結論開頭（top=${conclusion.boundsInRoot.top}, height=${view.height}）",
                    conclusion.boundsInRoot.top < view.height && conclusion.boundsInRoot.bottom > 0f,
                )
                fun texts(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
                    node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text).orEmpty().map { it.text } +
                        node.children.flatMap { texts(it) }
                val allTexts = texts(compose.onRoot(useUnmergedTree = true).fetchSemanticsNode())
                    .map { it.replace("\u2060", "").replace('\u00A0', ' ') }
                val added = allTexts.any { it.contains("4 件已加入") }
                val pending = allTexts.any { it.contains("1 件待確認") }
                assertTrue("摘要要一眼看到 4 件已加入與 1 件待確認：$allTexts", added && pending)
            }
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(bitmap)) }
            File(out, "draft-auto-${(fontScale * 100).toInt()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        // 展開細節：看得到逐件復原、復原歸屬與全部復原分開，以及每件歸到哪個商機。
        scale.floatValue = 1f
        compose.waitForIdle()
        compose.onNodeWithTag("draft-auto-expand").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("draft-auto-undo-all").performScrollTo()
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(out, "draft-auto-details-100.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
