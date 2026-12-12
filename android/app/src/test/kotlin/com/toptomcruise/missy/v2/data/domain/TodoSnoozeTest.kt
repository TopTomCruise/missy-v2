package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.todoCard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * G：「稍後」到期就回到待辦。草稿頁的清單與首頁的待辦張數用同一個判斷，
 * 不用 worker、不用鬧鐘，讀取時以注入的時鐘判定。
 */
class TodoSnoozeTest {
    private val now = 1_700_000_000_000L

    @Test
    fun `稍後到期回到待辦，還沒到期的不出現`() {
        val all = listOf(
            todo("later", TodoState.TODO_STATE_SNOOZED, now + 60_000),
            todo("due", TodoState.TODO_STATE_SNOOZED, now),
            todo("overdue", TodoState.TODO_STATE_SNOOZED, now - 1),
            todo("added", TodoState.TODO_STATE_ADDED, null),
            todo("suggested", TodoState.TODO_STATE_SUGGESTED, null),
            todo("done", TodoState.TODO_STATE_DONE, null),
            todo("dismissed", TodoState.TODO_STATE_DISMISSED, null),
        )

        val visible = TodoSnooze.visible(all, now)
        assertEquals(listOf("due", "overdue", "added", "suggested"), visible.map { it.todoId })
        // 到期的那張回到「已加入」，可以再加入、稍後、移除。
        assertEquals(TodoState.TODO_STATE_ADDED, visible.first { it.todoId == "due" }.state)
        // 首頁張數與草稿頁清單是同一個判斷。
        assertEquals(visible.size, TodoSnooze.openCount(all, now))
    }

    @Test
    fun `沒有喚回時間的稍後不會自己回來`() {
        val broken = todo("broken", TodoState.TODO_STATE_SNOOZED, null)
        assertEquals(emptyList<String>(), TodoSnooze.visible(listOf(broken), now).map { it.todoId })
        assertEquals(0, TodoSnooze.openCount(listOf(broken), now))
    }

    private fun todo(id: String, state: TodoState, snoozedUntilMs: Long?) = todoCard {
        todoId = id
        draftId = "draft_snooze"
        workspaceId = "ws_test"
        text = "待辦 $id"
        this.state = state
        snoozedUntilMs?.let { snoozedUntil = timestampFromEpochMillis(it) }
        revision = 3
    }
}
