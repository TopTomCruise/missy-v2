package com.toptomcruise.missy.v2.data.draft

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.pendingQuestion
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RefreshMarkTest {
    @Test
    fun `補拉存到一半被關掉，記號還在，重開再補一次`() = runBlocking {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val clock = FixedClock()
        val vault = Vault(MissyDatabase(driver), clock)
        val api = FakeCloudApi()
        val editor = DraftEditor(vault, api, clock, {})
        vault.saveDraft(draft(revision = 2))
        editor.markRefreshNeeded(DRAFT_ID)
        api.draft = draft(revision = 3)
        // 內容存到一半（插入待查時）程式被關掉：清記號跟存內容同一個交易，兩個一起回滾。
        driver.execute(
            null,
            "CREATE TRIGGER fail_refresh_save BEFORE INSERT ON pending_question " +
                "BEGIN SELECT RAISE(ABORT, 'boom'); END;",
            0,
        )
        assertThrows(Exception::class.java) { runBlocking { editor.refresh(DRAFT_ID) } }
        assertEquals("1", vault.setting("draft_needs_refresh:$DRAFT_ID"), "存檔失敗，記號要留著")
        // 重開 App：觸發器已不在，開稿時照記號再補一次。
        driver.execute(null, "DROP TRIGGER fail_refresh_save", 0)
        assertTrue(editor.refreshIfNeeded(DRAFT_ID))
        assertNull(vault.setting("draft_needs_refresh:$DRAFT_ID"))
        assertEquals(3L, vault.pendingRow(PENDING_ID)!!.revision)
        assertEquals("B", vault.pendingRow(PENDING_ID)!!.local_answer)
    }

    private fun draft(revision: Long): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(DRAFT_ID)
        .setRecordingId("rec_test")
        .setRevision(1)
        .addPending(
            pendingQuestion {
                workspaceId = "ws_test"
                pendingId = PENDING_ID
                draftId = DRAFT_ID
                questionKey = "budget"
                status = PendingStatus.PENDING_STATUS_ANSWERED
                this.revision = revision
                confirmable = false
            },
        )
        .addBrandFacts(
            brandFact {
                workspaceId = "ws_test"
                brandFactId = "bf_1"
                pendingId = PENDING_ID
                text = "B"
            },
        )
        .build()

    private companion object {
        const val DRAFT_ID = "draft_refresh_mark"
        const val PENDING_ID = "q_refresh_mark"
    }
}
