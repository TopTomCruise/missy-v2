package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.MissyColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** 票 #484：首頁草稿卡、草稿詳情頁、統一刪除確認面板的 Compose 操作與語意。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class DraftDeleteUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun askDeleteDraft(draftId: String) { calls += "ask:$draftId" }
        override fun dismissDeleteDraft() { calls += "dismiss" }
        override fun deleteDraft(draftId: String, alwaysSkip: Boolean) { calls += "delete:$draftId:$alwaysSkip" }
    }

    private val uiState = mutableStateOf<T1Ui?>(null)
    private val actionsState = mutableStateOf<T1Actions>(Recorder())
    private val generation = mutableIntStateOf(0)
    private var mounted = false

    private fun show(ui: T1Ui, actions: T1Actions = Recorder()) {
        if (!mounted) {
            mounted = true
            compose.setContent {
                val current = uiState.value
                if (current != null) {
                    key(generation.intValue) { T1CatalogScreen(current, actions = actionsState.value) }
                }
            }
        }
        uiState.value = ui
        actionsState.value = actions
        generation.intValue++
        compose.waitForIdle()
    }

    private fun plain(text: String) = text.replace('\u00A0', ' ').replace("\u2060", "")

    private fun hasNormalized(text: String): SemanticsMatcher =
        SemanticsMatcher("文字 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { plain(it.text) } +
                listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.let { plain(it.text) })
            values.any { it.contains(plain(text)) }
        }

    @Test
    fun `手動錄音與通話草稿的首頁卡都有看得見的刪除`() {
        listOf(T1StateId.D1, T1StateId.D1B).forEach { id ->
            val actions = Recorder()
            val draft = catalogUi(id).home.drafts.first()
            show(catalogUi(id), actions)
            val delete = compose.onNodeWithTag("draft-card-delete:${draft.draftId}")
            delete.performScrollTo().assertIsDisplayed()
            val labelTexts = compose.onAllNodes(hasNormalized("刪除"), useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("${id.name} 首頁卡要看得到「刪除」文字", labelTexts.isNotEmpty())
            compose.onAllNodes(hasText("稍後") and hasClickAction()).assertCountEquals(0)
            compose.onAllNodes(SemanticsMatcher("更多動作") { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("更多動作") }
            }).assertCountEquals(0)
            delete.performClick()
            compose.waitForIdle()
            assertEquals(listOf("ask:${draft.draftId}"), actions.calls)
        }
    }

    @Test
    fun `手動錄音與通話草稿的詳情頁都有看得見的刪除且沒有私人通話選單`() {
        listOf(T1StateId.D2, T1StateId.D2B).forEach { id ->
            val actions = Recorder()
            val draft = requireNotNull(catalogUi(id).draft)
            show(catalogUi(id), actions)
            compose.onNodeWithTag("draft-detail-delete").assertIsDisplayed()
            compose.onAllNodes(hasNormalized("這是私人通話")).assertCountEquals(0)
            compose.onAllNodes(SemanticsMatcher("草稿更多動作") { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.contains("草稿更多動作") }
            }).assertCountEquals(0)
            compose.onNodeWithTag("draft-detail-delete").performClick()
            compose.waitForIdle()
            assertEquals(listOf("ask:${draft.draftId}"), actions.calls)
        }
    }

    @Test
    fun `通話草稿確認面板預設不勾_勾選才帶 alwaysSkip_先不要不刪`() {
        val actions = Recorder()
        show(catalogUi(T1StateId.D2M), actions)
        compose.onNode(hasNormalized("刪除這份草稿？")).assertExists()
        compose.onNode(hasNormalized("草稿、逐字稿、這場產出的未確認待辦與信稿會一起刪掉，4 秒內可以復原。")).assertExists()
        compose.onNodeWithTag("always-skip").assertIsOff()
        compose.onNodeWithTag("always-skip").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("always-skip").assertIsOn()
        compose.onNodeWithTag("draft-delete-cancel").performClick()
        compose.waitForIdle()
        assertEquals(listOf("dismiss"), actions.calls)

        actions.calls.clear()
        show(catalogUi(T1StateId.D2M), actions)
        compose.onNodeWithTag("always-skip").assertIsOff()
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete:draft_1:false"), actions.calls)

        actions.calls.clear()
        show(catalogUi(T1StateId.SKIP_D3), actions)
        compose.onNodeWithTag("always-skip").assertIsOn()
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete:draft_1:true"), actions.calls)
    }

    @Test
    fun `手動草稿與已存聯絡人不顯示以後都略過勾選`() {
        val manualActions = Recorder()
        show(catalogUi(T1StateId.D2D), manualActions)
        compose.onNode(hasNormalized("刪除這份草稿？")).assertExists()
        compose.onAllNodes(hasTestTag("always-skip")).assertCountEquals(0)
        compose.onAllNodes(hasNormalized("以後都略過這個對象")).assertCountEquals(0)
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete:draft_1:false"), manualActions.calls)

        val savedActions = Recorder()
        show(catalogUi(T1StateId.SKIP_D8), savedActions)
        compose.onAllNodes(hasTestTag("always-skip")).assertCountEquals(0)
        compose.onAllNodes(hasNormalized("以後都略過這個對象")).assertCountEquals(0)
        compose.onNodeWithTag("draft-delete-confirm").performClick()
        compose.waitForIdle()
        assertEquals(listOf("delete:draft_1:false"), savedActions.calls)
    }

    @Test
    fun `所有新增刪除入口與面板按鈕可點範圍至少 48dp`() {
        val density = compose.activity.resources.displayMetrics.density
        val min = 48f * density - 0.5f
        fun newTargets(): List<androidx.compose.ui.semantics.SemanticsNode> =
            compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes().filter { node ->
                val tag = node.config.getOrNull(SemanticsProperties.TestTag).orEmpty()
                tag.startsWith("draft-card-delete:") || tag in setOf("draft-detail-delete", "draft-delete-confirm", "draft-delete-cancel", "always-skip")
            }
        listOf(T1StateId.D1, T1StateId.D1B, T1StateId.D2, T1StateId.D2B, T1StateId.D2D, T1StateId.D2M, T1StateId.SKIP_D2, T1StateId.SKIP_D3, T1StateId.SKIP_D8).forEach { id ->
            show(catalogUi(id))
            val nodes = newTargets()
            assertTrue("${id.name} 找不到新增刪除入口", nodes.isNotEmpty())
            nodes.forEach { node ->
                assertTrue(
                    "${id.name} 可點範圍太小：${node.size.width}x${node.size.height}，需 ≥${min}px（${node.config.getOrNull(SemanticsProperties.TestTag)}）",
                    node.size.width >= min && node.size.height >= min,
                )
            }
        }
        show(catalogUi(T1StateId.D2M))
        val checkbox = compose.onNodeWithTag("always-skip").fetchSemanticsNode()
        assertTrue("勾選列高度不足 48dp：${checkbox.size.height}", checkbox.size.height >= min)
        assertEquals(Role.Checkbox, checkbox.config.getOrNull(SemanticsProperties.Role))
        assertTrue(checkbox.config.getOrNull(SemanticsActions.OnClick) != null)
    }

    @Test
    fun `新版面文字與按鈕對比達 WCAG AA`() {
        fun ratio(fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color): Double {
            val a = max(fg.luminance(), bg.luminance())
            val b = min(fg.luminance(), bg.luminance())
            return (a + 0.05) / (b + 0.05)
        }
        val textPairs = listOf(
            "主要文字/白底" to ratio(MissyColors.textPrimary, MissyColors.raised),
            "次要文字/白底" to ratio(MissyColors.textSecondary, MissyColors.raised),
            "主要文字/灰底" to ratio(MissyColors.textPrimary, MissyColors.sunken),
            "反白字/主鈕墨底" to ratio(MissyColors.textInverse, MissyColors.textPrimary),
        )
        textPairs.forEach { (name, value) ->
            assertTrue("$name 對比 ${"%.2f".format(value)}:1 < 4.5:1", value >= 4.5)
        }
        val graphicPairs = listOf(
            "勾選框/白底" to ratio(MissyColors.borderUi, MissyColors.raised),
            "選中框/白底" to ratio(MissyColors.textPrimary, MissyColors.raised),
        )
        graphicPairs.forEach { (name, value) ->
            assertTrue("$name 對比 ${"%.2f".format(value)}:1 < 3.0:1", value >= 3.0)
        }
    }
}
