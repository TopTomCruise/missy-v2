package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** PR #114 審查重現：⋯ →「回草稿卡」只能一次展開被處理的那一場，之後回首頁不再全部展開。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class Review114ReproTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun card(id: String, conclusion: String) = DraftCardView(
        draftId = id, recordingId = "rec_$id", brand = null, brandMonogram = "會",
        startedLabel = "今天 09:30", startedToday = true, conclusion = conclusion,
        pendingOpen = 1, pendingAnswered = 0, todoOpen = 1, letterCount = 1,
        handled = false, snoozedUntilMs = null, snoozedUntilLabel = null,
    )

    private val ui = mutableStateOf(
        catalogUi(T1StateId.FP).let {
            it.copy(home = it.home.copy(drafts = listOf(card("draft_1", "第一場結論"), card("other", "別場結論"))))
        },
    )

    private val actions = object : T1Actions {
        override fun expandHomeDraftCard(draftId: String) {
            ui.value = ui.value.copy(homeExpandDraftId = draftId)
        }
        override fun consumeHomeDraftCardExpand() {
            ui.value = ui.value.copy(homeExpandDraftId = null)
        }
        override fun closePager() {
            ui.value = ui.value.copy(screen = T1Screen.Home, pagerIndex = null)
        }
    }

    private fun backToDraftCard() {
        compose.setContent { T1CatalogScreen(ui.value, actions = actions) }
        compose.waitForIdle()
        compose.onNode(hasContentDescription("更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
        val row = SemanticsMatcher("文字含 回草稿卡") { node ->
            node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
                .any { it.text.replace("\u2060", "").contains("回草稿卡") }
        }
        compose.onNode(row and hasClickAction()).performClick()
        compose.waitForIdle()
    }

    private fun expandedCards() =
        compose.onAllNodes(hasContentDescription("收起明細") and hasClickAction())

    @Test
    fun onlyTheDraftBeingProcessedIsExpanded() {
        backToDraftCard()
        expandedCards().assertCountEquals(1)
        val text = expandedCards().fetchSemanticsNodes().single().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { it.text }
        org.junit.Assert.assertTrue("應展開 draft_1：$text", text.replace("\u2060", "").contains("第一場結論"))
        org.junit.Assert.assertEquals("展開指示用過要清掉", null, ui.value.homeExpandDraftId)
    }

    @Test
    fun cardsCollapsedByUserStayCollapsedAfterVisitingSettings() {
        backToDraftCard()
        while (expandedCards().fetchSemanticsNodes().isNotEmpty()) {
            expandedCards()[0].performScrollTo().performClick()
            compose.waitForIdle()
        }
        expandedCards().assertCountEquals(0)
        compose.runOnIdle { ui.value = ui.value.copy(screen = T1Screen.Settings) }
        compose.waitForIdle()
        compose.runOnIdle { ui.value = ui.value.copy(screen = T1Screen.Home) }
        compose.waitForIdle()
        expandedCards().assertCountEquals(0)
    }

    @Test
    fun controlCloseWithoutBackToDraftCardKeepsCardsCollapsed() {
        compose.setContent { T1CatalogScreen(ui.value, actions = actions) }
        compose.waitForIdle()
        compose.onNode(hasContentDescription("關閉") and hasClickAction()).performClick()
        compose.waitForIdle()
        expandedCards().assertCountEquals(0)
        compose.runOnIdle { ui.value = ui.value.copy(screen = T1Screen.Settings) }
        compose.waitForIdle()
        compose.runOnIdle { ui.value = ui.value.copy(screen = T1Screen.Home) }
        compose.waitForIdle()
        expandedCards().assertCountEquals(0)
    }
}
