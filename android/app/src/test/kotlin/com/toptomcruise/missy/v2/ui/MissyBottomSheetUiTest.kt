package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #72 面板驗收：長內容＋130% 字級時主要按鈕仍在畫面內、可按。
 * 走真正的 T1CatalogScreen（D14 寄出核對面板），不是只擺示意元件。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MissyBottomSheetUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Actions : T1Actions {
        var sends = 0
        override fun confirmSend() { sends++ }
    }

    private fun longReviewUi(): T1Ui {
        val ui = catalogUi(T1StateId.D14)
        val draft = requireNotNull(ui.draft)
        val letters = draft.letters.map { letter ->
            letter.copy(
                paragraphs = List(30) { index ->
                    ParagraphView(
                        "第 ${index + 1} 段核對內容：先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入，下週三再對欄位與導入起始日。",
                        null,
                    )
                },
            )
        }
        return ui.copy(draft = draft.copy(letters = letters))
    }

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        values.any { it.replace("\u2060", "").contains(text) }
    }

    @Test
    fun longReviewSheetKeepsPrimaryButtonOnScreenAndClickableAt130() {
        val actions = Actions()
        val ui = longReviewUi()
        // 面板是另一個視窗；用系統資源字級，Dialog 內才真的套到 130%（不是繼承呼叫端的 CompositionLocal）。
        val resources = compose.activity.resources
        resources.configuration.fontScale = 1.3f
        resources.displayMetrics.scaledDensity = resources.displayMetrics.density * 1.3f
        resources.updateConfiguration(resources.configuration, resources.displayMetrics)
        compose.setContent { T1CatalogScreen(ui, actions = actions) }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(600)
        compose.waitForIdle()

        val title = compose.onNode(hasTextPart("寄出這封信？")).fetchSemanticsNode().boundsInRoot
        assertTrue("面板標題要套用 130% 字級：height=${title.height}", title.height > 26f * 1.2f * resources.displayMetrics.density)
        val primary = compose.onNode(hasTextPart("確認寄出") and hasClickAction())
        primary.assertIsDisplayed()
        primary.assertIsEnabled()
        primary.performClick()
        compose.waitForIdle()
        assertEquals("主要按鈕要真的可點", 1, actions.sends)
    }
}
