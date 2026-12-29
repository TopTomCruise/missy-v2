package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.compose.ui.test.click
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 過場測試：暫停 Compose 測試時鐘，只在中途那一幀斷言位置介於起點和終點之間。
 * 把動畫拿掉（直接換內容）時，這些斷言會紅。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class T1MotionTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    private fun unclipped(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun screenWidth() = compose.onRoot().fetchSemanticsNode().size.width.toFloat()

    @Test
    fun pagerFlipShowsMidFrameBetweenCards() {
        val state = mutableStateOf(catalogUi(T1StateId.FP))
        val actions = PagerActions(state)
        compose.setContent { T1CatalogScreen(state.value, actions = actions) }
        compose.waitForIdle()
        val baseTop = bounds("pager-card-0").top
        val width = screenWidth()

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("pager-card-0").performTouchInput {
            click(androidx.compose.ui.geometry.Offset(this.width * 0.85f, this.height * 0.10f))
        }

        // 飛出 260ms：一半時間時，卡片必須在起點與終點之間，而不是已經換好或完全沒動。
        compose.mainClock.advanceTimeBy(130)
        val midLeft = bounds("pager-card-0").left
        assertTrue("換件中途應往左移動，實際 left=$midLeft", midLeft < -1f)
        assertTrue("換件中途不該已經飛到畫面外，實際 left=$midLeft", midLeft > -width + 1f)

        // 260ms 後換成下一張，接著升起 380ms：新卡要從下方補位，而不是瞬間就位。
        compose.mainClock.advanceTimeBy(350)
        val risingTop = bounds("pager-card-1").top
        assertTrue("新卡應從下方升起，實際 top=$risingTop（起點 $baseTop）", risingTop > baseTop + 1f)
        assertTrue("新卡不該還停在最下面，實際 top=$risingTop", risingTop < baseTop + 44f)

        compose.mainClock.advanceTimeBy(500)
        assertTrue("升起結束要回到定位", kotlin.math.abs(bounds("pager-card-1").top - baseTop) < 1f)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun draftTabSwipeShowsMidFrameAndReverseDoesNotJump() {
        compose.setContent {
            MissyTheme {
                DraftScreen(catalogUi(T1StateId.D2), NoActions)
            }
        }
        compose.waitForIdle()
        val restLeft = unclipped("draft-tab-content").left

        compose.mainClock.autoAdvance = false
        // 摘要內已含可右滑的待查卡（q2）；測分頁橫滑從頂部結論卡開始拖，避免被待查卡攔截。
        compose.onNodeWithTag("draft-tab-content").performTouchInput {
            down(Offset(centerX, 60f))
            moveBy(Offset(-180f, 0f))
            moveBy(Offset(300f, 0f))
        }
        compose.mainClock.advanceTimeByFrame()
        val reversed = unclipped("draft-tab-content").left
        assertTrue("反向後要跟著手指到右側，left=$reversed（原本 $restLeft）", reversed > restLeft + 1.dp)
        assertTrue("不該被甩到頁外，left=$reversed", reversed < restLeft + 247.dp)
        compose.onNodeWithTag("draft-tab-content").performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertTrue(
            "沒過門檻要回原位",
            kotlin.math.abs((unclipped("draft-tab-content").left - restLeft).value) < 1f,
        )

        // 往左拖：手指還按著時內容要跟手，放手後中途介於起點和終點之間。
        compose.onNodeWithTag("draft-tab-content").performTouchInput {
            down(Offset(centerX, 60f))
            moveBy(Offset(-260f, 0f))
            moveBy(Offset(-260f, 0f))
        }
        compose.mainClock.advanceTimeByFrame()
        val dragLeft = unclipped("draft-tab-content").left
        assertTrue("手指按著時內容要跟手，left=$dragLeft（原本 $restLeft）", dragLeft < restLeft - 50.dp)

        compose.onNodeWithTag("draft-tab-content").performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        val midLeft = unclipped("draft-tab-content").left
        assertTrue("放手後 200ms 的換頁中途應往左，left=$midLeft", midLeft < restLeft - 1.dp)
        assertTrue("不該已經換好，left=$midLeft", midLeft > restLeft - 412.dp + 1.dp)

        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertTrue(
            "換好後停在新的一頁",
            kotlin.math.abs((unclipped("draft-tab-content").left - restLeft).value) < 1f,
        )
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun draftOpensAndClosesWithPushAndPopMidFrame() {
        val state = mutableStateOf(catalogUi(T1StateId.D1))
        compose.setContent { T1CatalogScreen(state.value) }
        compose.waitForIdle()
        val width = screenWidth()

        compose.mainClock.autoAdvance = false
        state.value = state.value.copy(screen = T1Screen.Draft, tab = DraftTab.Summary)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(120)
        val entering = bounds("missy-screen:Draft").left
        assertTrue("進草稿要從右側推入，實際 left=$entering", entering > 1f)
        assertTrue("推入中途不該已經定位，實際 left=$entering", entering < width - 1f)

        compose.mainClock.advanceTimeBy(200)
        assertTrue("推入結束要定位", kotlin.math.abs(bounds("missy-screen:Draft").left) < 1f)

        // 返回 200ms：首頁從左側推回，位移是畫面寬的六分之一。
        state.value = state.value.copy(screen = T1Screen.Home)
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        val back = bounds("missy-screen:Home").left
        assertTrue("返回時首頁要從左側回來，實際 left=$back", back < -1f)
        assertTrue("返回中途不該已經定位，實際 left=$back", back > -width / 6f - 1f)
        compose.mainClock.advanceTimeBy(200)
        assertTrue("返回結束要定位", kotlin.math.abs(bounds("missy-screen:Home").left) < 1f)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun pendingInputGrowsInPlaceMidFrame() {
        compose.setContent { MissyTheme { DraftScreen(catalogUi(T1StateId.D2), NoActions) } }
        compose.waitForIdle()
        compose.onNodeWithTag("pending-open:q1").performScrollTo()
        val outerTop = compose.onNode(
            hasTestTag("pending-inplace") and hasAnyDescendant(hasTestTag("pending-open:q1")),
        ).fetchSemanticsNode().boundsInRoot.top

        compose.mainClock.autoAdvance = false
        compose.onNodeWithTag("pending-open:q1").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        val start = bounds("pending-fill").top - outerTop
        compose.mainClock.advanceTimeBy(90)
        val mid = bounds("pending-fill").top - outerTop
        compose.mainClock.advanceTimeBy(300)
        val end = bounds("pending-fill").top - outerTop
        assertTrue("起點要比終點低：start=$start end=$end", start > end + 1f)
        assertTrue("中途要介於起點和終點之間：mid=$mid start=$start end=$end", mid > end + 0.5f && mid < start - 0.5f)
        compose.mainClock.autoAdvance = true
    }

    private fun androidx.compose.ui.test.junit4.AndroidComposeTestRule<*, *>.onNodeWithTextPart(text: String) =
        onNode(SemanticsMatcher("文字包含 $text") { node ->
            val values = node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)
                .orEmpty().map { it.text }
            values.any { it.replace("\u2060", "").contains(text) }
        })

    private class PagerActions(private val state: androidx.compose.runtime.MutableState<T1Ui>) : T1Actions {
        override fun nextPager() {
            state.value = state.value.copy(pagerIndex = (state.value.pagerIndex ?: 0) + 1)
        }

        override fun prevPager() {
            state.value = state.value.copy(pagerIndex = ((state.value.pagerIndex ?: 0) - 1).coerceAtLeast(0))
        }

        override fun openPagerAt(index: Int) {
            state.value = state.value.copy(pagerIndex = index.coerceAtLeast(0))
        }

        override fun closePager() {
            state.value = state.value.copy(screen = T1Screen.Home, pagerIndex = null)
        }

        override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? = "cm_answer"

        override fun confirmPending(pendingId: String): String? = "cm_confirm"

        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
        ): String? = "cm_todo"

    }
}

