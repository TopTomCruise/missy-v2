package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 審查重現：右滑飛出的 260ms 內再拖一下把卡接回來，之後這張卡還能不能右滑加入。xhdpi：1dp = 2px。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class Review117FiringTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recording : T1Actions {
        val calls = mutableListOf<String>()
        override fun todoNudgeSeen(key: String): Boolean = true
        override fun todo(
            todoId: String,
            kind: TodoActionKind,
            snoozeUntilMs: Long?,
            replyText: String,
            removalReason: SuppressionReason?,
        ): String? {
            calls += "$kind:$todoId"
            return "m1"
        }
    }

    private val actions = Recording()
    private var y = 0f

    private fun show() {
        val base = catalogUi(T1StateId.D5)
        val draft = base.draft ?: error("D5")
        val ui = base.copy(draft = draft.copy(todos = listOf(draft.todos.first().copy(id = "rv")), todoSync = emptyMap()))
        val show = mutableStateOf(false)
        compose.setContent {
            MissyTheme {
                if (show.value) DraftScreen(ui, actions) else Box(Modifier.size(1.dp))
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        compose.waitForIdle()
        frames(10)
        y = compose.onAllNodesWithTag("swipe-tray", useUnmergedTree = true)
            .fetchSemanticsNodes().first().boundsInRoot.top + 8f
    }

    private fun frames(n: Int) = repeat(n) { compose.mainClock.advanceTimeByFrame() }

    private fun down(x: Float) {
        compose.onRoot().performTouchInput { down(Offset(x, y)) }
        frames(1)
    }

    private fun move(dx: Float, steps: Int) {
        repeat(steps) {
            compose.onRoot().performTouchInput {
                advanceEventTime(120)
                moveBy(Offset(dx / steps, 0f))
            }
            frames(1)
        }
    }

    /** 停住再放手，速度歸零，結果只由位移決定。 */
    private fun release() {
        repeat(4) {
            compose.onRoot().performTouchInput {
                advanceEventTime(200)
                moveBy(Offset.Zero)
            }
        }
        compose.onRoot().performTouchInput { up() }
        frames(1)
    }

    private fun swipeRightPastThreshold() {
        down(80f)
        move(520f, 5)
        release()
    }

    private fun idle() {
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
    }

    @Test
    fun controlPlainRightSwipeAdds() {
        show()
        swipeRightPastThreshold()
        idle()
        assertEquals(listOf("TODO_ACTION_KIND_ADD:rv"), actions.calls)
    }

    private fun cardLeft() =
        compose.onNodeWithTag("todo-open:rv").fetchSemanticsNode().boundsInRoot.left

    /** 右滑加入 → 飛出動畫跑完前按住卡往左拖回來 → 放手後停在半開 128dp（256px）。 */
    private fun catchMidFlightIntoHalfOpen() {
        show()
        val rest = cardLeft()
        swipeRightPastThreshold()
        frames(3)
        assertEquals("前提：動畫還沒跑完，動作還沒送出", emptyList<String>(), actions.calls)
        down(780f)
        move(-80f, 1)
        move(-560f, 6)
        release()
        idle()
        assertEquals("前提：接回來之後沒有送出任何動作", emptyList<String>(), actions.calls)
        assertEquals("前提：放手後停在半開 128dp", 256f, cardLeft() - rest, 4f)
    }

    @Test
    fun visibleAddButtonStillWorksAfterCatchingTheCardMidFlight() {
        catchMidFlightIntoHalfOpen()
        compose.onRoot().performTouchInput {
            advanceEventTime(500)
            down(Offset(150f, y + 40f))
            advanceEventTime(60)
            up()
        }
        idle()
        assertEquals("半開露出的「加入待辦」點下去要能加入", listOf("TODO_ACTION_KIND_ADD:rv"), actions.calls)
    }

    @Test
    fun swipeStillAddsAfterCatchingTheCardMidFlight() {
        catchMidFlightIntoHalfOpen()
        down(360f)
        move(420f, 5)
        release()
        idle()
        assertEquals("半開後再往右滑過門檻要能加入", listOf("TODO_ACTION_KIND_ADD:rv"), actions.calls)
    }
}
