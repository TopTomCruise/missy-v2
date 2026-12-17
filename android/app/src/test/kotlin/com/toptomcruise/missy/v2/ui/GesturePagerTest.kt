package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** 票 #78：逐項處理的分段進度（可點跳件）＋「第 N／M 件」＋邊緣露卡＋左右側翻件＋上一件。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GesturePagerTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun normalize(value: String) = value.replace("\u2060", "").replace("\u00A0", " ")

    private fun hasTextPart(text: String) = SemanticsMatcher("文字包含 $text") { node ->
        node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { normalize(it.text).contains(text) }
    }

    private fun labelText(): String =
        compose.onNodeWithTag("pager-progress-label").fetchSemanticsNode().config
            .getOrNull(SemanticsProperties.Text).orEmpty().joinToString("") { normalize(it.text) }

    private class Driver(private val state: MutableState<T1Ui>) : T1Actions {
        val calls = mutableListOf<String>()
        private fun update(block: (T1Ui) -> T1Ui) {
            state.value = block(state.value)
        }

        override fun openPagerAt(index: Int) {
            calls += "openPagerAt:$index"
            update { it.copy(pagerIndex = index.coerceAtLeast(0)) }
        }

        override fun nextPager() {
            calls += "nextPager"
            update { it.copy(pagerIndex = (it.pagerIndex ?: 0) + 1) }
        }

        override fun prevPager() {
            calls += "prevPager"
            update { it.copy(pagerIndex = ((it.pagerIndex ?: 0) - 1).coerceAtLeast(0)) }
        }

        override fun closePager() {
            calls += "closePager"
        }

        override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
            calls += "answerPending:$pendingId"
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

        override fun confirmPending(pendingId: String): String? = answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "")

        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
        ): String? {
            calls += "todo:$todoId"
            return "cm_$todoId"
        }

    }

    private fun render(ui: T1Ui, driver: T1Actions = NoActions): MutableState<T1Ui> {
        val state = mutableStateOf(ui)
        compose.setContent { T1CatalogScreen(state.value, actions = driver) }
        compose.waitForIdle()
        return state
    }

    @Test
    fun progressShowsCountAndClickableSegmentsJumpToThatItem() {
        val state = mutableStateOf(catalogUi(T1StateId.FP))
        val driver = Driver(state)
        compose.setContent { T1CatalogScreen(state.value, actions = driver) }
        compose.waitForIdle()

        assertEquals("第 1／6 件", labelText())
        compose.onNodeWithTag("pager-seg:0").assertIsSelected()
        compose.onNodeWithTag("pager-seg:1").assertIsNotSelected()
        // 每段都是 48dp 高（xhdpi 96px）的按鈕。
        assertEquals(96, compose.onNodeWithTag("pager-seg:0").fetchSemanticsNode().size.height)
        assertEquals(96, compose.onNodeWithTag("pager-seg:1").fetchSemanticsNode().size.height)

        compose.onNodeWithTag("pager-seg:3").performClick()
        compose.waitForIdle()
        assertEquals(3, state.value.pagerIndex)
        assertEquals(listOf("openPagerAt:3"), driver.calls)
        assertEquals("第 4／6 件", labelText())
        compose.onNodeWithTag("pager-seg:3").assertIsSelected()
        compose.onNodeWithTag("pager-seg:0").assertIsNotSelected()
    }

    @Test
    fun nextCardPeeks40dpOnRightAndPreviousPeeks12dpOnLeftFromSecondItem() {
        val state = render(catalogUi(T1StateId.FP))
        val screenDp = compose.onRoot().fetchSemanticsNode().size.width / 2f
        val current0 = compose.onNodeWithTag("pager-card-0").getUnclippedBoundsInRoot()
        val next1 = compose.onNodeWithTag("pager-card-1").getUnclippedBoundsInRoot()
        assertTrue("目前卡左緣留 24dp（實際 ${current0.left}）", abs(current0.left.value - 24f) < 1f)
        assertTrue(
            "下一張右緣露出 40dp（實際 ${screenDp - next1.left.value}dp）",
            abs(screenDp - next1.left.value - 40f) < 1f,
        )

        // 第 2 件起左緣露上一張 12dp，右緣仍露下一張 40dp。
        compose.runOnIdle { state.value = state.value.copy(pagerIndex = 2) }
        compose.waitForIdle()
        val current2 = compose.onNodeWithTag("pager-card-2").getUnclippedBoundsInRoot()
        val prev1 = compose.onNodeWithTag("pager-card-1").getUnclippedBoundsInRoot()
        val next3 = compose.onNodeWithTag("pager-card-3").getUnclippedBoundsInRoot()
        assertTrue("目前卡左緣留 24dp（實際 ${current2.left}）", abs(current2.left.value - 24f) < 1f)
        assertTrue("上一張右緣露出 12dp（實際 ${prev1.right}）", abs(prev1.right.value - 12f) < 1f)
        assertTrue(
            "下一張右緣露出 40dp（實際 ${screenDp - next3.left.value}dp）",
            abs(screenDp - next3.left.value - 40f) < 1f,
        )
    }

    @Test
    fun sideTapFlipsOnlyOutsideButtonsAndNotInMiddleGap() {
        val state = mutableStateOf(catalogUi(T1StateId.FP))
        val driver = Driver(state)
        compose.setContent { T1CatalogScreen(state.value, actions = driver) }
        compose.waitForIdle()
        val screenWidthPx = compose.onRoot().fetchSemanticsNode().size.width

        // 中間留白（50%）不觸發翻件。
        compose.onNodeWithTag("pager-card-0").performTouchInput { click(Offset(width * 0.50f, height * 0.10f)) }
        compose.waitForIdle()
        assertEquals(0, state.value.pagerIndex)

        // 點右側 85%（>68%）非按鈕區 → 下一件。
        compose.onNodeWithTag("pager-card-0").performTouchInput { click(Offset(width * 0.85f, height * 0.10f)) }
        compose.waitForIdle()
        assertEquals(1, state.value.pagerIndex)
        assertTrue("右側點擊要翻到下一件：${driver.calls}", driver.calls.contains("openPagerAt:1"))

        // 點左側 5%（<28%）非按鈕區 → 上一件。
        compose.onNodeWithTag("pager-card-1").performTouchInput { click(Offset(width * 0.05f, height * 0.10f)) }
        compose.waitForIdle()
        assertEquals(0, state.value.pagerIndex)
        assertTrue("左側點擊要翻回上一件：${driver.calls}", driver.calls.contains("openPagerAt:0"))

        // 卡內按鈕優先：在右側的「送出」只回答待查，不能順便翻頁。
        compose.onNode(hasSetTextAction()).performTextInput("王副總核准")
        compose.waitForIdle()
        val send = compose.onNode(hasTextPart("送出") and hasClickAction())
        val sendCenter = send.fetchSemanticsNode().boundsInRoot.center.x
        assertTrue(
            "這個按鈕要在右側 68% 之後才算驗到按鈕優先（center=$sendCenter width=$screenWidthPx）",
            sendCenter > screenWidthPx * 0.68f,
        )
        send.performClick()
        compose.waitForIdle()
        assertEquals("按鈕不能觸發翻頁", 0, state.value.pagerIndex)
        assertTrue("送出要真的回答待查：${driver.calls}", driver.calls.any { it.startsWith("answerPending:") })
    }

    @Test
    fun previousPillAppearsFromSecondItemAndGoesBack() {
        val state = mutableStateOf(catalogUi(T1StateId.FP).copy(pagerIndex = 2))
        val driver = Driver(state)
        compose.setContent { T1CatalogScreen(state.value, actions = driver) }
        compose.waitForIdle()
        val prev = compose.onNodeWithTag("pager-prev-text")
        assertTrue("上一件膠囊熱區至少 48dp", prev.fetchSemanticsNode().size.height >= 96)
        prev.performClick()
        compose.waitForIdle()
        assertEquals(1, state.value.pagerIndex)
        assertTrue("按上一件要翻回第 2 件：${driver.calls}", driver.calls.contains("openPagerAt:1"))
    }
}
