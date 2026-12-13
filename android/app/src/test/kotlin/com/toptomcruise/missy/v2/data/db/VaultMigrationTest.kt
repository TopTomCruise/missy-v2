package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 舊手機的 Vault 沒有 due_reminder：升級只補表，不能重建或清掉既有待辦。 */
class VaultMigrationTest {
    @Test
    fun `舊資料庫升級補上 due_reminder，待辦原封不動`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val vault = Vault(MissyDatabase(driver), FixedClock())
        vault.saveTodo(
            todoCard {
                workspaceId = "ws_test"
                todoId = "todo_keep"
                draftId = "draft_keep"
                text = "升級後還要看得到的待辦"
                state = TodoState.TODO_STATE_ADDED
                due = todoDue {
                    state = TodoDueState.TODO_DUE_STATE_FIXED
                    source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                    dueDate = "2026-12-14"
                }
                revision = 1
            },
        )

        // 回到 v1 的形狀：沒有 due_reminder 這張表。
        driver.execute(null, "DROP TABLE due_reminder", 0)
        driver.execute(null, "PRAGMA user_version = 1", 0)
        MissyDatabase.Schema.migrate(driver, 1, MissyDatabase.Schema.version)

        assertEquals("升級後還要看得到的待辦", vault.todo("todo_keep")?.text)
        vault.putDueReminder("todo_keep", "2026-12-14", DueReminderState.PENDING)
        assertEquals(listOf("todo_keep"), vault.dueReminders().map { it.todoId })
    }
}
