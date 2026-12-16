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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #78 守門測試（通則，掃所有 T1StateId 的真畫面）：
 * 1. 每個掛了滑動手勢（semantics customActions）的節點，都有一個同一動作的可見可按按鈕；
 *    示意稿未涵蓋的 MEDDIC 面向卡明確列白名單並寫原因，且仍要求卡片上的 ⋯ 可見。
 * 2. 任何節點都不能有「長按＝更多動作」：沒有 OnLongClick、沒有自訂動作「更多動作」。
 * 3. 核心畫面的 ⋯ 圖示鈕要真的在畫面上：草稿卡（草稿卡更多動作）、逐項處理、待辦卡（更多動作）。
 * 之後排序清單加入 T1StateId catalog，會自動被這一條掃到（列身不拖、把手本身就是意符）。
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

    private data class Scan(
        val id: String,
        val gestureNodes: Int,
        val actionCount: Int,
        val clickableLabels: List<String>,
        val failures: List<String>,
        val whitelisted: List<String>,
    )

    private fun normalize(raw: String) = raw.replace("\u2060", "").replace("\u00A0", " ").trim()

    private fun labels(node: SemanticsNode): List<String> {
        val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { normalize(it.text) }
        val descriptions = node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().map(::normalize)
        return texts + descriptions
    }

    /** 手勢自訂動作 → 同一動作在卡上可見按鈕的文字（多個同義入口都算）。 */
    private fun equivalents(label: String): List<String> = when (label) {
        "確認歸入" -> listOf("確認")
        "核對寄出" -> listOf("寄出")
        "下一件" -> listOf("下一件", "跳過這件", "加入待辦", "核對寄出")
        else -> listOf(label)
    }

    /** 唯一白名單：MEDDIC 面向卡不在手勢示意稿四種畫面內；同一動作由卡片上的 ⋯ 面板與點開待查提供。 */
    private fun whitelisted(id: T1StateId, label: String): Boolean =
        label in setOf("確認無誤", "補答") && (id.name.startsWith("D") || id == T1StateId.FP || id == T1StateId.D13)

    private fun scan(renderId: T1StateId, stateId: T1StateId, uiValue: T1Ui = catalogUi(stateId)): Scan {
        ui.value = uiValue
        tag.value = "t1:${stateId.name}"
        generation.intValue++
        compose.waitUntilAtLeastOneExists(hasTestTag("t1:${stateId.name}"), 5_000)
        compose.waitForIdle()
        val nodes = compose.onAllNodes(SemanticsMatcher("所有節點") { true }).fetchSemanticsNodes()
        val failures = mutableListOf<String>()
        val whitelisted = mutableListOf<String>()

        // 文字輸入框的長按是系統選取文字（SetText/EditableText），不是「長按＝更多動作」。
        nodes.filter { node ->
            node.config.getOrNull(SemanticsActions.OnLongClick) != null &&
                node.config.getOrNull(SemanticsActions.SetText) == null &&
                node.config.getOrNull(SemanticsProperties.EditableText) == null
        }.forEach { node ->
            failures += "${renderId.name}｜節點掛了 OnLongClick（長按）：${labels(node).joinToString("／")}"
        }
        // 隱藏在卡片底下的滑動動作區（swipe-tray）不算「看得見的同義按鈕」；卡上按鈕即使是捲動內容也算。
        // 灰掉的按鈕仍是看得見的入口（例如離線時的「寄出」）；只排除隱藏在卡片底下的滑動動作區。
        val clickables = nodes.filter { node ->
            node.config.getOrNull(SemanticsActions.OnClick) != null &&
                node.size.width > 0 && node.size.height > 0 &&
                node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("swipe-tray") != true
        }
        val clickableLabels = clickables.flatMap(::labels)
        val gestureNodes = nodes.filter { it.config.getOrNull(SemanticsActions.CustomActions)?.isNotEmpty() == true }
        var actions = 0
        gestureNodes.forEach { node ->
            node.config.getOrNull(SemanticsActions.CustomActions).orEmpty().forEach { action ->
                actions++
                val label = normalize(action.label)
                if (label == "更多動作") {
                    failures += "${renderId.name}｜不得有自訂動作「更多動作」（長按＝更多動作）"
                    return@forEach
                }
                val wanted = equivalents(label)
                val found = clickables.any { candidate ->
                    candidate.id != node.id && labels(candidate).any { it in wanted }
                }
                if (!found) {
                    if (whitelisted(stateId, label) && clickableLabels.any { it.contains("更多動作") }) {
                        whitelisted += "${renderId.name}:$label"
                    } else if (whitelisted(stateId, label)) {
                        failures += "${renderId.name}｜白名單動作「$label」仍需要看得到 ⋯ 更多動作 按鈕"
                    } else {
                        failures += "${renderId.name}｜自訂動作「$label」找不到同一動作的可見按鈕"
                    }
                }
            }
        }
        return Scan(renderId.name, gestureNodes.size, actions, clickableLabels, failures, whitelisted)
    }

    @Test
    fun everySwipeGestureHasVisibleEquivalentAndNoLongPressMoreAction() {
        compose.setContent {
            key(generation.intValue) { T1CatalogScreen(ui.value, testTag = tag.value) }
        }
        val scans = T1StateId.entries.map { id -> scan(id, id) }
        // 逐項處理第 3 件：前後兩方向都要有等效入口（範例 Todo 卡：跳過這件／加入待辦、上一件）。
        val pagerThird = catalogUi(T1StateId.FP).copy(pagerIndex = 2)
        val pagerScan = scan(T1StateId.FP, T1StateId.FP, pagerThird)

        val failures = (scans + pagerScan).flatMap { it.failures }.toMutableList()
        // 拿掉 ⋯ 按鈕就要紅：逐一數代表畫面的 ⋯ 與卡上同義按鈕。
        val byId = scans.associateBy { it.id }
        fun require(id: T1StateId, label: String, minimum: Int = 1) {
            val count = byId[id.name]?.clickableLabels?.count { it == label } ?: 0
            if (count < minimum) failures += "${id.name}｜缺少可見按鈕「$label」×$minimum（實際 $count）"
        }
        require(T1StateId.D1, "草稿卡更多動作")
        require(T1StateId.D1, "稍後")
        require(T1StateId.D1P, "更多動作")
        require(T1StateId.D1P, "關閉")
        // 待辦清單 D5：三張待辦卡，每張都有自己的 ⋯、稍後與加入待辦。
        require(T1StateId.D5, "更多動作", 3)
        require(T1StateId.D5, "稍後", 3)
        require(T1StateId.D5, "加入待辦", 3)
        require(T1StateId.D7, "更多動作")
        require(T1StateId.D7, "寄出")

        val totalGestureNodes = scans.sumOf { it.gestureNodes } + pagerScan.gestureNodes
        val totalActions = scans.sumOf { it.actionCount } + pagerScan.actionCount
        assertTrue("掃描應真的找到手勢節點（實際 $totalGestureNodes）", totalGestureNodes >= 6)
        assertTrue("掃描應真的檢查到滑動動作（實際 $totalActions）", totalActions >= 8)

        val report = java.io.File("build/reports/ui78-gesture-guard.txt").apply {
            parentFile?.mkdirs()
            writeText(
                buildString {
                    appendLine("gestureNodes=$totalGestureNodes actions=$totalActions")
                    appendLine("whitelist=" + (scans + pagerScan).flatMap { it.whitelisted }.joinToString(","))
                    failures.forEach { appendLine(it) }
                },
                Charsets.UTF_8,
            )
        }
        assertTrue(
            "手勢守門失敗（詳見 ${report.absolutePath}）：\n${failures.joinToString("\n")}",
            failures.isEmpty(),
        )
    }
}
