package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import androidx.test.ext.junit.runners.AndroidJUnit4

/**
 * 票 #109：建議決定的兩個畫面入口（保留原文／採用這段）只看資料層給的
 * [SuggestionDecisionAvailability]；畫面自己不另外算一套。
 *
 * 正式路徑的「有新建議」橫幅還沒接起來（`DraftSession.newSuggestion` 只在示意稿開），
 * 所以這裡用示意稿渲染同一份畫面程式，逐格換掉 `DraftUi.suggestionActions`：
 *
 *   按鈕可按 ⇔ availability.allows(kind)
 *
 * 資料層那一側「亮著 ⇔ start 會收下」由 `DecisionActionRulePropertyTest` 用同一個
 * `assertAvailabilityMatchesStart` 守；兩條合起來就是「入口可按 ⇔ 資料層會收下」。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SuggestionDecisionEntryPointRuleTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val base = catalogUi(T1StateId.D10)
    private val state = mutableStateOf(base)
    private val generation = mutableIntStateOf(0)

    @Test
    fun `建議決定的每個入口_可按與資料層給的答案同一個答案`() {
        compose.setContent {
            MissyTheme { key(generation.intValue) { T1CatalogScreen(state.value) } }
        }
        val draft = requireNotNull(base.draft)
        val suggestion = draft.suggestions.single()
        for (availability in listOf(
            SuggestionDecisionAvailability(accept = true, keepOriginal = true),
            SuggestionDecisionAvailability(accept = false, keepOriginal = true),
            SuggestionDecisionAvailability(accept = true, keepOriginal = false),
            SuggestionDecisionAvailability(accept = false, keepOriginal = false),
        )) {
            generation.value = generation.value + 1
            state.value = base.copy(draft = draft.copy(suggestionActions = mapOf(suggestion.id to availability)))
            compose.waitUntilAtLeastOneExists(hasText("有新建議", substring = true), 10_000)
            compose.onAllNodes(hasText("有新建議", substring = true) and hasClickAction())[0].performClick()
            compose.waitUntilAtLeastOneExists(tagPrefix(SUGGESTION_PREFIX), 10_000)
            compose.waitForIdle()

            val entries = compose.onAllNodes(tagPrefix(SUGGESTION_PREFIX)).fetchSemanticsNodes()
            assertEquals("兩個入口都要列舉到（$availability）", 2, entries.size)
            for (node in entries) {
                val tag = node.config[SemanticsProperties.TestTag]
                val kind = suggestionKind(tag)
                val enabled = !node.config.contains(SemanticsProperties.Disabled)
                assertEquals(
                    "$tag 可按=$enabled 但資料層 allows($kind)=${availability.allows(kind)}（$availability）",
                    availability.allows(kind),
                    enabled,
                )
            }
        }
    }

    private fun suggestionKind(tag: String): SuggestionDecisionKind {
        val name = tag.removePrefix(SUGGESTION_PREFIX).substringBefore(':')
        return requireNotNull(
            listOf(
                SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT to "ACCEPT",
                SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL to "KEEP_ORIGINAL",
            ).firstOrNull { it.second == name }?.first,
        ) { "入口標記要看得出決定種類：$tag" }
    }

    private fun tagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("testTag 前綴 $prefix") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    private companion object {
        const val SUGGESTION_PREFIX = "suggestion-action:"
    }
}
