package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/**
 * 從目前 main 的第 8 版升級到第 9 版：只補 call_judgement 表，既有錄音、逐字稿、草稿、聯絡人、
 * 通話標籤、行程標籤與交接收據都原封不動。
 */
class CallJudgementMigrationTest {
    private val clock = FixedClock()

    @Test
    fun `目前 main 第 8 版資料庫升級只補判斷表，既有資料不變`() {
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
                consent_version = 0,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        vault.insertCallLabelIfAbsent("rec_keep", "INCOMING", "林玉芬")
        vault.insertMeetingLabelIfAbsent("rec_keep", "舊行程", started, started + 60_000)
        vault.appendTranscriptLine("rec_keep", 0, 0, "講者 1", 0, 1_000, "升級前的逐字稿")
        vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_keep"), phone = "0912-345-678"))
        vault.saveHandoffReceipt(
            Handoff_receipt(
                handoff_id = "hnd_old",
                received_at = started,
                status = "STORED",
                recording_id = "rec_keep",
                reason = null,
            ),
        )
        vault.saveDraft(
            draft {
                workspaceId = "ws_test"
                draftId = "draft_keep"
                recordingId = "rec_keep"
                revision = 3
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "升級前就有的草稿" }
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
                .build(),
        )
        vault.setSetting("draft_snooze:draft_keep", "1766000000000")

        // 回到目前 main 的第 8 版形狀：只有這次新增的 call_judgement 不在。
        assertTrue(hasTable(driver, "call_judgement"))
        driver.execute(null, "DROP TABLE call_judgement", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 8", 0)
        assertFalse(hasTable(driver, "call_judgement"))
        assertEquals(8, userVersion(driver))

        MissyDatabase.Schema.migrate(driver, 8, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "call_judgement"), "升級後要補上 call_judgement")
        assertTrue(hasTable(driver, "deleted_draft"), "升級後要補上 deleted_draft 記號表")
        val columns = columns(driver, "call_judgement")
        assertEquals(listOf("recording_id", "result", "judged_at", "manual_private_at"), columns)
        val upgraded = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        assertEquals(started, upgraded.session("rec_keep")?.started_at)
        assertEquals("INCOMING", upgraded.callLabel("rec_keep")?.direction)
        assertEquals("林玉芬", upgraded.callLabel("rec_keep")?.counterpart_name)
        assertEquals("舊行程", upgraded.meetingLabel("rec_keep")?.title)
        assertEquals("升級前的逐字稿", upgraded.transcriptLines("rec_keep").single().text)
        assertEquals("林玉芬", upgraded.allContacts().single().name)
        assertEquals("hnd_old", upgraded.handoffReceipt("hnd_old")?.handoff_id)
        assertEquals("升級前就有的草稿", upgraded.draft("draft_keep").summary.conclusion)
        assertEquals("山霧設計", upgraded.deal("deal_keep")?.brandDisplayName)
        assertEquals("1766000000000", upgraded.setting("draft_snooze:draft_keep"))
        assertTrue(upgraded.allCallJudgements().isEmpty(), "舊資料不編造判斷結果")

        val saved = upgraded.recordCallJudgementIfAbsent("rec_keep", CallJudgementOutcome.BUSINESS, clock.now)
        assertEquals(CallJudgementOutcome.BUSINESS, saved.result)
        assertEquals(clock.now, upgraded.callJudgement("rec_keep")?.judgedAtMs)
    }

    private fun hasTable(driver: JdbcSqliteDriver, name: String): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            mapper = { cursor -> QueryResult.Value(cursor.next().value && cursor.getLong(0) == 1L) },
            parameters = 1,
            binders = { bindString(0, name) },
        ).value

    private fun userVersion(driver: JdbcSqliteDriver): Int =
        driver.executeQuery(
            identifier = null,
            sql = "PRAGMA user_version",
            mapper = { cursor -> QueryResult.Value(if (cursor.next().value) (cursor.getLong(0) ?: -1L).toInt() else -1) },
            parameters = 0,
        ).value

    private fun columns(driver: JdbcSqliteDriver, table: String): List<String> =
        driver.executeQuery(
            identifier = null,
            sql = "PRAGMA table_info($table)",
            mapper = { cursor ->
                val names = mutableListOf<String>()
                while (cursor.next().value) names += cursor.getString(1).orEmpty()
                QueryResult.Value(names)
            },
            parameters = 0,
        ).value
}
