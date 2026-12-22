package com.toptomcruise.missy.v2.data.domain

import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.draft.toEpochMs

/**
 * 「稍後」到期就回到待辦：讀取時以注入的時鐘判斷，不加 worker、不加鬧鐘。
 *
 * 首頁的張數（[openCount]）從草稿頁的清單（[visible]）算出來，兩邊才不會一個顯示、一個不數。
 */
object TodoSnooze {
    /**
     * 「稍後中」全手機只有這一個判斷：喚回時間還沒到。
     * 已加入的稍後後仍是已加入，只多了喚回時間（票 #329）；還沒加入的是稍後狀態。
     * 沒有喚回時間的舊資料不算稍後中，不能讓它永久消失。
     */
    fun isSnoozing(todo: TodoCard, nowMs: Long): Boolean =
        (todo.state == TodoState.TODO_STATE_ADDED || todo.state == TodoState.TODO_STATE_SNOOZED) &&
            todo.hasSnoozedUntil() && todo.snoozedUntil.toEpochMs() > nowMs

    /** 把「稍後」套到一張卡：已加入的維持已加入（提醒照期限響），其他的改成稍後。雲端同一條規則。 */
    fun snoozed(todo: TodoCard, until: Timestamp): TodoCard {
        val state = if (todo.state == TodoState.TODO_STATE_ADDED) todo.state else TodoState.TODO_STATE_SNOOZED
        return todo.toBuilder().setState(state).setSnoozedUntil(until).build()
    }

    private fun isVisible(todo: TodoCard, nowMs: Long): Boolean = when (todo.state) {
        TodoState.TODO_STATE_DONE, TodoState.TODO_STATE_DISMISSED -> false
        else -> !isSnoozing(todo, nowMs)
    }

    /** 畫面上要看得到的卡：稍後中的不列；稍後狀態到期回到「還沒決定」，不替使用者加入；其餘照原樣。 */
    fun visible(todos: List<TodoCard>, nowMs: Long): List<TodoCard> = todos.mapNotNull { todo ->
        if (isVisible(todo, nowMs)) {
            if (todo.state == TodoState.TODO_STATE_SNOOZED) {
                todo.toBuilder().setState(TodoState.TODO_STATE_SUGGESTED).clearSnoozedUntil().build()
            } else {
                todo
            }
        } else {
            null
        }
    }

    /**
     * 還沒決定的張數；已加入的仍在草稿頁，但不用再處理。
     * 停住的卡（[stoppedIds]）一律算一張，即使本機已加入、已移除或還沒到喚回時間：
     * 首頁才不會把「有修改等著重試或放棄」的草稿歸成已處理。
     */
    fun openCount(todos: List<TodoCard>, nowMs: Long, stoppedIds: Set<String> = emptySet()): Int {
        val open = visible(todos, nowMs).filter { it.state != TodoState.TODO_STATE_ADDED }.map { it.todoId }.toSet()
        val stopped = todos.map { it.todoId }.filter { it in stoppedIds }.toSet()
        return (open + stopped).size
    }

    /**
     * 清單要看得見的卡：一般可見的，加上還有被拒絕修改的（即使本機已移除、或稍後還沒到時間）。
     * 停住的卡沒有入口就無法重試或放棄；首頁張數用 [openCount] 並傳入同一組停住 id。
     */
    fun forList(todos: List<TodoCard>, stoppedIds: Set<String>, nowMs: Long): List<TodoCard> {
        val visible = visible(todos, nowMs)
        val shown = visible.map { it.todoId }.toSet()
        return visible + todos.filter { it.todoId in stoppedIds && it.todoId !in shown }
    }
}
