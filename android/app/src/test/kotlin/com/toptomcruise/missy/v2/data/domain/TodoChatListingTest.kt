package com.toptomcruise.missy.v2.data.domain

import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import java.io.File
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 票 #419：問 Missy「還有什麼沒做」列哪些，雲端與手機讀同一份案例。 */
class TodoChatListingTest {
    @Test
    fun 同一組案例_手機列出的就是標listed的那幾件() {
        val dir = System.getProperty("missy.contractVectors") ?: error("少了 missy.contractVectors")
        val cases = JSONObject(File(dir, "todo-chat-listing.json").readText()).getJSONArray("cases")
        val items = (0 until cases.length()).map(cases::getJSONObject)
        val now = 1_800_000_000_000L
        val todos = items.map { item ->
            val todo = TodoCard.newBuilder()
                .setTodoId(item.getString("text"))
                .setState(TodoState.valueOf(item.getString("state")))
            when (item.getString("snooze")) {
                "future" -> todo.snoozedUntil = Timestamp.newBuilder().setSeconds(now / 1000 + 3600).build()
                "past" -> todo.snoozedUntil = Timestamp.newBuilder().setSeconds(now / 1000 - 3600).build()
            }
            todo.build()
        }

        assertEquals(
            items.filter { it.getBoolean("listed") }.map { it.getString("text") },
            TodoSnooze.visible(todos, now).map { it.todoId },
        )
    }
}
