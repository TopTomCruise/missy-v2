package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/** 之後首頁要用的三個查詢：今天到期、過期未處理、用 todo_id 取單件。 */
class VaultTodoQueryTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val today = LocalDate.of(2026, 12, 14)
    private val clock = FixedClock(ZonedDateTime.of(today, java.time.LocalTime.of(10, 0), zone).toInstant().toEpochMilli())
    private val vault = testVault(clock)

    @Test
    fun `今天到期只算已加入；過期未處理不含完成與還沒決定`() {
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId("draft_q")
                .setRecordingId("rec_q")
                .setRevision(1)
                .addTodos(card("added_today", TodoState.TODO_STATE_ADDED, "2026-12-14"))
                .addTodos(card("added_yesterday", TodoState.TODO_STATE_ADDED, "2026-12-13"))
                .addTodos(card("added_tomorrow", TodoState.TODO_STATE_ADDED, "2026-12-15"))
                .addTodos(card("suggested_today", TodoState.TODO_STATE_SUGGESTED, "2026-12-14"))
                .addTodos(card("done_today", TodoState.TODO_STATE_DONE, "2026-12-14"))
                .addTodos(card("at_today", TodoState.TODO_STATE_ADDED, null, dueAt = at(23, 0)))
                .addTodos(card("at_tomorrow", TodoState.TODO_STATE_ADDED, null, dueAt = at(23, 1)))
                .build(),
        )

        assertEquals(setOf("added_today", "at_today"), vault.todosDueOn(today, zone).map { it.todoId }.toSet())
        assertEquals(listOf("added_yesterday"), vault.overdueTodos(today, zone).map { it.todoId })

        // 用 todo_id 取單件：狀態與期限都照資料層，不重算。
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("added_today")?.state)
        assertEquals("2026-12-14", vault.todo("added_today")?.due?.dueDate)
    }

    /** 一筆壞掉的本機待辦只丟那一筆：其他照常讀、照常算今天到期，單件查詢回 null 不丟例外。 */
    @Test
    fun `一筆待辦資料壞掉其他照常讀也照常算今天到期`() {
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId("draft_q")
                .setRecordingId("rec_q")
                .setRevision(1)
                .addTodos(card("added_today", TodoState.TODO_STATE_ADDED, "2026-12-14"))
                .addTodos(card("added_yesterday", TodoState.TODO_STATE_ADDED, "2026-12-13"))
                .build(),
        )
        vault.queries.insertTodoCard(
            todo_id = "broken",
            draft_id = "draft_q",
            state = TodoState.TODO_STATE_ADDED.name,
            snoozed_until = null,
            revision = 1,
            payload_json = "{ not a todo",
        )

        assertEquals(setOf("added_today"), vault.todosDueOn(today, zone).map { it.todoId }.toSet())
        assertEquals(setOf("added_today", "added_yesterday"), vault.allTodos().map { it.todoId }.toSet())
        assertEquals(1, vault.overdueTodos(today, zone).size)
        assertEquals(null, vault.todo("broken"))
        assertEquals(setOf("added_today", "added_yesterday"), vault.todos("draft_q").map { it.todoId }.toSet())
    }

    private fun at(hour: Int, dayOffset: Long = 0): Long =
        ZonedDateTime.of(today.plusDays(dayOffset), java.time.LocalTime.of(hour, 0), zone).toInstant().toEpochMilli()

    private fun card(id: String, initialState: TodoState, dueDate: String?, dueAt: Long? = null) = todoCard {
        workspaceId = "ws_test"
        todoId = id
        draftId = "draft_q"
        text = "待辦 $id"
        this.state = initialState
        due = todoDue {
            this.state = if (dueDate == null && dueAt == null) TodoDueState.TODO_DUE_STATE_PENDING else TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate?.let { this.dueDate = it }
            dueAt?.let { this.dueAt = timestampFromEpochMillis(it) }
        }
        revision = 1
    }
}
