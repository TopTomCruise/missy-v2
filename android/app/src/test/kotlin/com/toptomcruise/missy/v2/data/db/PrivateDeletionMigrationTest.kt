package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.dropCallPrefillColumns
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** 第 17 版升到第 18 版：以前就標成私人的記號，升級後要列在「雲端還沒刪」裡（票 #415）。 */
class PrivateDeletionMigrationTest {
    private val clock = FixedClock()

    @Test
    fun `以前就標成私人的記號，升級後排進雲端刪除`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        driver.execute(null, "ALTER TABLE deleted_draft DROP COLUMN cloud_state", 0)
        driver.execute(null, "ALTER TABLE deleted_draft DROP COLUMN deletion_kind", 0)
        driver.dropCallPrefillColumns()
        driver.execute(
            null,
            "INSERT INTO deleted_draft(draft_id, recording_id, deleted_at, identifiers) " +
                "VALUES ('draft_old', 'rec_old', 1700000000000, 'draft_old')",
            0,
        )
        driver.execute(null, "PRAGMA user_version = 17", 0)

        MissyDatabase.Schema.migrate(driver, 17, MissyDatabase.Schema.version).value

        val upgraded = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        val pending = upgraded.cloudDeletions.pending().single()
        assertEquals("draft_old", pending.draftId)
        assertEquals("rec_old", pending.recordingId)
        assertFalse(pending.sentBefore)
        assertEquals(DELETION_KIND_PRIVATE_CALL, pending.deletionKind)
    }
}
