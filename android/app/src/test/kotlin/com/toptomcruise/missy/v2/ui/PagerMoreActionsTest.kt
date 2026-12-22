package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.SHEET_HANDLE_TAG
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #78：逐項處理右上 ⋯ 開共用底部面板「更多動作」、✕ 關閉；回草稿卡只一次展開被處理的那一張。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class PagerMoreActionsTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun card(id: String, conclusion: String) = DraftCardView(
        draftId = id, recordingId = "rec_$id", brand = null, brandMonogram = "會",
        startedLabel = "今天 09:30", startedToday = true, conclusion = conclusion,
        pendingOpen = 1, pendingAnswered = 0, todoOpen = 1, letterCount = 1,
        handled = false, snoozedUntilMs = null, snoozedUntilLabel = null,
    )

    private fun baseUi(): T1Ui = catalogUi(T1StateId.FP).let { base ->
        base.copy(
            home = base.home.copy(
                nextSnoozeLabel = "今天 17:00",
                // draft_1 在第二個位置：回草稿卡要展開它，不是展開第一張。
                drafts = listOf(card("other", "別場結論"), card("draft_1", "第一場結論")),
            ),
        )
    }

    private class Driver(private val state: MutableState<T1Ui>) : T1Actions {
        val calls = mutableListOf<String>()
        override fun closePager() {
            calls += "closePager"
            state.value = state.value.copy(screen = T1Screen.Home, pagerIndex = null)
        }

        /** ✕ 與「關閉逐項處理」走返回；這裡的逐項處理是從首頁打開的，返回就是首頁。 */
        override fun goBack() {
            calls += "goBack"
            state.value = state.value.copy(screen = T1Screen.Home, pagerIndex = null)
        }

        override fun expandHomeDraftCard(draftId: String) {
            state.value = state.value.copy(homeExpandDraftId = draftId)
        }

        override fun consumeHomeDraftCardExpand() {
            state.value = state.value.copy(homeExpandDraftId = null)
        }

        override fun snoozeDraftWithUndo(draftId: String) {
            calls += "snoozeDraftWithUndo:$draftId"
        }
    }

    private lateinit var state: MutableState<T1Ui>

    private fun render(): Driver {
        state = mutableStateOf(baseUi())
        val driver = Driver(state)
        compose.setContent { T1CatalogScreen(state.value, actions = driver) }
        compose.waitForIdle()
        return driver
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

    private fun expandedCards() = compose.onAllNodes(hasContentDescription("收起明細") and hasClickAction())

    private fun openMoreSheet() {
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    @Test
    fun pagerTopBarOffersMoreAndCloseWithoutBackArrow() {
        render()
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).assertExists()
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(T1Screen.Home, state.value.screen)
        expandedCards().assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("返回") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun moreSheetUsesSharedBottomSheetAndOffersThreeRows() {
        val driver = render()
        openMoreSheet()
        compose.onNodeWithTag(SHEET_HANDLE_TAG).assertExists()
        compose.onNode(hasTextOnly("更多動作")).assertExists()
        compose.onNode(clickableText("稍後（今天 17:00）")).assertExists()
        compose.onNode(clickableText("回草稿卡")).assertExists()
        compose.onNode(clickableText("關閉逐項處理")).assertExists()

        compose.onNode(clickableText("稍後（今天 17:00）")).performClick()
        compose.waitForIdle()
        assertEquals(T1Screen.Home, state.value.screen)
        assertEquals(listOf("snoozeDraftWithUndo:draft_1", "closePager"), driver.calls)
    }

    @Test
    fun backToDraftCardExpandsOnlyThatDraftOnceAndStaysCollapsedAfterVisitingSettings() {
        render()
        openMoreSheet()
        compose.onNode(clickableText("回草稿卡")).performClick()
        compose.waitForIdle()

        assertEquals(T1Screen.Home, state.value.screen)
        expandedCards().assertCountEquals(1)
        val expandedText = expandedCards().fetchSemanticsNodes().single().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }
        assertTrue("只展開被處理的 draft_1（實際展開：$expandedText）", normalize(expandedText).contains("第一場結論"))
        compose.onAllNodes(hasContentDescription("展開明細") and hasClickAction()).assertCountEquals(1)
        assertEquals("一次性的展開指示用過要清掉", null, state.value.homeExpandDraftId)

        // 使用者手動收合後去設定再回首页，不會又全部展開。
        expandedCards()[0].performScrollTo().performClick()
        compose.waitForIdle()
        expandedCards().assertCountEquals(0)
        compose.runOnIdle { state.value = state.value.copy(screen = T1Screen.Settings) }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(screen = T1Screen.Home) }
        compose.waitForIdle()
        expandedCards().assertCountEquals(0)
    }

    @Test
    fun closeRowKeepsAllDraftCardsCollapsedEvenAfterRevisitingHome() {
        render()
        openMoreSheet()
        compose.onNode(clickableText("關閉逐項處理")).performClick()
        compose.waitForIdle()
        assertEquals(T1Screen.Home, state.value.screen)
        expandedCards().assertCountEquals(0)
        compose.runOnIdle { state.value = state.value.copy(screen = T1Screen.Settings) }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(screen = T1Screen.Home) }
        compose.waitForIdle()
        expandedCards().assertCountEquals(0)
    }
}
