package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId

/**
 * 票 #246：目前 main 的 Android 本機資料庫是第 10 版（已跑完 1.sqm～9.sqm）。
 * 升級到第 11 版只補 brand_cache 表，既有錄音、草稿、案子、聯絡人與設定原封不動；
 * 升級後品牌目錄快取能正常寫讀。
 */
class BrandCacheMigrationTest {
    private val clock = FixedClock()

    @Test
    fun `目前 main 第 10 版資料庫升級只補 brand_cache，既有聯絡人草稿案子設定不變`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val started = 1_700_000_000_000L
        val vault = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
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
                .setBrandDisplayName("霧港設計")
                .setShortName("升級前的商機")
                .setRevision(4)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(2))
                .build(),
        )
        val contact = vault.createContact(
            ContactDraft(name = "升級前的聯絡人", brandIds = listOf("brand_keep"), phone = "0912-345-678"),
        )
        assertTrue(contact is ContactWriteResult.Saved)
        vault.setSetting("contact_editor_draft", "{\"name\":\"打到一半\"}")

        // 回到目前 main 的第 10 版形狀：其他表都一樣，只少 brand_cache。
        assertTrue(hasTable(driver, "brand_cache"))
        driver.execute(null, "DROP TABLE brand_cache", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 10", 0)
        assertFalse(hasTable(driver, "brand_cache"))
        assertEquals(10L, userVersion(driver))

        MissyDatabase.Schema.migrate(driver, 10, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "brand_cache"), "升級後要補上 brand_cache")
        val upgraded = Vault(MissyDatabase(driver), clock, { ZoneId.of("Asia/Taipei") })
        assertEquals("升級前就有的草稿", upgraded.draft("draft_keep").summary.conclusion)
        assertEquals("升級前就有的待辦", upgraded.todo("todo_keep")?.text)
        assertEquals("霧港設計", upgraded.deal("deal_keep")?.brandDisplayName)
        assertEquals("升級前的商機", upgraded.deal("deal_keep")?.shortName)
        assertEquals("升級前的聯絡人", upgraded.allContacts().single().name)
        assertEquals("0912-345-678", upgraded.allContacts().single().phone)
        assertEquals("{\"name\":\"打到一半\"}", upgraded.setting("contact_editor_draft"))

        val brand = Brand.newBuilder()
            .setWorkspaceId("ws_test")
            .setBrandId("brand_after")
            .setDisplayName("升級後的新品牌")
            .setRevision(1)
            .setCreatedAt(timestampFromEpochMillis(1))
            .setUpdatedAt(timestampFromEpochMillis(1))
            .build()
        upgraded.replaceBrandCache(listOf(brand))
        assertEquals(listOf("升級後的新品牌"), upgraded.brandCache().map { it.displayName })
    }

    private fun hasTable(driver: JdbcSqliteDriver, name: String): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            mapper = { cursor -> QueryResult.Value(cursor.next().value && cursor.getLong(0) == 1L) },
            parameters = 1,
            binders = { bindString(0, name) },
        ).value

    private fun userVersion(driver: JdbcSqliteDriver): Long =
        driver.executeQuery(
            identifier = null,
            sql = "PRAGMA user_version",
            mapper = { cursor -> QueryResult.Value(if (cursor.next().value) (cursor.getLong(0) ?: -1L) else -1L) },
            parameters = 0,
            binders = { },
        ).value
}
