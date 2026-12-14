package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.db.QueryResult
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

/**
 * 從已發佈的 d055da7 beta 升級：那個版本的 Vault 只有目前所有表，沒有 due_reminder。
 * 升級只補表，不能重建或清掉既有待辦。
 */
class VaultMigrationTest {
    @Test
    fun `d055da7 舊資料庫升級只補 due_reminder，待辦與版本原封不動`() {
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

        // 回到 d055da7 的形狀：其他表都一樣，只少 due_reminder；版本 1 沒有這筆遷移。
        driver.execute(null, "DROP TABLE due_reminder", 0)
        driver.execute(null, "PRAGMA user_version = 1", 0)
        assertEquals(false, hasDueReminderTable(driver))

        MissyDatabase.Schema.migrate(driver, 1, MissyDatabase.Schema.version)

        assertEquals(true, hasDueReminderTable(driver))
        assertEquals("升級後還要看得到的待辦", vault.todo("todo_keep")?.text)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_keep")?.state)
        assertEquals(1, vault.todo("todo_keep")?.revision)
        assertEquals("2026-12-14", vault.todo("todo_keep")?.due?.dueDate)
        vault.putDueReminder("todo_keep", "2026-12-14", DueReminderState.PENDING)
        assertEquals(listOf("todo_keep"), vault.dueReminders().map { it.todoId })
    }

    private fun hasDueReminderTable(driver: JdbcSqliteDriver): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'due_reminder'",
            mapper = { cursor ->
                QueryResult.Value(cursor.next().value && cursor.getLong(0) == 1L)
            },
            parameters = 0,
        ).value
}
