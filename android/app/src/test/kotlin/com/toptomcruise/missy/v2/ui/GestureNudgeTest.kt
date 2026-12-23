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
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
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
 * 票 #78：左右滑的待辦卡第一次出現自動輕推一次（延遲 400ms、移動共 900ms、兩端各停 600ms）；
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
    fun firstAppearanceNudgesRightMidAnimationAndReturnsToRest() {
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
        // 露出寬度照動作名稱的字寬算，最多不超過 128dp 動作區。
        assertTrue("輕推不該超出動作區（實測 ${travelDp}dp）", travelDp < 128f)
        // 動畫結束回到原位（兩端各停 600ms，全程 400＋2100ms）。
        compose.mainClock.advanceTimeBy(2_500)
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
        compose.mainClock.advanceTimeBy(2_500)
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

    /** 往左推出螢幕的部分會被 boundsInRoot 裁掉，左右兩邊都要量時用不裁切的座標。 */
    private fun rawLeftOf(tag: String): Float = compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.x

    /** 在固定時間點量卡片位置；一張卡兩邊各露一次（票 #372）。回傳相對靜止位置的 dp。 */
    private fun sampleNudge(
        reduced: Boolean,
        ui: T1Ui,
        actions: NudgeActions,
        times: List<Long> = listOf(625L, 1_075L, 1_800L),
        left: () -> Float,
    ): List<Float> {
        val show = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalMissyReducedMotion provides reduced) {
                MissyTheme {
                    if (show.value) T1CatalogScreen(ui, actions = actions) else Box(Modifier.size(1.dp))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        show.value = true
        compose.waitForIdle()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        val rest = left()
        var at = 0L
        val samples = times.map { time ->
            compose.mainClock.advanceTimeBy(time - at)
            at = time
            (left() - rest) / 2f
        }
        compose.mainClock.autoAdvance = true
        return samples
    }

    @Test
    fun 第一次輕推左右兩邊都露出來() {
        val actions = NudgeActions()
        val (right, leftSide, end) = sampleNudge(false, todoUi("nudge_both"), actions, listOf(625L, 1_800L, 2_700L)) {
            rawLeftOf("todo-open:nudge_both")
        }
        assertTrue("先往右露出加入：$right", right > 44f && right < 128f)
        assertTrue("再往左露出稍後：$leftSide", leftSide < -44f && leftSide > -128f)
        assertTrue("最後回原位：$end", abs(end) < 1f)
        assertEquals(setOf(TODO_NUDGE_KEY), actions.seen)
    }

    @Test
    fun 移除動畫時靜態露出左右各一次() {
        val actions = NudgeActions()
        val (right, leftSide, end) = sampleNudge(true, todoUi("nudge_reduced"), actions) { rawLeftOf("todo-open:nudge_reduced") }
        assertTrue("停在右側露出：$right", right > 44f && right < 128f)
        assertTrue("停在左側露出：$leftSide", leftSide < -44f && leftSide > -128f)
        assertTrue("最後回原位：$end", abs(end) < 1f)
        assertEquals(setOf(TODO_NUDGE_KEY), actions.seen)
    }

    @Test
    fun 只有左滑的草稿卡也輕推一次_自己一個key() {
        val actions = NudgeActions()
        val base = catalogUi(T1StateId.D1)
        val draft = base.home.drafts.first()
        val ui = base.copy(home = base.home.copy(drafts = listOf(draft)))
        val (right, leftSide, end) = sampleNudge(false, ui, actions, listOf(625L, 1_400L, 2_100L)) {
            rawLeftOf("draft-card:${draft.draftId}")
        }
        assertTrue("沒有右滑就不往右：$right", abs(right) < 1f)
        assertTrue("往左露出稍後：$leftSide", leftSide < -30f)
        assertTrue("最後回原位：$end", abs(end) < 1f)
        assertEquals(setOf("draft"), actions.seen)
    }

    /**
     * 讓那張卡進畫面、一路量它的左右位移：往右最多與往左最多各多少 dp。
     * 時鐘停住時 performScrollTo 會一直等捲動做完，所以第一屏以外的卡用手指滑上來。
     */
    private fun travelOnScreen(ui: T1Ui, tag: String, actions: NudgeActions): Pair<Float, Float> {
        compose.mainClock.autoAdvance = false
        compose.setContent { T1CatalogScreen(ui, actions = actions) }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        val rest = rawLeftOf(tag)
        val screen = compose.onRoot().fetchSemanticsNode().size.height
        if (compose.onNodeWithTag(tag).fetchSemanticsNode().positionInRoot.y >= screen * 0.7f) {
            compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        }
        var right = 0f
        var left = 0f
        repeat(200) {
            compose.mainClock.advanceTimeBy(16)
            val travel = (rawLeftOf(tag) - rest) / 2f
            right = maxOf(right, travel)
            left = minOf(left, travel)
        }
        compose.mainClock.autoAdvance = true
        return right to left
    }

    private fun assertNudgesBothSides(ui: T1Ui, tag: String, key: String) {
        val actions = NudgeActions()
        val (right, left) = travelOnScreen(ui, tag, actions)
        assertTrue("$key 卡要往右露出（實測 ${right}dp，已記 ${actions.seen}）", right > 30f)
        assertTrue("$key 卡要往左露出（實測 ${left}dp）", left < -30f)
        assertTrue("$key 卡要記成播過：${actions.seen}", key in actions.seen)
    }

    @Test
    fun 歸屬卡第一次出現左右都輕推() {
        val ui = catalogUi(T1StateId.S1)
        assertNudgesBothSides(ui, "deal-action-swipe:${requireNotNull(ui.draft).draftId}", "deal")
    }

    @Test
    fun 客戶希望卡第一次出現左右都輕推() =
        assertNudgesBothSides(catalogUi(T1StateId.S23), "fact-swipe:fact_wudian_hope", "fact")

    @Test
    fun 到期待辦卡第一次出現左右都輕推() {
        val ui = catalogUi(T1StateId.N3)
        assertNudgesBothSides(ui, "todo-open:${requireNotNull(ui.due).todoId}", "due")
    }

    @Test
    fun 已加入的待辦第一次出現左右都輕推() {
        val ui = catalogUi(T1StateId.S23)
        val id = requireNotNull(ui.dealPage).todos.first().todoId
        assertNudgesBothSides(ui, "todo-action-swipe:$id", "added")
    }

    @Test
    fun 待查卡第一次出現往右輕推() {
        val actions = NudgeActions()
        // 兩張待查卡共用一個 key，播的是排在上面的那一張（q2 在量化指標格）。
        val (right, left) = travelOnScreen(catalogUi(T1StateId.D13), "pending-action-swipe:q2", actions)
        assertTrue("往右露出確認無誤（實測 ${right}dp，已記 ${actions.seen}）", right > 30f)
        assertTrue("沒有左滑就不往左（實測 ${left}dp）", abs(left) < 1f)
        assertTrue("要記成播過：${actions.seen}", "facet" in actions.seen)
    }
}
