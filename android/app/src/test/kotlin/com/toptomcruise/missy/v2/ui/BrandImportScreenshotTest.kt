package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * 票 #442：貼上、預覽、加入後、讀不了的檔案，360dp 寬、100% 與 130% 字級不截字；
 * 同時輸出對照截圖到 build/reports/brand-import/（不進版控）。名單全是虛構的。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class BrandImportScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val current = mutableStateOf("paste")
    private val generation = mutableIntStateOf(0)

    @Composable
    private fun Page(name: String) {
        when (name) {
            "paste" -> MissyTheme {
                BrandNameSheet(
                    BrandNamePanelView(
                        token = 1,
                        brandId = null,
                        initialName = "山霧美業 陳老闆 11/28 拜訪過\n禾日選物 周店長\n泓宇餐飲 林經理 一月開新店",
                        others = emptyList(),
                        online = true,
                    ),
                    NoActions,
                )
            }
            "unreadable" -> MissyTheme {
                BrandImportScreen(
                    BrandImportView(open = true, error = "讀不了這個檔案。有密碼、壞掉或舊的 .xls，請另存成 .xlsx 或 CSV 再選一次。"),
                    BrandImportActions.None,
                )
            }
            "added" -> T1CatalogApp(T1StateId.K35)
            else -> T1CatalogApp(T1StateId.K34)
        }
    }

    @Test
    fun 百分百字級_貼上_預覽_加入後_讀不了不截字() = captureAll(1f)

    @Test
    fun 一三零字級_貼上_預覽_加入後_讀不了不截字() = captureAll(1.3f)

    private fun captureAll(fontScale: Float) {
        // 面板是另一個視窗，只有系統字級它才吃得到。
        RuntimeEnvironment.setFontScale(fontScale)
        compose.activityRule.scenario.recreate()
        val overflow = mutableListOf<String>()
        compose.setContent {
            CompositionLocalProvider(LocalTextOverflowProbe provides overflow) {
                key(current.value, generation.intValue) { Page(current.value) }
            }
        }
        val out = File("build/reports/brand-import").apply { mkdirs() }
        val percent = (fontScale * 100).toInt()
        show("paste")
        waitTag("import-pick-file")
        capture(out, "1-paste-$percent")
        show("preview")
        waitTag("import-apply")
        capture(out, "2-preview-$percent")
        compose.onNodeWithTag("import-unclear").performClick()
        waitTag("import-unclear-row:39")
        capture(out, "3-preview-unclear-$percent")
        compose.onNodeWithTag("import-row:0").performClick()
        waitTag("import-edit-save")
        compose.onNodeWithTag("import-edit-name").assertIsDisplayed()
        capture(out, "4-edit-$percent")
        show("added")
        waitTag("import-undo")
        capture(out, "5-added-$percent")
        show("unreadable")
        waitTag("import-error")
        capture(out, "6-unreadable-$percent")
        assertEquals("@$percent% 有字被截掉", emptyList<String>(), overflow.distinct())
    }

    private fun show(name: String) {
        current.value = name
        generation.intValue++
        compose.waitForIdle()
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(
            SemanticsMatcher("tag $tag") { it.config.getOrNull(SemanticsProperties.TestTag) == tag },
            10_000,
        )
    }

    /** 底部面板是另一個視窗：有面板時存「頁面＋面板」。 */
    private fun capture(out: File, name: String) {
        compose.waitForIdle()
        val view = compose.activity.window.decorView
        assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
        val sheet = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }?.window?.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread {
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            sheet?.draw(canvas)
        }
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
