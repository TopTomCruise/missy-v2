package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealNote
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.dropCallPrefillColumns
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** 票 #396：16.sqm 商機多兩欄（紀錄版本、最後紀錄日）；晚到的舊回應不蓋掉較新的紀錄。 */
class DealNotesMigrationTest {
    private val clock = FixedClock()

    private fun vault(driver: JdbcSqliteDriver) = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })

    private fun driver(): JdbcSqliteDriver {
        Class.forName("org.sqlite.JDBC")
        return JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { MissyDatabase.Schema.create(it).value }
    }

    private fun deal(notesRevision: Long, lastNoteOn: String): Deal = Deal.newBuilder()
        .setWorkspaceId("ws_test")
        .setDealId("deal_keep")
        .setBrandId("brand_keep")
        .setShortName("升級前的商機")
        .setRevision(4)
        .setCreatedAt(timestampFromEpochMillis(1))
        .setUpdatedAt(timestampFromEpochMillis(2))
        .setNotesRevision(notesRevision)
        .setLastNoteOn(lastNoteOn)
        .build()

    private fun snapshot(deal: Deal, vararg notes: String): DealSnapshot = DealSnapshot.newBuilder()
        .setWorkspaceId("ws_test")
        .setDeal(deal)
        .addAllNotes(notes.map { DealNote.newBuilder().setNoteId(it).setText(it).setOccurredOn("2026-12-01").build() })
        .build()

    @Test
    fun `第 16 版升級_舊商機沒有紀錄_版本與更新時間不動`() {
        val driver = driver()
        driver.execute(null, "ALTER TABLE deal DROP COLUMN notes_revision", 0)
        driver.execute(null, "ALTER TABLE deal DROP COLUMN last_note_on", 0)
        driver.execute(null, "ALTER TABLE deleted_draft DROP COLUMN cloud_state", 0)
        driver.execute(null, "ALTER TABLE deleted_draft DROP COLUMN deletion_kind", 0)
        driver.dropCallPrefillColumns()
        driver.execute(
            null,
            "INSERT INTO deal(deal_id, workspace_id, brand_id, brand_display_name, short_name, revision, created_at, updated_at, sort_order, pending, stage, stage_history_json) " +
                "VALUES ('deal_keep', 'ws_test', 'brand_keep', '霧港設計', '升級前的商機', 4, 1, 2, 3, 0, 3, '')",
            0,
        )

        MissyDatabase.Schema.migrate(driver, 16, MissyDatabase.Schema.version).value

        val row = vault(driver).dealRow("deal_keep")!!
        assertEquals(
            listOf("升級前的商機", 4L, 2L, 3L, 3L, 0L, ""),
            listOf(row.short_name, row.revision, row.updated_at, row.sort_order, row.stage, row.notes_revision, row.last_note_on),
        )
    }

    @Test
    fun `晚到的舊清單與舊快照_不把剛記的紀錄蓋掉`() {
        val vault = vault(driver())
        vault.saveNoteResult("ws_test", deal(2, "2026-12-01"), snapshot(deal(2, "2026-12-01"), "剛記的").notesList)

        // 背景補拉比記紀錄早出發、晚回來。
        vault.saveDeal(deal(1, ""))
        vault.saveDealSnapshot(snapshot(deal(1, "")))

        assertEquals("2026-12-01", vault.deal("deal_keep")!!.lastNoteOn)
        assertEquals(listOf("剛記的"), vault.dealSnapshot("deal_keep")!!.notesList.map { it.text })
    }

    @Test
    fun `別台刪掉最後一筆_新版本的空清單要蓋過去`() {
        val vault = vault(driver())
        vault.saveNoteResult("ws_test", deal(1, "2026-12-01"), snapshot(deal(1, "2026-12-01"), "舊的").notesList)

        vault.saveDealSnapshot(snapshot(deal(2, "")))

        assertEquals(emptyList<DealNote>(), vault.dealSnapshot("deal_keep")!!.notesList)
    }
}
