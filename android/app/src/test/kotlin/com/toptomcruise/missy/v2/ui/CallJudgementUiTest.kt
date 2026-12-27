package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #233／#484：判成私人的通話草稿仍顯示「可能是私人」小標記；
 * 草稿詳情頁與首頁草稿卡都有看得見的「刪除」，沒有 ⋮／「這是私人通話」；
 * 確認面板預設純刪除，合格通話草稿才顯示預設不勾的「以後都略過這個對象」。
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
    fun draftPageHasVisibleDeleteAndNoPrivateCallMenu() {
        val actions = Recorder()
        compose.setContent { T1CatalogApp(T1StateId.D2B, actions = actions) }
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescriptionMatcher("草稿更多動作")).assertCountEquals(0)
        compose.onAllNodes(hasText("這是私人通話")).assertCountEquals(0)
        compose.onNodeWithTag("draft-detail-delete").performClick()
        compose.waitForIdle()
        assertEquals(listOf("draft_1"), actions.asked)
        assertEquals(emptyList<Pair<String, Boolean>>(), actions.deleted)
    }

    @Test
    fun catalogCallDeletePanelShowsUncheckedAlwaysSkip() {
        compose.setContent { T1CatalogApp(T1StateId.D2M) }
        compose.waitForIdle()
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        compose.onNodeWithTag("always-skip").assertIsOff()
        compose.onNode(hasText("以後都略過這個對象")).assertExists()
    }

    @Test
    fun promptConfirmsWithoutAlwaysSkipByDefault() {
        val actions = openPrompt(T1StateId.SKIP_D2)
        compose.onNodeWithTag("always-skip").assertIsOff()
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("draft_1" to false), actions.deleted)
    }

    @Test
    fun promptCarriesAlwaysSkipOnlyAfterTicking() {
        val actions = openPrompt(T1StateId.SKIP_D2)
        compose.onNodeWithTag("always-skip").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("always-skip").assertIsOn()
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("draft_1" to true), actions.deleted)
    }

    @Test
    fun savedContactHidesAlwaysSkipCheckbox() {
        val actions = openPrompt(T1StateId.SKIP_D8)
        compose.onAllNodes(hasTestTag("always-skip")).assertCountEquals(0)
        compose.onAllNodes(hasText("以後都略過這個對象")).assertCountEquals(0)
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("draft_1" to false), actions.deleted)
    }

    @Test
    fun promptNotNowChangesNothing() {
        val actions = openPrompt(T1StateId.SKIP_D3)
        compose.onNodeWithTag("always-skip").assertIsOn()
        compose.onNodeWithTag("draft-delete-cancel").performClick()
        compose.waitForIdle()
        assertEquals(1, actions.dismissed)
        assertEquals(emptyList<Pair<String, Boolean>>(), actions.deleted)
    }

    private fun openPrompt(id: T1StateId): Recorder {
        val actions = Recorder()
        compose.setContent { T1CatalogApp(id, actions = actions) }
        compose.waitUntilAtLeastOneExists(hasText("刪除這份草稿？"), 5_000)
        return actions
    }

    private fun hasContentDescriptionMatcher(text: String): SemanticsMatcher =
        SemanticsMatcher("內容描述 $text") { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains(text) }
        }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
            values.any { it.replace("\u2060", "").replace("\u00A0", " ").contains(text) }
        }

    private class Recorder : T1Actions {
        val asked = mutableListOf<String>()
        val deleted = mutableListOf<Pair<String, Boolean>>()
        var dismissed = 0
        override fun askDeleteDraft(draftId: String) {
            asked += draftId
        }
        override fun deleteDraft(draftId: String, alwaysSkip: Boolean) {
            deleted += draftId to alwaysSkip
        }
        override fun dismissDeleteDraft() {
            dismissed++
        }
    }
}
