package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/**
 * 目前 main 的資料庫是第 6 版（已跑完 1.sqm～5.sqm）。升級只補聯絡人兩張表，
 * 既有錄音、草稿、案子、通話標籤都要原封不動。
 */
class ContactMigrationTest {
    private val clock = FixedClock()

    @Test
    fun `目前 main 第 6 版資料庫升級只補聯絡人表，錄音草稿案子通話標籤不變`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val started = 1_700_000_000_000L
        val vault = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        vault.saveSession(
            Recording_session(
                recording_id = "rec_keep",
                workspace_id = "ws_test",
                device_id = "device_test",
                meeting_id = "",
                brand_id = "brand_keep",
                started_at = started,
                ended_at = started + 60_000,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = started + 7L * 86_400_000,
                transcript_expires_at = started + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        vault.insertCallLabelIfAbsent("rec_keep", "INCOMING", "林玉芬")
        vault.saveDraft(
            draft {
                workspaceId = "ws_test"
                draftId = "draft_keep"
                recordingId = "rec_keep"
                revision = 3
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "升級前就有的草稿" }
                todos.add(
                    todoCard {
                        workspaceId = "ws_test"
                        todoId = "todo_keep"
                        draftId = "draft_keep"
                        text = "升級前就有的待辦"
                        state = TodoState.TODO_STATE_ADDED
                        revision = 2
                        due = todoDue {
                            state = TodoDueState.TODO_DUE_STATE_FIXED
                            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                            dueDate = "2026-12-20"
                        }
                    },
                )
            },
        )
        vault.saveDeal(
            Deal.newBuilder()
                .setWorkspaceId("ws_test")
                .setDealId("deal_keep")
                .setBrandId("brand_keep")
                .setBrandDisplayName("山霧設計")
                .setShortName("升級前的商機")
                .setRevision(4)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(2))
                .build(),
        )

        // 回到目前 main 的第 6 版形狀：其他表都一樣，只少 contact / contact_brand。
        assertTrue(hasTable(driver, "contact"))
        assertTrue(hasTable(driver, "contact_brand"))
        driver.execute(null, "DROP TABLE contact_brand", 0)
        driver.execute(null, "DROP TABLE contact", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 6", 0)
        assertFalse(hasTable(driver, "contact"))

        MissyDatabase.Schema.migrate(driver, 6, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "contact"), "升級後要補上 contact")
        assertTrue(hasTable(driver, "contact_brand"), "升級後要補上 contact_brand")
        val upgraded = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        assertEquals(started, upgraded.session("rec_keep")?.started_at)
        assertEquals("brand_keep", upgraded.session("rec_keep")?.brand_id)
        assertEquals("INCOMING", upgraded.callLabel("rec_keep")?.direction)
        assertEquals("林玉芬", upgraded.callLabel("rec_keep")?.counterpart_name)
        assertEquals("升級前就有的草稿", upgraded.draft("draft_keep").summary.conclusion)
        assertEquals("升級前就有的待辦", upgraded.todo("todo_keep")?.text)
        assertEquals("2026-12-20", upgraded.todo("todo_keep")?.due?.dueDate)
        assertEquals("brand_keep", upgraded.deal("deal_keep")?.brandId)
        assertEquals("山霧設計", upgraded.deal("deal_keep")?.brandDisplayName)
        assertEquals("升級前的商機", upgraded.deal("deal_keep")?.shortName)
        assertEquals(4, upgraded.deal("deal_keep")?.revision)

        val created = upgraded.createContact(
            ContactDraft(name = "升級後新增", brandIds = listOf("brand_keep"), phone = "0912-345-678"),
        )
        assertTrue(created is ContactWriteResult.Saved, "升級後聯絡人表要能正常寫入：$created")
        assertEquals("升級後新增", upgraded.contact((created as ContactWriteResult.Saved).contact.id)?.name)
    }

    private fun hasTable(driver: JdbcSqliteDriver, name: String): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            mapper = { cursor -> QueryResult.Value(cursor.next().value && cursor.getLong(0) == 1L) },
            parameters = 1,
            binders = { bindString(0, name) },
        ).value
}
