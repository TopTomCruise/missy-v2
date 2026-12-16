package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.SHEET_HANDLE_TAG
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #78：逐項處理右上 ⋯ 開共用底部面板「更多動作」、✕ 關閉；不再有返回箭頭或長按入口。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class PagerMoreActionsTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Driver : T1Actions {
        val calls = mutableListOf<String>()
        override fun openPagerAt(index: Int) = run { calls += "openPagerAt:$index" }
        override fun closePager() = run { calls += "closePager" }
        override fun snoozeDraft(draftId: String) = run { calls += "snoozeDraft:$draftId" }
        override fun toggleHomeExpand() = run { calls += "toggleHomeExpand" }
        override fun notice(message: String) = run { calls += "notice:$message" }
    }

    private val driver = Driver()

    private fun render() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.FP), actions = driver) }
        compose.waitForIdle()
    }

    private fun normalize(value: String) = value.replace("\u2060", "").replace("\u00A0", " ")

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { normalize(it.text).contains(text) } ||
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { normalize(it).contains(text) }
    }

    private fun clickableText(text: String) = hasTextPart(text) and hasClickAction()

    private fun hasTextOnly(text: String) = SemanticsMatcher("文字等於 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { normalize(it.text) == text }
    }

    @Test
    fun pagerTopBarOffersMoreAndCloseWithoutBackArrow() {
        render()
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).assertExists()
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("closePager"), driver.calls)
        compose.onAllNodes(hasContentDescription("返回") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun moreSheetUsesSharedBottomSheetAndOffersThreeWorkingRows() {
        render()
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(SHEET_HANDLE_TAG).assertExists()
        compose.onNode(hasTextOnly("更多動作")).assertExists()

        // 稍後（今天 17:00）：真的把整張草稿稍後並回首頁。
        compose.onNode(clickableText("稍後（今天 17:00）")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("snoozeDraft:draft_1", "closePager"), driver.calls)

        // 回草稿卡：回首頁並展開草稿卡明細。
        driver.calls.clear()
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(clickableText("回草稿卡")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("toggleHomeExpand", "closePager"), driver.calls)

        // 關閉逐項處理：只回首頁。
        driver.calls.clear()
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNode(clickableText("關閉逐項處理")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("closePager"), driver.calls)
    }
}
