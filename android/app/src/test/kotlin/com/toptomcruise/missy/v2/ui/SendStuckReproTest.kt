package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #145：寄出結束（sendStage 收回 null）後，面板不能還鎖在「寄出中…」。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SendStuckReproTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun hasNormalized(text: String): SemanticsMatcher =
        SemanticsMatcher("文字等於 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { it.replace("\u2060", "").replace("\u00A0", " ") == text }
        }

    @Test
    fun sendFinishingLeavesTheSheetUsableInsteadOfStuckOnSending() {
        // T1Presenter.confirmSend 原本的兩步：先送 Sending，結果回來（或失敗）再收回 null。
        // 入口已拿掉，T3 之前只有這條狀態路徑；面板留著就是為了守住它不會卡死。
        var ui by mutableStateOf(catalogUi(T1StateId.D7).copy(sendStage = SendStage.Sending))
        compose.setContent { DraftScreen(ui, NoActions) }
        compose.awaitScreen(hasNormalized("寄出中…"))
        compose.onNode(hasNormalized("取消") and hasClickAction()).assertIsNotEnabled()

        compose.runOnIdle { ui = ui.copy(sendStage = null) }

        assertTrue(
            "寄出結束後面板還鎖在「寄出中…」，取消也不能按：使用者卡在寄不出去又退不出的面板",
            compose.awaitScreenGone(hasNormalized("寄出中…")),
        )
        assertTrue(
            "寄出結束後面板還在，沒有回到信稿",
            compose.awaitScreenGone(hasNormalized("寄出這封信？")),
        )
    }
}
