package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.domain.Retention
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** 票 #232：從目前 main 的第 11 版升級只補通話配對表與聯絡人來源，既有資料原封不動。 */
class CallMatchMigrationTest {
    @Test
    fun `第 11 版資料庫升級補配對表與來源欄既有資料不變`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val started = 1_700_000_000_000L
        val vault = Vault(MissyDatabase(driver), FixedClock(), { ZoneId.of("Asia/Taipei") })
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
        vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_keep"), phone = "0912-345-678"))
        vault.saveDeal(
            Deal.newBuilder().setWorkspaceId("ws_test").setDealId("deal_keep").setBrandId("brand_keep")
                .setBrandDisplayName("山霧設計").setShortName("升級前的商機").setRevision(4).build(),
        )

        // 回到目前 main 的第 11 版形狀（brand_cache 已在）：contact_origin 與 local_call_match 都還不存在。
        driver.execute(null, "DROP TABLE contact_origin", 0)
        driver.execute(null, "DROP TABLE local_call_match", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 11", 0)
        assertFalse(hasTable(driver, "local_call_match"))
        assertFalse(hasTable(driver, "contact_origin"))
        assertEquals(11, userVersion(driver))

        MissyDatabase.Schema.migrate(driver, 11, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "local_call_match"), "升級後要補上 local_call_match")
        assertTrue(hasTable(driver, "contact_origin"), "升級後要補上 contact_origin")
        val upgraded = Vault(MissyDatabase(driver), FixedClock(), { ZoneId.of("Asia/Taipei") })
        assertEquals("林玉芬", upgraded.allContacts().single().name)
        assertEquals(ContactOrigin.MANUAL, upgraded.allContacts().single().origin)
        assertEquals("山霧設計", upgraded.deal("deal_keep")?.brandDisplayName)
        assertEquals(started, upgraded.session("rec_keep")?.started_at)
        assertTrue(upgraded.allLocalCallMatches().isEmpty(), "舊資料不編造配對")
        val saved = upgraded.createContact(
            ContactDraft(name = "", brandIds = listOf("brand_keep"), phone = "0900-000-123", origin = ContactOrigin.PHONE_REMEMBER),
        )
        assertNotNull((saved as? com.toptomcruise.missy.v2.data.contact.ContactWriteResult.Saved)?.contact)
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
