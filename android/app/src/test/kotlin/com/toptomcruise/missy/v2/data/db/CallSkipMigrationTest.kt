package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.judgement.CallIdentity
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** 第 13 版升到第 14 版：只補通話識別、略過清單、以後都略過三張表；舊通話不回頭重判。 */
class CallSkipMigrationTest {
    private val clock = FixedClock()

    @Test
    fun `升級只補三張略過用的表，舊的私人判斷不會跑進略過清單`() {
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
                brand_id = "",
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
        vault.recordCallJudgementIfAbsent("rec_keep", CallJudgementOutcome.PERSONAL, started)

        listOf("call_identity", "skipped_call", "skip_rule").forEach { driver.execute(null, "DROP TABLE $it", 0) }
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 12", 0)
        MissyDatabase.Schema.migrate(driver, 12, MissyDatabase.Schema.version).value

        listOf("call_identity", "skipped_call", "skip_rule").forEach { assertTrue(hasTable(driver, it), "缺 $it") }
        val upgraded = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        assertEquals(CallJudgementOutcome.PERSONAL, upgraded.callJudgement("rec_keep")?.result)
        assertTrue(upgraded.callSkips.allSkipped().isEmpty())
        upgraded.callSkips.saveIdentityIfAbsent(
            CallIdentity("rec_keep", CallSourceKind.PHONE, "0912345678", "林玉芬"),
        )
        assertEquals("林玉芬", upgraded.callSkips.identity("rec_keep")?.name)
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
