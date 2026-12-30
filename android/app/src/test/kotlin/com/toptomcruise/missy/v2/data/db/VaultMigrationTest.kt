package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropCallPrefillColumns
import com.toptomcruise.missy.v2.data.dropDealStageColumns
import com.toptomcruise.missy.v2.data.resetLegacyWriteToMutationTable
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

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
        driver.dropDealStageColumns()
        // 那個版本佇列表還叫 mutation（票 #112 之後才改名），先倒回去再跑正式遷移。
        driver.resetLegacyWriteToMutationTable()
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

    @Test
    fun `既有 v2 資料庫（origin_main 形狀，無 deal 與 deal_snapshot）升級到 v3 不丟草稿與待辦`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val taipei = ZoneId.of("Asia/Taipei")
        // 先寫入舊版資料（沒有歸案欄位的草稿、待辦），再退回 origin/main 的 v2 形狀（無 deal / deal_snapshot）。
        val vault = Vault(MissyDatabase(driver), FixedClock(), { taipei })
        val legacyDraft = draft {
            workspaceId = "ws_test"
            draftId = "draft_v2"
            recordingId = "rec_v2"
            revision = 3
            state = DraftState.DRAFT_STATE_READY
            summary = summary { conclusion = "舊版草稿結論" }
            todos.add(
                todoCard {
                    workspaceId = "ws_test"
                    todoId = "todo_v2"
                    draftId = "draft_v2"
                    text = "舊版待辦"
                    state = TodoState.TODO_STATE_ADDED
                    revision = 2
                    due = todoDue {
                        state = TodoDueState.TODO_DUE_STATE_FIXED
                        source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                        dueDate = "2026-12-20"
                    }
                },
            )
        }
        vault.saveDraft(legacyDraft)

        driver.execute(null, "DROP TABLE deal", 0)
        driver.execute(null, "DROP TABLE deal_snapshot", 0)
        driver.execute(null, "ALTER TABLE deleted_draft DROP COLUMN cloud_state", 0)
        driver.execute(null, "ALTER TABLE deleted_draft DROP COLUMN deletion_kind", 0)
        driver.dropCallPrefillColumns()
        driver.resetLegacyWriteToMutationTable()
        driver.execute(null, "PRAGMA user_version = 2", 0)
        assertFalse(hasTable(driver, "deal"))
        assertFalse(hasTable(driver, "deal_snapshot"))

        MissyDatabase.Schema.migrate(driver, 2, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "deal"))
        assertTrue(hasTable(driver, "deal_snapshot"))
        assertEquals("舊版草稿結論", vault.draft("draft_v2").summary.conclusion)
        assertEquals("舊版待辦", vault.todo("todo_v2")?.text)
        assertNull(DealProjection.draftDealUi(vault, "draft_v2", 1_000L, taipei), "舊草稿沒有歸案欄位時不可編造狀態")

        // 升級後的新表可正常寫讀，且 Deal.brandDisplayName 會留在本機。
        val newDeal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId("deal_new")
            .setBrandId("brand_shanwu")
            .setBrandDisplayName("山霧設計")
            .setShortName("新案")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(newDeal)
        assertEquals("新案", vault.deal("deal_new")?.shortName)
        assertEquals("山霧設計", vault.deal("deal_new")?.brandDisplayName)
    }

    @Test
    fun `從舊 PR 提交已建 draft_deal 表的資料庫開新版不失敗也不丟資料`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        // 模擬早期 PR #79 提交留下的 draft_deal 表，然後對 user_version = 2 重跑 2.sqm（含 IF NOT EXISTS）。
        driver.execute(
            null,
            """
            CREATE TABLE draft_deal (
              draft_id TEXT NOT NULL PRIMARY KEY,
              workspace_id TEXT NOT NULL,
              brand_id TEXT NOT NULL,
              deal_id TEXT NOT NULL,
              assignment_status TEXT NOT NULL,
              assignment_source TEXT NOT NULL,
              suggested_short_name TEXT NOT NULL,
              deal_short_name TEXT NOT NULL
            )
            """.trimIndent(),
            0,
        )
        driver.resetLegacyWriteToMutationTable()
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 2", 0)
        MissyDatabase.Schema.migrate(driver, 2, MissyDatabase.Schema.version).value
        val vault = Vault(MissyDatabase(driver), FixedClock(), { ZoneId.of("Asia/Taipei") })
        val deal = Deal.newBuilder()
            .setWorkspaceId("ws_test")
            .setDealId("deal_a")
            .setBrandId("brand_qinghe")
            .setBrandDisplayName("晴禾選品")
            .setShortName("五店擴點")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        vault.saveDeal(deal)
        assertEquals("五店擴點", vault.deal("deal_a")?.shortName)
        assertEquals("晴禾選品", vault.deal("deal_a")?.brandDisplayName)
    }

    private fun hasTable(driver: JdbcSqliteDriver, name: String): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            mapper = { cursor -> QueryResult.Value(cursor.next().value && cursor.getLong(0) == 1L) },
            parameters = 1,
            binders = { bindString(0, name) },
        ).value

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
