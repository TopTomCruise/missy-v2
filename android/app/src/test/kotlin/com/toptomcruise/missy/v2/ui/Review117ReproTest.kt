package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** xhdpi：1dp = 2px；卡片左緣在 x=32px。PR #117 審查重現：露出的底層邊／輕推中的卡片左側不可寫入。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class Review117ReproTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class Recording(private val alreadySeen: Boolean) : T1Actions {
        val calls = mutableListOf<String>()
        override fun todoNudgeSeen(key: String): Boolean = alreadySeen
        override fun markTodoNudgeSeen(key: String) = Unit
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

    private fun ui(state: T1StateId = T1StateId.D5): T1Ui {
        val base = catalogUi(state)
        val draft = base.draft ?: error("$state")
        return base.copy(draft = draft.copy(todos = listOf(draft.todos.first().copy(id = "rv")), todoSync = emptyMap()))
    }

    private fun show(actions: Recording, state: T1StateId = T1StateId.D5) {
        val show = mutableStateOf(false)
        compose.setContent {
            MissyTheme {
                if (show.value) DraftScreen(ui(state), actions) else Box(Modifier.size(1.dp))
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
    }

    private fun tray() = compose.onAllNodesWithTag("swipe-tray", useUnmergedTree = true)
        .fetchSemanticsNodes().map { it.boundsInRoot }

    private fun settle() {
        compose.mainClock.advanceTimeBy(3_000)
        compose.waitForIdle()
    }

    @Test
    fun tapOnRestingLeftEdgeDoesNotAddTodo() {
        val actions = Recording(alreadySeen = true)
        show(actions)
        compose.mainClock.advanceTimeBy(2_000)
        val bounds = tray()
        compose.onRoot().performTouchInput { click(Offset(28f, bounds.first().center.y)) }
        settle()
        assertEquals("點 4dp 底層邊不該寫入", emptyList<String>(), actions.calls)
    }

    @Test
    fun controlTapOnCardBodyWithoutNudge() {
        val actions = Recording(alreadySeen = true)
        show(actions)
        compose.mainClock.advanceTimeBy(2_000)
        val bounds = tray()
        compose.onRoot().performTouchInput { click(Offset(32f + 12f, bounds.first().top + 6f)) }
        settle()
        assertEquals(emptyList<String>(), actions.calls)
    }

    @Test
    fun tapOnCardBodyDuringNudgeDoesNotAddTodo() {
        val actions = Recording(alreadySeen = false)
        show(actions)
        val before = tray()
        compose.mainClock.advanceTimeBy(720)
        compose.onRoot().performTouchInput { click(Offset(32f + 12f, before.first().top + 6f)) }
        settle()
        assertEquals("輕推期間點卡片左側不該寫入", emptyList<String>(), actions.calls)
    }

    @Test
    fun tapOnRestingRightEdgeDoesNotSnooze() {
        val actions = Recording(alreadySeen = true)
        show(actions)
        compose.mainClock.advanceTimeBy(2_000)
        val bounds = tray()
        assertTrue("左右兩側 4dp 底層邊都要超出卡片（左 32px 前、右 792px 後）：${bounds.map { it.left to it.right }}", bounds.any { it.left < 32f } && bounds.any { it.right > 792f })
        val rightEdge = bounds.maxBy { it.right }
        compose.onRoot().performTouchInput { click(Offset(796f, rightEdge.center.y)) }
        settle()
        assertEquals("點右側 4dp 底層邊不該稍後", emptyList<String>(), actions.calls)
    }

    @Test
    fun tapOnHalfOpenTrayStillSnoozes() {
        val actions = Recording(alreadySeen = true)
        show(actions, T1StateId.D5H)
        compose.mainClock.advanceTimeBy(2_000)
        val bounds = tray()
        val rightTray = bounds.maxBy { it.center.x }
        compose.onRoot().performTouchInput { click(rightTray.center) }
        settle()
        assertEquals(
            "滑一半停在 128dp 露出的動作區仍可直接點",
            listOf("${TodoActionKind.TODO_ACTION_KIND_SNOOZE}:rv"),
            actions.calls,
        )
    }
}
