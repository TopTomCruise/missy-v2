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
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #72 面板驗收：長內容＋130% 字級時主要按鈕仍在畫面內、可按。
 * 走真正的 ReviewSheet 面板元件（Ticket #145 拿掉寄出入口後，面板保留給 T3，不再由 catalog 狀態開）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MissyBottomSheetUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun longReviewLetter(): LetterView {
        val ui = catalogUi(T1StateId.D7)
        val draft = requireNotNull(ui.draft)
        val letter = draft.letters.first { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }
        return letter.copy(
            paragraphs = List(30) { index ->
                ParagraphView(
                    "第 ${index + 1} 段核對內容：先以兩家旗艦門市導入，商品主檔由我們遠端協助匯入，下週三再對欄位與導入起始日。",
                    null,
                )
            },
        )
    }

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        values.any { it.replace("\u2060", "").contains(text) }
    }

    @Test
    fun longReviewSheetKeepsPrimaryButtonOnScreenAndClickableAt130() {
        var sends = 0
        val letter = longReviewLetter()
        // 面板是另一個視窗；用系統資源字級，Dialog 內才真的套到 130%（不是繼承呼叫端的 CompositionLocal）。
        val resources = compose.activity.resources
        resources.configuration.fontScale = 1.3f
        resources.displayMetrics.scaledDensity = resources.displayMetrics.density * 1.3f
        resources.updateConfiguration(resources.configuration, resources.displayMetrics)
        compose.setContent {
            MissyTheme {
                ReviewSheet(
                    letter = letter,
                    stage = SendStage.Review,
                    onDismiss = {},
                    onConfirm = { sends++ },
                )
            }
        }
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
        assertEquals("主要按鈕要真的可點", 1, sends)
    }
}
