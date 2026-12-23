package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/**
 * 目前 main 的資料庫是第 7 版（已跑完 1.sqm～6.sqm，含聯絡人表）。
 * 升到第 8 版只補 meeting_label，既有錄音、通話標籤、聯絡人、草稿、案子與待辦都不變。
 */
class MeetingLabelMigrationTest {
    private val clock = FixedClock(1_700_000_000_000L)

    @Test
    fun `目前 main 第 7 版資料庫升級只補行程標籤表，既有資料全不變`() {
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
                meeting_id = "work|ev1|0",
                brand_id = "brand_keep",
                started_at = started,
                ended_at = started + 60_000,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 0,
                audio_expires_at = started + 7L * 86_400_000,
                transcript_expires_at = started + 30L * 86_400_000,
                interrupted_at = null,
            ),
        )
        vault.insertCallLabelIfAbsent("rec_keep", "INCOMING", "林玉芬")
        val created = vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_keep"), phone = "0912-345-678"))
        assertTrue(created is com.toptomcruise.missy.v2.data.contact.ContactWriteResult.Saved)
        val contactId = (created as com.toptomcruise.missy.v2.data.contact.ContactWriteResult.Saved).contact.id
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

        // 回到目前 main 第 7 版形狀：只少 meeting_label。
        assertTrue(hasTable(driver, "meeting_label"))
        driver.execute(null, "DROP TABLE meeting_label", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 7", 0)
        assertFalse(hasTable(driver, "meeting_label"))

        MissyDatabase.Schema.migrate(driver, 7, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "meeting_label"), "升級後要補上 meeting_label")
        assertTrue(hasTable(driver, "contact"), "目前 main 的聯絡人表要留著")
        val upgraded = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        assertEquals(started, upgraded.session("rec_keep")?.started_at)
        assertEquals("work|ev1|0", upgraded.session("rec_keep")?.meeting_id)
        assertEquals("brand_keep", upgraded.session("rec_keep")?.brand_id)
        assertEquals("INCOMING", upgraded.callLabel("rec_keep")?.direction)
        assertEquals("林玉芬", upgraded.callLabel("rec_keep")?.counterpart_name)
        assertEquals("林玉芬", upgraded.contact(contactId)?.name)
        assertEquals("升級前就有的草稿", upgraded.draft("draft_keep").summary.conclusion)
        assertEquals("升級前就有的待辦", upgraded.todo("todo_keep")?.text)
        assertEquals("brand_keep", upgraded.deal("deal_keep")?.brandId)
        assertEquals("升級前的商機", upgraded.deal("deal_keep")?.shortName)
        assertNull(upgraded.meetingLabel("rec_keep"), "升級前沒有行程標籤表，不會無中生有")

        upgraded.insertMeetingLabelIfAbsent("rec_keep", "升級後新增的標題", 1_000, 2_000)
        assertEquals("升級後新增的標題", upgraded.meetingLabel("rec_keep")?.title)
        assertEquals(1_000L, upgraded.meetingLabel("rec_keep")?.start_ms)
        assertEquals(2_000L, upgraded.meetingLabel("rec_keep")?.end_ms)
        assertNull(upgraded.meetingLabel("rec_missing"))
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
