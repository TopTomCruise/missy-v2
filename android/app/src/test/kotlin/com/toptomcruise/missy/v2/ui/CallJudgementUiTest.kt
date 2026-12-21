package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #233：只有判成私人的通話草稿顯示「可能是私人」小標記；
 * 通話草稿頁更多選單與首頁草稿卡更多選單都有「這是私人通話」入口。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CallJudgementUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    @Test
    fun personalBadgeShownOnDraftCardAndPageOnlyForPersonal() {
        val state = mutableStateOf(T1StateId.D1B)
        compose.setContent { key(state.value) { T1CatalogApp(state.value) } }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasText("可能是私人"), 5_000)

        state.value = T1StateId.D2B
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasText("可能是私人"), 5_000)

        state.value = T1StateId.D1
        compose.waitForIdle()
        compose.onAllNodes(hasText("可能是私人")).assertCountEquals(0)

        state.value = T1StateId.D2
        compose.waitForIdle()
        compose.onAllNodes(hasText("可能是私人")).assertCountEquals(0)
    }

    @Test
    fun draftPageMoreMenuHasPrivateCallAndCallsAction() {
        val actions = Recorder()
        compose.setContent { T1CatalogApp(T1StateId.D2B, actions = actions) }
        compose.waitForIdle()
        compose.onNode(hasContentDescription("草稿更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasText("這是私人通話"), 5_000)
        compose.onNode(hasText("這是私人通話") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("draft_1"), actions.markedPrivate)
    }

    @Test
    fun homeDraftCardMoreMenuHasPrivateCallAndCallsAction() {
        val actions = Recorder()
        compose.setContent { T1CatalogApp(T1StateId.D1B, actions = actions) }
        compose.waitForIdle()
        compose.onNode(hasContentDescription("草稿卡更多動作") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasText("這是私人通話"), 5_000)
        compose.onNode(hasText("這是私人通話") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(listOf("draft_1"), actions.markedPrivate)
    }

    @Test
    fun catalogDraftMoreStateShowsPrivateCallRow() {
        compose.setContent { T1CatalogApp(T1StateId.D2M) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasText("這是私人通話"), 5_000)
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }

    private class Recorder : T1Actions {
        val markedPrivate = mutableListOf<String>()
        override fun markCallPrivate(draftId: String) {
            markedPrivate += draftId
        }
    }
}
