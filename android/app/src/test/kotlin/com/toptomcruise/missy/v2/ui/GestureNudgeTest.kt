package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * 票 #78：左右滑的待辦卡第一次出現自動向右輕推 44dp 一次（延遲 400ms、總長 900ms）；
 * 第二次出現不再播；系統「移除動畫」時不播。用動畫中途卡片位置（不是錄影）驗。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class GestureNudgeTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    /** 假的「已播過」本機設定：跨重新組合仍在，對應正式 App 的 local_setting。 */
    private class NudgeActions : T1Actions {
        val seen = mutableSetOf<String>()
        override fun todoNudgeSeen(key: String): Boolean = key in seen
        override fun markTodoNudgeSeen(key: String) {
            seen += key
        }
    }

    private fun todoUi(id: String): T1Ui {
        val base = catalogUi(T1StateId.D5)
        val draft = base.draft ?: error("D5 需要草稿")
        val todo = draft.todos.first().copy(id = id)
        return base.copy(draft = draft.copy(todos = listOf(todo), todoSync = emptyMap()))
    }

    private fun leftOf(id: String): Float =
        compose.onNodeWithTag("todo-open:$id").fetchSemanticsNode().boundsInRoot.left

    @Test
    fun firstAppearanceNudgesRight44dpMidAnimationAndReturnsToRest() {
        val show = mutableStateOf(false)
        val ui = todoUi("nudge_first")
        val actions = NudgeActions()
        compose.setContent {
            MissyTheme {
                if (show.value) DraftScreen(ui, actions) else Box(Modifier.size(1.dp))
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val rest = leftOf("nudge_first")
        // 400ms 延遲內不動。
        compose.mainClock.advanceTimeBy(380)
        assertTrue("延遲 400ms 前不該先動：rest=$rest now=${leftOf("nudge_first")}", abs(leftOf("nudge_first") - rest) < 1f)
        // 動畫中途（約 600ms，在 400ms 延遲與 760ms 峰值之間）明顯向右偏移。
        compose.mainClock.advanceTimeBy(180)
        val mid = leftOf("nudge_first")
        val travelDp = (mid - rest) / 2f
        assertTrue("動畫中途應向右輕推（實測 ${travelDp}dp，rest=$rest mid=$mid）", travelDp > 12f)
        assertTrue("輕推不該超過 44dp（實測 ${travelDp}dp）", travelDp <= 44.5f)
        // 動畫結束回到原位。
        compose.mainClock.advanceTimeBy(1_300)
        val end = leftOf("nudge_first")
        assertTrue("輕推結束要回原位：rest=$rest end=$end", abs(end - rest) < 1f)
        assertEquals("播過要記在單一本機設定 key：${actions.seen}", setOf(TODO_NUDGE_KEY), actions.seen)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun anotherNewCardDoesNotNudgeAgain() {
        val show = mutableStateOf(false)
        val ui = mutableStateOf(todoUi("nudge_first"))
        val actions = NudgeActions()
        compose.setContent {
            MissyTheme {
                if (show.value) DraftScreen(ui.value, actions) else Box(Modifier.size(1.dp))
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val firstRest = leftOf("nudge_first")
        compose.mainClock.advanceTimeBy(600)
        val firstMid = leftOf("nudge_first")
        assertTrue("第一張卡出現應播輕推：rest=$firstRest mid=$firstMid", firstMid - firstRest > 20f)
        compose.mainClock.advanceTimeBy(1_300)
        assertEquals("全 App 只記一次：${actions.seen}", setOf(TODO_NUDGE_KEY), actions.seen)
        // 換另一張全新 id 的卡：共用同一個 key，已播過，不該再播。
        show.value = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        ui.value = todoUi("nudge_second")
        show.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val rest = leftOf("nudge_second")
        compose.mainClock.advanceTimeBy(600)
        val secondMid = leftOf("nudge_second")
        assertTrue("換另一張新卡不該再播輕推：rest=$rest mid=$secondMid", abs(secondMid - rest) < 1f)
        assertEquals("新卡不該再寫入其他 key：${actions.seen}", setOf(TODO_NUDGE_KEY), actions.seen)
        compose.mainClock.autoAdvance = true
    }

    @Test
    fun reducedMotionDoesNotPlayNudge() {
        val show = mutableStateOf(false)
        val ui = todoUi("nudge_reduced")
        val actions = NudgeActions()
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides true) {
                MissyTheme {
                    if (show.value) DraftScreen(ui, actions) else Box(Modifier.size(1.dp))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val rest = leftOf("nudge_reduced")
        compose.mainClock.advanceTimeBy(600)
        val mid = leftOf("nudge_reduced")
        assertTrue("移除動畫時不該輕推：rest=$rest mid=$mid", abs(mid - rest) < 1f)
        compose.mainClock.advanceTimeBy(1_300)
        assertTrue("移除動畫時全程停在原位", abs(leftOf("nudge_reduced") - rest) < 1f)
        assertTrue("移除動畫時不該記成已播過：${actions.seen}", actions.seen.isEmpty())
        compose.mainClock.autoAdvance = true
    }
}
