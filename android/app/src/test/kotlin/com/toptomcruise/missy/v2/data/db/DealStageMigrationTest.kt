package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.DealStageActor
import com.toptomcruise.missy.v2.DealStageChange
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.ZoneId

/** 票 #395：手機本機資料庫第 14 版升到第 15 版只補商機階段兩欄；舊回應不蓋掉較新的階段。 */
class DealStageMigrationTest {
    private val clock = FixedClock()

    private fun deal(revision: Long, stage: DealStage, vararg history: DealStageChange): Deal = Deal.newBuilder()
        .setWorkspaceId("ws_test")
        .setDealId("deal_keep")
        .setBrandId("brand_keep")
        .setBrandDisplayName("霧港設計")
        .setShortName("升級前的商機")
        .setRevision(revision)
        .setCreatedAt(timestampFromEpochMillis(1))
        .setUpdatedAt(timestampFromEpochMillis(2))
        .setStage(stage)
        .addAllStageHistory(history.toList())
        .build()

    private fun change(from: DealStage, to: DealStage): DealStageChange = DealStageChange.newBuilder()
        .setFromStage(from)
        .setToStage(to)
        .setChangedAt(timestampFromEpochMillis(5_000))
        .setActor(DealStageActor.DEAL_STAGE_ACTOR_HUMAN)
        .build()

    private fun vault(driver: JdbcSqliteDriver) = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })

    @Test
    fun `舊版資料庫升級_舊商機變潛在_其他欄位不變`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val version = MissyDatabase.Schema.version
        // 回到上一版形狀：deal 沒有階段欄。
        driver.execute(null, "ALTER TABLE deal DROP COLUMN stage", 0)
        driver.execute(null, "ALTER TABLE deal DROP COLUMN stage_history_json", 0)
        driver.execute(
            null,
            "INSERT INTO deal(deal_id, workspace_id, brand_id, brand_display_name, short_name, revision, created_at, updated_at, sort_order, pending) " +
                "VALUES ('deal_keep', 'ws_test', 'brand_keep', '霧港設計', '升級前的商機', 4, 1, 2, 3, 0)",
            0,
        )

        MissyDatabase.Schema.migrate(driver, version - 1, version).value

        val row = vault(driver).dealRow("deal_keep")!!
        assertEquals("升級前的商機", row.short_name)
        assertEquals(4L, row.revision)
        assertEquals(2L, row.updated_at)
        assertEquals(3L, row.sort_order)
        assertEquals(DealStage.DEAL_STAGE_PROSPECT_VALUE.toLong(), row.stage)
        assertEquals(emptyList<DealStageChange>(), vault(driver).deal("deal_keep")!!.stageHistoryList)
    }

    @Test
    fun `存進階段與紀錄再讀出來一樣_晚到的舊版本不蓋掉`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val vault = vault(driver)
        val newer = deal(2, DealStage.DEAL_STAGE_PROPOSAL, change(DealStage.DEAL_STAGE_PROSPECT, DealStage.DEAL_STAGE_PROPOSAL))
        vault.saveDeal(newer)

        // 背景補拉比改階段早出發、晚回來。
        vault.saveDeal(deal(1, DealStage.DEAL_STAGE_PROSPECT))

        val kept = vault.deal("deal_keep")!!
        assertEquals(DealStage.DEAL_STAGE_PROPOSAL, kept.stage)
        assertEquals(2L, kept.revision)
        assertEquals(newer.stageHistoryList, kept.stageHistoryList)
    }
}
