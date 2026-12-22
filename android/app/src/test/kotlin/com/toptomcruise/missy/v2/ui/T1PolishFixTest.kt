package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 這一輪六張截圖指出的八個畫面問題，每一項一條會紅的測試。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1PolishFixTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun description(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.ContentDescription)?.joinToString("、").orEmpty()

    private fun normalize(value: String) = value.replace("\u2060", "").replace("\u00A0", " ")

    private fun hasNormalized(text: String, substring: Boolean = false) =
        SemanticsMatcher("文字等於 $text") { node ->
            val values = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }.toMutableList()
            node.config.getOrNull(SemanticsProperties.EditableText)?.text?.let { values += it }
            values.any { value -> normalize(value).let { if (substring) it.contains(text) else it == text } }
        }

    private fun screenWidth() = compose.onRoot().fetchSemanticsNode().boundsInRoot.width

    /** 逐項處理同時組了左右鄰頁；只取畫面上那一層。 */
    private fun current(matcher: androidx.compose.ui.test.SemanticsMatcher): androidx.compose.ui.test.SemanticsNodeInteraction {
        val nodes = compose.onAllNodes(matcher).fetchSemanticsNodes()
        val width = screenWidth()
        val index = nodes.indexOfFirst { it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= width + 1f }
        return compose.onAllNodes(matcher)[index]
    }

    private fun currentTag(tag: String) = current(hasTestTag(tag))

    private fun currentInput() = current(hasSetTextAction())

    private fun currentText(text: String) = current(hasNormalized(text))

    @Test
    fun summaryMeddicRowHasNoWordlessBar() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D2)) }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("evidence-bar")).assertCountEquals(0)
        assertTrue(
            "MEDDIC 那一列要是文字",
            compose.onAllNodes(hasNormalized("MEDDIC", substring = true)).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun meddicTabDropsFrameworkLabelAndChip() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D13)) }
        compose.waitForIdle()
        compose.onAllNodes(hasNormalized("框架")).assertCountEquals(0)
        assertTrue(
            "MEDDIC 分頁要有內容",
            compose.onAllNodes(hasNormalized("量化指標", substring = true)).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun quoteAlreadyInsideReasonIsNotRepeated() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D13)) }
        compose.waitForIdle()
        // 原因那句已經含客戶原話，不再另放一行藍字。
        compose.onAllNodes(hasNormalized("「總部這邊就能簽」")).assertCountEquals(0)
        assertTrue(
            "原因要還在",
            compose.onAllNodes(hasNormalized("原話只說", substring = true)).fetchSemanticsNodes().isNotEmpty(),
        )
    }

    @Test
    fun confirmBoxHiddenWhenSameAsCardTitle() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.D3)) }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertExists()
        compose.onAllNodes(hasNormalized("確認這句")).assertCountEquals(0)
    }

    @Test
    fun confirmBoxShownWhenDifferentFromCardTitle() {
        val base = catalogUi(T1StateId.D3)
        val draft = base.draft ?: error("D3 需要草稿")
        compose.setContent {
            T1CatalogScreen(base.copy(draft = draft.copy(confirmableStatements = mapOf("q1" to "另一種說法"))))
        }
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertExists()
        compose.onNode(hasNormalized("確認這句")).assertExists()
    }

    @Test
    fun pagerPendingAutoOpensWithOptionsButNoKeyboard() {
        compose.setContent { T1CatalogScreen(catalogUi(T1StateId.FP)) }
        compose.waitForIdle()
        currentInput().assertExists()
        current(hasNormalized("這場沒談到") and hasClickAction()).assertExists()
        currentInput().assertIsNotFocused()
    }

    @Test
    fun pagerPendingNextIsOutlineUntilAnswered() {
        val state = mutableStateOf(catalogUi(T1StateId.FP))
        compose.setContent { T1CatalogScreen(state.value, actions = Driver(state)) }
        compose.waitForIdle()
        currentTag("pager-next-outline").assertExists()
        currentTag("pager-next-filled").assertDoesNotExist()

        current(hasNormalized("這場沒談到") and hasClickAction()).performClick()
        compose.waitForIdle()
        currentTag("pager-next-filled").assertExists()
        currentTag("pager-next-outline").assertDoesNotExist()
    }

    @Test
    fun previousIsBareTextWithFortyEightDpTarget() {
        val state = mutableStateOf(catalogUi(T1StateId.FP).copy(pagerIndex = 1))
        compose.setContent { T1CatalogScreen(state.value, actions = Driver(state)) }
        compose.waitForIdle()
        currentTag("pager-prev-text").assertExists()
        val height = currentTag("pager-prev-text").fetchSemanticsNode().size.height
        assertTrue("上一件熱區要 ≥ 48dp，實際 ${height}px", height >= 96)
    }

    @Test
    fun progressSegmentsAre48dpClickableAndMarkCurrentAndDoneAfterFlippingBack() {
        val state = mutableStateOf(catalogUi(T1StateId.FP))
        compose.setContent { T1CatalogScreen(state.value, actions = Driver(state)) }
        compose.waitForIdle()

        assertEquals("每段進度都是 48dp 高（xhdpi 96px）", 96, compose.onNodeWithTag("pager-seg:0").fetchSemanticsNode().size.height)
        assertEquals("還沒到的段也是 48dp 熱區", 96, compose.onNodeWithTag("pager-seg:1").fetchSemanticsNode().size.height)
        assertTrue(description("pager-seg:0").contains("現在這件"))
        assertTrue(description("pager-seg:0").contains("還沒處理"))
        assertTrue(description("pager-seg:1").contains("還沒處理"))

        current(hasNormalized("這場沒談到") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertEquals(96, compose.onNodeWithTag("pager-seg:0").fetchSemanticsNode().size.height)
        assertTrue(description("pager-seg:0").contains("現在這件"))
        assertTrue(description("pager-seg:0").contains("處理好了"))

        // 翻走再翻回：還是看得到現在這件＋處理好了。
        compose.runOnIdle { state.value = state.value.copy(pagerIndex = 1) }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(pagerIndex = 0) }
        compose.waitForIdle()
        assertEquals(96, compose.onNodeWithTag("pager-seg:0").fetchSemanticsNode().size.height)
        assertTrue(description("pager-seg:0").contains("現在這件"))
        assertTrue(description("pager-seg:0").contains("處理好了"))

        // 分段進度可點直接跳件。
        compose.onNodeWithTag("pager-seg:3").performClick()
        compose.waitForIdle()
        assertEquals(3, state.value.pagerIndex)
    }

    @Test
    fun pagerTodoTimecodeSitsInsideTheQuoteBox() {
        val state = mutableStateOf(catalogUi(T1StateId.FP).copy(pagerIndex = 2))
        compose.setContent { T1CatalogScreen(state.value, actions = Driver(state)) }
        compose.waitForIdle()
        val quote = currentTag("todo-quote").fetchSemanticsNode().boundsInRoot
        val timecode = currentText("11:05").fetchSemanticsNode().boundsInRoot
        assertTrue("時間碼要在原話框裡：quote=$quote timecode=$timecode", quote.contains(timecode.topLeft))
    }

    @Test
    fun draftTodoArrowExpandsQuoteWithTimecodeInside() {
        compose.setContent { MissyTheme { DraftScreen(catalogUi(T1StateId.D5), NoActions) } }
        compose.waitForIdle()
        compose.onNodeWithTag("todo-quote-toggle:t1").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("todo-quote").assertExists()
        val quote = bounds("todo-quote")
        val timecode = compose.onAllNodes(hasNormalized("11:05")).fetchSemanticsNodes().firstOrNull {
            it.boundsInRoot.left >= 0f && it.boundsInRoot.right <= 824f
        } ?: error("找不到 11:05")
        assertTrue("時間碼要在原話框裡：quote=$quote timecode=${timecode.boundsInRoot}", quote.contains(timecode.boundsInRoot.topLeft))
    }

    @Test
    fun meddicExpandedConfirmBoxAppearsOnce() {
        val base = catalogUi(T1StateId.D13F)
        val draft = base.draft ?: error("D13F 需要草稿")
        compose.setContent {
            T1CatalogScreen(base.copy(draft = draft.copy(confirmableStatements = mapOf("q2" to "另一種說法"))))
        }
        compose.waitForIdle()
        // 展開時由輸入框顯示一次，外層不再重複。
        compose.onAllNodes(hasNormalized("確認這句")).assertCountEquals(1)
    }

    @Test
    fun pagerNextButtonUsesSharedFlipTransition() {
        val state = mutableStateOf(catalogUi(T1StateId.FP))
        compose.setContent { T1CatalogScreen(state.value, actions = Driver(state)) }
        compose.waitForIdle()
        val width = screenWidth()

        compose.mainClock.autoAdvance = false
        currentTag("pager-next-outline").performClick()
        compose.mainClock.advanceTimeBy(130)
        val left = compose.onNodeWithTag("pager-card-0").fetchSemanticsNode().boundsInRoot.left
        compose.mainClock.autoAdvance = true
        assertTrue("「下一件」要飛出過場：left=$left width=$width", left < -1f && left > -width + 1f)
    }

    @Test
    fun pagerTodoQuoteKeepsCustomerQuoteMarks() {
        val state = mutableStateOf(catalogUi(T1StateId.FP).copy(pagerIndex = 2))
        compose.setContent { T1CatalogScreen(state.value, actions = Driver(state)) }
        compose.waitForIdle()
        currentText("「週一我請資訊部把現在 POS 匯出的欄位範例整理一份給你。」").assertExists()
    }

    private class Driver(private val state: MutableState<T1Ui>) : T1Actions {
        private fun update(block: (T1Ui) -> T1Ui) {
            state.value = block(state.value)
        }

        override fun openPagerAt(index: Int) = update { it.copy(pagerIndex = index.coerceAtLeast(0)) }
        override fun nextPager() = update { it.copy(pagerIndex = (it.pagerIndex ?: 0) + 1) }
        override fun prevPager() = update { it.copy(pagerIndex = ((it.pagerIndex ?: 0) - 1).coerceAtLeast(0)) }

        override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
            update { ui ->
                val draft = ui.draft ?: return@update ui
                val status = when (kind) {
                    PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
                    PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
                    else -> PendingStatus.PENDING_STATUS_ANSWERED
                }
                ui.copy(
                    draft = draft.copy(
                        pending = draft.pending.map {
                            if (it.id == pendingId) it.copy(status = status, localAnswer = text) else it
                        },
                    ),
                )
            }
            return "cm_$pendingId"
        }

        override fun confirmPending(pendingId: String): String? =
            answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "")

        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
        ): String? = "cm_$todoId"

    }
}

