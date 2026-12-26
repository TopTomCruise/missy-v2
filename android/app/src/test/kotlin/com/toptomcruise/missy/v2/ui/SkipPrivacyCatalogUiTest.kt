package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.state.SkipReason
import com.toptomcruise.missy.v2.data.state.SkippedAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #477：核定稿的狀態、對話框、空狀態、限制與可點範圍（Compose 語意與操作）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class SkipPrivacyCatalogUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recorder : T1Actions {
        val calls = mutableListOf<String>()
        override fun removeSkipRule(ruleId: String) {
            calls += "removeSkipRule:$ruleId"
        }

        override fun addSkipRuleFromSkippedCall(recordingId: String, alias: String) {
            calls += "addSkipRuleFromSkippedCall:$recordingId:$alias"
        }

        override fun rescueSkippedCall(recordingId: String) {
            calls += "rescueSkippedCall:$recordingId"
        }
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

    @Test
    fun `一般卡顯示實際分秒、原因、錄音期限與可救回或只剩紀錄`() {
        show(catalogUi(T1StateId.SKIP_B2))
        compose.onNode(hasText("王淑芬")).assertExists()
        compose.onNode(hasText("52 秒")).assertExists()
        compose.onAllNodes(hasText("因短通話略過（65 秒以內）")).assertCountEquals(2)
        compose.onNode(hasText("1 分 05 秒")).assertExists()
        compose.onNode(hasText("0912345678")).assertExists()
        compose.onNode(hasText("陳怡君")).assertExists()
        compose.onNode(hasText("3 分 42 秒")).assertExists()
        compose.onNode(hasText("超過 65 秒，開頭 3 分鐘由模型判斷是私人通話")).assertExists()
        compose.onAllNodes(hasText("錄音保留到 12月27日（日）")).assertCountEquals(3)

        val recorder = Recorder()
        show(catalogUi(T1StateId.SKIP_B7), recorder)
        compose.onNode(hasText("錄音已到期（12月19日（六））")).assertExists()
        compose.onNode(hasText("只剩紀錄")).assertExists()
        compose.onAllNodes(hasTestTag("skip-rescue:c9")).assertCountEquals(0)
        compose.onNode(hasTestTag("skip-always:c9")).assertIsEnabled()
        compose.onNode(hasTestTag("skip-always:c9")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("addSkipRuleFromSkippedCall:c9:"), recorder.calls)
        assertFalse(compose.onAllNodes(hasText("這是業務通話")).fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun `不合格對象不給以後都略過並在原位寫限制，未知原因不猜`() {
        show(catalogUi(T1StateId.SKIP_B3))
        compose.onNode(hasText("已存成聯絡人，不會略過")).assertExists()
        compose.onNode(hasText("這個來源不能核實身分，只能單次略過")).assertExists()
        compose.onNode(hasText("沒有留下略過的原因")).assertExists()
        compose.onNode(hasText("25 分 00 秒")).assertExists()
        compose.onNode(hasTestTag("skip-always:c6")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-always:c7")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-always:c9")).assertIsEnabled()
        compose.onNode(hasTestTag("skip-rescue:c6")).assertExists()
        compose.onNode(hasTestTag("skip-rescue:c7")).assertExists()

        show(catalogUi(T1StateId.SKIP_B9))
        compose.onNode(hasText("沒有網路，先留著；連上網就會開始處理")).assertExists()
        compose.onNode(hasTestTag("skip-rescue:c1")).assertIsEnabled()
        compose.onNode(hasTestTag("skip-always:c4")).assertIsEnabled()
    }

    @Test
    fun `空狀態只有現況沒有主鈕，設定頁無規則時不出現以後都略過區段`() {
        show(catalogUi(T1StateId.SKIP_B10))
        compose.onNode(hasText("目前沒有略過的通話")).assertExists()
        compose.onNode(hasText("目前沒有以後都略過的人")).assertExists()
        compose.onAllNodes(hasClickAction() and hasText("以後都略過")).assertCountEquals(0)
        compose.onAllNodes(hasClickAction() and hasText("取消略過")).assertCountEquals(0)
    }

    @Test
    fun `取消規則一律先確認，電話號碼同名一般名字與未知來電各有正確說明`() {
        val recorder = Recorder()
        val phoneState = catalogUi(T1StateId.SKIP_R1)
        show(phoneState, recorder)
        compose.onNode(hasContentDescription("取消以後都略過 0912345678")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("取消以後都略過？")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("0912345678")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("電話號碼")).assertExists()
        compose.onNode(hasText("只會取消你選的這一個；0987654321 不受影響。")).assertExists()
        compose.onNode(hasText("先不要")).performClick()
        compose.waitForIdle()
        assertTrue("先不要不取消", recorder.calls.isEmpty())
        compose.onNode(hasContentDescription("取消以後都略過 0912345678")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("skip-cancel-confirm")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("removeSkipRule:ra"), recorder.calls)
        compose.onAllNodes(hasText("取消以後都略過？")).assertCountEquals(0)

        val dupRules = listOf(
            SkipRuleView("vendor", "陳怡君（廠商）", SkipIdentityKind.NAME, baseName = "陳怡君", alias = "廠商"),
            SkipRuleView("work", "陳怡君（工作）", SkipIdentityKind.NAME, baseName = "陳怡君", alias = "工作"),
        )
        val dupRecorder = Recorder()
        show(catalogUi(T1StateId.SKIP_B12).copy(skipped = SkippedView(calls = emptyList(), rules = dupRules)), dupRecorder)
        compose.onNode(hasContentDescription("取消以後都略過 陳怡君（工作）")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("同名")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("陳怡君（工作）")).assertExists()
        compose.onNode(hasText("只會取消你選的這一個；同名對象「陳怡君（廠商）」不受影響。")).assertExists()
        compose.onNode(hasText("取消後，先前的略過卡會回到清單，4 秒內可以復原。")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-confirm")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("removeSkipRule:work"), dupRecorder.calls)

        val normalRecorder = Recorder()
        show(catalogUi(T1StateId.SKIP_B1), normalRecorder)
        compose.onNode(hasContentDescription("取消以後都略過 許雅婷")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("取消後，這位對象就不再自動略過；先前的略過卡會回到清單。")).assertExists()
        compose.onNode(hasText("4 秒內可以復原。")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("許雅婷")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("電話號碼")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-cancel-preview") and hasText("同名")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-cancel-confirm")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("removeSkipRule:r1"), normalRecorder.calls)

        val unknownRecorder = Recorder()
        val unknownRule = SkipRuleView("unknown", "未知來電", SkipIdentityKind.UNKNOWN)
        show(catalogUi(T1StateId.SKIP_B12).copy(skipped = SkippedView(rules = listOf(unknownRule))), unknownRecorder)
        compose.onNode(hasContentDescription("取消以後都略過 未知來電")).performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNode(hasText("只會取消你選的這一個；不會影響其他對象。")).assertExists()
        compose.onNode(hasText("取消後，4 秒內可以復原。")).assertExists()
        compose.onNode(hasTestTag("skip-cancel-confirm")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("removeSkipRule:unknown"), unknownRecorder.calls)
    }

    @Test
    fun `同名留稱呼面板未輸入不能送出，重複稱呼顯示錯誤，只有本機不上傳`() {
        val recorder = Recorder()
        val rules = listOf(
            SkipRuleView("vendor", "陳怡君（廠商）", SkipIdentityKind.NAME, baseName = "陳怡君", alias = "廠商"),
            SkipRuleView("work", "陳怡君（工作）", SkipIdentityKind.NAME, baseName = "陳怡君", alias = "工作"),
        )
        val base = catalogUi(T1StateId.SKIP_B12)
        val call = base.skipped.calls.first { it.recordingId == "c12" }
        show(base.copy(skipped = SkippedView(calls = listOf(call), rules = rules)), recorder)
        compose.onNode(hasTestTag("skip-always:c12")).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("已經有一個「陳怡君」")).assertExists()
        compose.onNode(hasText("為了之後不會取消錯，幫這個對象留個只有你看得到的稱呼。")).assertExists()
        compose.onNode(hasTestTag("skip-label-existing") and hasText("陳怡君（廠商）")).assertExists()
        compose.onNode(hasTestTag("skip-label-existing") and hasText("原本的")).assertExists()
        compose.onNode(hasText("只存在這支手機，不會上傳。")).assertExists()
        compose.onNode(hasTestTag("skip-label-confirm")).assertIsNotEnabled()

        compose.onNode(hasTestTag("skip-label-suggest:工作")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("skip-label-confirm")).assertIsEnabled()
        compose.onNode(hasTestTag("skip-label-confirm")).performClick()
        compose.waitForIdle()
        compose.onNode(hasTestTag("skip-label-error")).assertExists()
        compose.onNode(hasText("這個稱呼已經有人用了，換一個。")).assertExists()
        assertTrue("重複稱呼不送出", recorder.calls.isEmpty())

        compose.onNode(hasSetTextAction() and hasAnyAncestor(hasTestTag("skip-label-input")))
            .performTextReplacement("私人")
        compose.waitForIdle()
        compose.onNode(hasTestTag("skip-label-error")).assertDoesNotExist()
        compose.onNode(hasTestTag("skip-label-confirm")).performClick()
        compose.waitForIdle()
        assertEquals(listOf("addSkipRuleFromSkippedCall:c12:私人"), recorder.calls)
        compose.onAllNodes(hasText("已經有一個「陳怡君」")).assertCountEquals(0)
    }

    @Test
    fun `規則列只有身分與取消鍵，沒有展開、來源、時間、長度、原因或到期`() {
        val ui = catalogUi(T1StateId.SKIP_R2)
        show(ui)
        val rules = ui.skipped.rules
        rules.forEach { rule ->
            compose.onNode(hasTestTag("skip-rule:${rule.ruleId}")).performScrollTo()
            compose.onNode(hasTestTag("skip-rule-cancel:${rule.ruleId}")).assertExists()
        }
        val card = compose.onNodeWithTag("skip-rules").fetchSemanticsNode()
        val allNodes = compose.onAllNodes(SemanticsMatcher("所有節點") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        val inside = allNodes.filter { node ->
            node.boundsInRoot.left >= card.boundsInRoot.left &&
                node.boundsInRoot.right <= card.boundsInRoot.right &&
                node.boundsInRoot.top >= card.boundsInRoot.top &&
                node.boundsInRoot.bottom <= card.boundsInRoot.bottom
        }
        val texts = inside.flatMap { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { plain(it.text) }
        }.filter { it.isNotBlank() }
        val descriptions = inside.flatMap { node ->
            node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().map(::plain)
        }
        assertEquals(
            "規則卡文字只允許身分與取消略過",
            (rules.map { it.label } + List(rules.size) { "取消略過" }).toSet(),
            texts.toSet(),
        )
        assertEquals(
            rules.map { "取消以後都略過 ${it.label}" }.toSet(),
            descriptions.toSet(),
        )
        val forbidden = listOf("LINE 通話", "電話", "分鐘", "秒", "原因", "到期", "保留", "錄音", "今天", "12月")
        assertTrue(
            "規則卡不得洩漏明細：$texts $descriptions",
            (texts + descriptions).none { value -> forbidden.any { value == it } || forbidden.any { value.contains(it) && !value.startsWith("取消以後都略過") } },
        )
        rules.forEach { rule ->
            val row = compose.onNodeWithTag("skip-rule:${rule.ruleId}").fetchSemanticsNode()
            val clickableInRow = allNodes.count { node ->
                node.config.getOrNull(SemanticsActions.OnClick) != null &&
                    node.boundsInRoot.left >= row.boundsInRoot.left &&
                    node.boundsInRoot.right <= row.boundsInRoot.right &&
                    node.boundsInRoot.top >= row.boundsInRoot.top &&
                    node.boundsInRoot.bottom <= row.boundsInRoot.bottom
            }
            assertEquals("規則列只有取消鍵可點", 1, clickableInRow)
        }
    }

    @Test
    fun `主要按鈕與可點範圍至少 48dp`() {
        show(catalogUi(T1StateId.SKIP_B2))
        val nodes = compose.onAllNodes(hasClickAction(), useUnmergedTree = true).fetchSemanticsNodes()
            .filter { it.boundsInRoot.width > 0f && it.boundsInRoot.height > 0f }
        assertTrue(nodes.isNotEmpty())
        nodes.forEach { node ->
            val width = node.boundsInRoot.width
            val height = node.boundsInRoot.height
            assertTrue("可點範圍 ${node.config} 太小：${width}x$height", width >= 47.5f && height >= 47.5f)
        }
    }

    private fun hasText(text: String): SemanticsMatcher = SemanticsMatcher("文字包含 $text") { node ->
        val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)?.text)
        values.any { plain(it).contains(plain(text)) }
    }

    private fun plain(text: String) = text.replace('\u00A0', ' ').replace("\u2060", "")
}
