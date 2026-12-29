package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #372 守門測試（取代票 #78「每個手勢都要有等效可見按鈕」）：掃所有 T1StateId 的真畫面。
 * 一步做得到的事只留一個入口：
 * 1. 有滑動的卡，卡上可點的文字不可以和自己的左右滑動作相同；也沒有 ⋯。
 * 2. 滑動動作只有白名單那幾個，左滑一律是「稍後」。
 * 3. TalkBack 停得到的節點（合併語意、有文字）帶著同一組自訂動作。
 * 4. 逐項處理沒有翻件按鈕與 ⋯。
 * 5. 沒有任何長按功能。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GestureSignifierGuardTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val ui = mutableStateOf(catalogUi(T1StateId.A0))
    private val tag = mutableStateOf("t1:A0")
    private val generation = mutableIntStateOf(0)

    private data class Scan(val failures: List<String>, val swipeLabels: Set<String>)

    private fun normalize(raw: String) = raw.replace("\u2060", "").replace("\u00A0", " ").trim()

    private fun labels(node: SemanticsNode): List<String> {
        val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { normalize(it.text) }
        val descriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().map(::normalize)
        return texts + descriptions
    }

    private fun actionLabels(node: SemanticsNode): List<String> =
        node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().map { normalize(it.label) }

    private fun subtree(node: SemanticsNode): List<SemanticsNode> = node.children.flatMap { listOf(it) + subtree(it) }

    /** 同一個動作：字一樣，或一邊是另一邊的開頭（「確認」之於「確認歸入」）。 */
    private fun sameAction(button: String, swipe: String): Boolean =
        button == swipe || (button.length >= 2 && (swipe.startsWith(button) || button.startsWith(swipe)))

    private fun scan(id: T1StateId, uiValue: T1Ui = catalogUi(id)): Scan {
        ui.value = uiValue
        tag.value = "t1:${id.name}"
        generation.intValue++
        compose.waitUntilAtLeastOneExists(hasTestTag("t1:${id.name}"), 5_000)
        compose.waitForIdle()
        val nodes = compose.onAllNodes(SemanticsMatcher("所有節點") { true }).fetchSemanticsNodes()
        val failures = mutableListOf<String>()
        val seen = mutableSetOf<String>()

        // 文字輸入框的長按是系統選取文字（SetText/EditableText），不是功能長按。
        nodes.filter { node ->
            node.config.getOrNull(SemanticsActions.OnLongClick) != null &&
                node.config.getOrNull(SemanticsActions.SetText) == null &&
                node.config.getOrNull(SemanticsProperties.EditableText) == null
        }.forEach { failures += "${id.name}｜節點掛了 OnLongClick（長按）：${labels(it).joinToString("／")}" }

        val pager = id in FLIP_STATES
        if (pager) {
            nodes.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
                .flatMap(::labels)
                .filter { it.startsWith("上一件") || it.startsWith("下一件") || it == "跳過這件" || it.contains("更多動作") }
                .forEach { failures += "${id.name}｜逐項處理不該再有「$it」" }
        }

        // 卡片本體（帶自訂動作、且不是逐項處理的翻件節點）。
        val cards = nodes.filter { node ->
            val actions = actionLabels(node)
            actions.isNotEmpty() && actions.none { it in PAGE_ACTIONS } && !node.config.isMergingSemanticsOfDescendants
        }
        cards.forEach { card ->
            val swipes = actionLabels(card).filter { it !in EXTRA_ACTIONS }
            seen += swipes
            swipes.filter { it !in RIGHT_LABELS && it != LEFT_LABEL }
                .forEach { failures += "${id.name}｜滑動動作「$it」不是同意／完成，左滑也只能是「稍後」" }
            val inside = subtree(card)
            inside.filter { it.config.getOrNull(SemanticsActions.OnClick) != null }.forEach { button ->
                labels(button).forEach { label ->
                    swipes.filter { sameAction(label, it) }
                        .forEach { failures += "${id.name}｜卡上按鈕「$label」和滑動「$it」是同一個動作" }
                    if (label.contains("更多動作")) failures += "${id.name}｜有滑動的卡不放 ⋯：$label（${swipes.joinToString()}）"
                }
            }
            val reachable = (inside + card).any { node ->
                node.config.isMergingSemanticsOfDescendants &&
                    labels(node).isNotEmpty() &&
                    actionLabels(node).containsAll(actionLabels(card))
            }
            if (!reachable) failures += "${id.name}｜TalkBack 停不到帶「${actionLabels(card).joinToString()}」的節點"
        }
        return Scan(failures, seen)
    }

    @Test
    fun swipeCardsKeepOneEntryPerActionAndLeftIsAlwaysSnooze() {
        compose.setContent {
            key(generation.intValue) { T1CatalogScreen(ui.value, testTag = tag.value) }
        }
        val scans = T1StateId.entries.map { scan(it) } +
            scan(T1StateId.FP, catalogUi(T1StateId.FP).copy(pagerIndex = 2)) +
            // 狀況更新逐項看的第二件：底部按鈕跟第一件不一樣。
            scan(T1StateId.S8, secondStatusPage())
        val failures = scans.flatMap { it.failures }.distinct()
        val report = java.io.File("build/reports/ui372-gesture-guard.txt").apply {
            parentFile?.mkdirs()
            writeText(failures.joinToString("\n"), Charsets.UTF_8)
        }
        assertTrue("守門失敗（詳見 ${report.absolutePath}）：\n${failures.joinToString("\n")}", failures.isEmpty())
        // 掃描要真的走到每一種滑動：歸屬、客戶希望、待查、建議待辦、已加入／到期，以及只有左滑的草稿卡。
        assertEquals("掃到的滑動動作", RIGHT_LABELS + LEFT_LABEL, scans.flatMap { it.swipeLabels }.toSet())
    }

    private fun secondStatusPage(): T1Ui {
        val base = catalogUi(T1StateId.S8)
        return base.copy(statusPager = requireNotNull(base.statusPager).copy(index = 1))
    }

    private companion object {
        /** 能左右滑翻件的畫面：逐項處理與狀況更新逐項看。 */
        val FLIP_STATES = setOf(T1StateId.D1P, T1StateId.FP, T1StateId.S8, T1StateId.S25)

        const val LEFT_LABEL = "稍後"
        val RIGHT_LABELS = setOf("確認歸入", "改成已確認", "確認無誤", "加入待辦", "完成")

        /** 不是滑動、只給 TalkBack 或收進長按選單的同卡動作（票 #536）。 */
        val EXTRA_ACTIONS = setOf("補答", "改期限", "移除", "刪除", "改歸到別的商機")
        val PAGE_ACTIONS = setOf("上一件", "下一件")
    }
}
