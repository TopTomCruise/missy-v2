package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #78：草稿卡右下圓形展開箭頭與收合細項預覽；點箭頭或卡片都能展開／收合。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GestureDraftExpandTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun normalize(value: String) = value.replace("\u2060", "").replace("\u00A0", " ")

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { normalize(it.text).contains(text) }
    }

    private fun descriptions(tag: String): List<String> =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun stateOf(matcher: SemanticsMatcher): String =
        compose.onNode(matcher).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()

    private fun stateOfTag(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription).orEmpty()

    @Test
    fun arrowAndCardToggleExpandedStateArrowDirectionAndDetails() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D1)) }
        compose.waitForIdle()

        val face = hasContentDescription("展開明細") and hasClickAction()
        assertEquals("已收合", stateOf(face))
        assertEquals(listOf("展開草稿細項"), descriptions("draft-expand-arrow"))
        assertEquals("箭頭向下", stateOfTag("draft-expand-arrow"))
        compose.onNodeWithTag("draft-peek").assertExists()
        // 收合時細項（整列入口）還沒出現；淡出預覽對無障礙隱藏。
        compose.onAllNodes(hasTextPart("看全文") and hasClickAction()).assertCountEquals(0)

        // 點右下箭頭 → 展開：箭頭方向反轉、狀態改變、細項出現、預覽消失。
        compose.onNodeWithTag("draft-expand-arrow").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("收合草稿細項"), descriptions("draft-expand-arrow"))
        assertEquals("箭頭向上", stateOfTag("draft-expand-arrow"))
        assertEquals("已展開", stateOf(hasContentDescription("收起明細") and hasClickAction()))
        compose.onNodeWithTag("draft-peek").assertDoesNotExist()
        compose.onNode(hasTextPart("看全文") and hasClickAction()).performScrollTo().assertExists()

        // 再點箭頭 → 收合：預覽回來、細項收起。
        compose.onNodeWithTag("draft-expand-arrow").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf("展開草稿細項"), descriptions("draft-expand-arrow"))
        assertEquals("箭頭向下", stateOfTag("draft-expand-arrow"))
        assertEquals("已收合", stateOf(hasContentDescription("展開明細") and hasClickAction()))
        compose.onNodeWithTag("draft-peek").assertExists()
        compose.onAllNodes(hasTextPart("看全文") and hasClickAction()).assertCountEquals(0)

        // 點卡片上段 → 也能展開。
        compose.onNode(hasContentDescription("展開明細") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("箭頭向上", stateOfTag("draft-expand-arrow"))
        assertEquals("已展開", stateOf(hasContentDescription("收起明細") and hasClickAction()))
        compose.onNode(hasTextPart("看全文") and hasClickAction()).performScrollTo().assertExists()
    }
}
