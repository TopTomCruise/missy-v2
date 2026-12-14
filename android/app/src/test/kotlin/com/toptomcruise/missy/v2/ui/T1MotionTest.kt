package com.toptomcruise.missy.v2.ui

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
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyInPlaceSwap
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
        compose.onNodeWithTag("pager-card-next-edge").performClick()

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
            com.toptomcruise.missy.v2.designsystem.MissyTheme {
                DraftScreen(catalogUi(T1StateId.D2), NoActions)
            }
        }
        compose.waitForIdle()
        val width = screenWidth()

        compose.mainClock.autoAdvance = false
        // 真實手勢會跨好幾幀；測試也一幀一幀走，拖曳狀態才有機會更新。
        compose.onNodeWithTag("draft-tab-content").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("draft-tab-content").performTouchInput { moveBy(Offset(-260f, 0f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("draft-tab-content").performTouchInput { moveBy(Offset(-260f, 0f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("draft-tab-content").performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()

        // 放手後 200ms 的換頁：一半時間時，內容在起點與終點之間。
        compose.mainClock.advanceTimeBy(100)
        val midLeft = bounds("draft-tab-content").left
        assertTrue("分頁切換中途應往左移動，實際 left=$midLeft", midLeft < -1f)
        assertTrue("分頁切換中途不該已經換好，實際 left=$midLeft", midLeft > -width + 1f)

        // 拖到一半反向：往左拖再往右拖，放手當下必須停在手指放開的位置，不能瞬間跳回 0。
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithTag("draft-tab-content").performTouchInput { down(center) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("draft-tab-content").performTouchInput { moveBy(Offset(-180f, 0f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("draft-tab-content").performTouchInput { moveBy(Offset(300f, 0f)) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("draft-tab-content").performTouchInput { up() }
        compose.mainClock.advanceTimeByFrame()
        val reversedLeft = bounds("draft-tab-content").left
        assertTrue("反向後應跟著手指停在右側，實際 left=$reversedLeft", reversedLeft > 1f)
        assertTrue("反向後不該被甩到整頁外，實際 left=$reversedLeft", reversedLeft < width * 0.6f)

        // 沒過門檻就彈回原點。
        compose.mainClock.advanceTimeBy(500)
        assertTrue("沒過門檻要回到原位", kotlin.math.abs(bounds("draft-tab-content").left) < 1f)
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
        // 待查輸入框用的共用展開容器：高度要在中途那一幀介於原卡片與輸入框之間。
        val expanded = mutableStateOf(false)
        compose.setContent {
            MissyTheme {
                MissyInPlaceSwap(
                    target = if (expanded.value) 1 else 0,
                    modifier = Modifier.testTag("pending-inplace"),
                ) { target ->
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(if (target == 1) 400.dp else 120.dp)
                            .testTag("inplace-content-$target"),
                    )
                }
            }
        }
        compose.waitForIdle()
        val outerTop = bounds("pending-inplace").top

        compose.mainClock.autoAdvance = false
        expanded.value = true
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(90)
        val midOffset = bounds("inplace-content-1").top - outerTop
        assertTrue("長成輸入框時要從下方補位，實際位移=$midOffset", midOffset > 1f)

        compose.mainClock.advanceTimeBy(300)
        val endOffset = bounds("inplace-content-1").top - outerTop
        assertTrue("中途位移要介於起點和終點之間，mid=$midOffset end=$endOffset", midOffset < endOffset - 1f)
        assertTrue("動畫結束要回到定位，實際位移=$endOffset", kotlin.math.abs(endOffset) < 1f)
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

        override fun openReview() = Unit
    }
}
