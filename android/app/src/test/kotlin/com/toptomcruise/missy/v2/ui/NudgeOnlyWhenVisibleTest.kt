package com.toptomcruise.missy.v2.ui

import android.app.Application
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/** 票 #372：第一次輕推要在使用者看得到那張卡時才播；還在畫面外就播完等於沒提示。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class NudgeOnlyWhenVisibleTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private class NudgeActions : T1Actions {
        val seen = mutableSetOf<String>()
        override fun todoNudgeSeen(key: String): Boolean = key in seen
        override fun markTodoNudgeSeen(key: String) { seen += key }
    }

    @Test
    fun 商機頁下方的待辦_捲到看得見才輕推() {
        // 票 #538 後待辦排在客戶在意的事上面：用已收掉的紀錄佔位（不吃掉 added 輕推），讓第一件可滑待辦排在畫面外，測捲到才輕推。
        val base = catalogUi(T1StateId.S23)
        val deal = requireNotNull(base.dealPage)
        val fillers = (1..12).map { i ->
            deal.todos.first().copy(
                todoId = "todo_filler_$i",
                text = "第 $i 件前置確認事項：整理門市設備規格與時程對照表寄給客戶窗口",
                closedByUpdate = true,
            )
        }
        val targetTodo = deal.todos.first()
        val ui = base.copy(dealPage = deal.copy(todos = fillers + targetTodo))
        val title = "todo-open:${targetTodo.todoId}"
        val actions = NudgeActions()
        fun x() = compose.onNodeWithTag(title).fetchSemanticsNode().positionInRoot.x

        compose.mainClock.autoAdvance = false
        compose.setContent { T1CatalogScreen(ui, actions = actions) }
        compose.mainClock.advanceTimeBy(3_000)
        val top = compose.onNodeWithTag(title).fetchSemanticsNode().positionInRoot.y
        val screen = compose.onRoot().fetchSemanticsNode().size.height
        assertTrue("前提：一打開時待辦在畫面外（top=$top，螢幕高 $screen）", top >= screen)

        val rest = x()
        // 手指往上滑，把待辦帶進畫面。
        compose.onRoot().performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.2f) }
        var travel = 0f
        repeat(200) {
            compose.mainClock.advanceTimeBy(16)
            travel = maxOf(travel, abs(x() - rest))
        }
        val now = compose.onNodeWithTag(title).fetchSemanticsNode().positionInRoot.y
        assertTrue("前提：滑完待辦要在畫面內（top=$now）", now < screen * 0.8f)
        assertTrue("捲到待辦時要輕推給使用者看（實測位移 ${travel / 2}dp，已記成播過：${actions.seen}）", travel / 2 > 30f)
    }
}
