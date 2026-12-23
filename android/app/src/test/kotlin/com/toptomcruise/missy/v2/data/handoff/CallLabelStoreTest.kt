package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.dropDealStageColumns
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.CallDirection
import com.toptomcruise.missy.v2.data.domain.CallLabels
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.HANDOFF_ID
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OCCURRED
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.testDatabase
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 本機通話標籤（票 #182）：只存在原手機的 Vault，方向來自交接來源，姓名可空；
 * 同一份重送不新增不覆蓋，重開還在，跟著場次清理，換帳號（自己的 Vault）看不到別人的。
 */
class CallLabelStoreTest {
    private val clock = FixedClock(OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("call-label-")
    private val vault = Vault(testDatabase(), clock)
    private val ownership = HandoffFixtures.Ownership()

    @Test
    fun `來電交接記下來電與這通通話，姓名留空`() {
        val stored = stored(store().accept(handoff(source = HandoffSource.PHONE_INCOMING), open()))

        val label = vault.callLabel(stored.recordingId)
        assertEquals("INCOMING", label?.direction)
        assertNull(label?.counterpart_name, "沒有可靠名稱來源時不寫假姓名，也不寫號碼")
        assertEquals("來電", CallLabels.directionLabel(com.toptomcruise.missy.v2.data.domain.CallDirection.INCOMING))
        assertEquals("這通通話", CallLabels.title(label?.counterpart_name))
    }

    @Test
    fun `去電交接記下去電，不從時間或內容猜方向`() {
        val stored = stored(store().accept(handoff(source = HandoffSource.PHONE_OUTGOING), open()))

        assertEquals("OUTGOING", vault.callLabel(stored.recordingId)?.direction)
        assertEquals("去電", CallLabels.directionLabel(com.toptomcruise.missy.v2.data.domain.CallDirection.OUTGOING))
    }

    @Test
    fun `非電話來源與一般場次不建立通話標籤`() {
        for (source in listOf(HandoffSource.CLOUD_PBX, HandoffSource.LINE_CALL, HandoffSource.GOOGLE_MEET)) {
            val id = "hnd_${source.name.lowercase()}_label"
            val stored = stored(store().accept(handoff(handoffId = id, source = source), open()))
            assertNull(vault.callLabel(stored.recordingId), "$source 不是電話，不能猜來電或去電")
        }
        vault.saveSession(session("rec_meeting_label"))
        assertNull(vault.callLabel("rec_meeting_label"), "一般會議沒有通話標籤")
    }

    @Test
    fun `同一份交接重送不新增也不覆蓋既有標籤`() {
        val first = stored(store().accept(handoff(source = HandoffSource.PHONE_INCOMING), open()))
        val second = stored(store().accept(handoff(source = HandoffSource.PHONE_OUTGOING), open()))

        assertTrue(second.duplicate)
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(
            "INCOMING",
            vault.callLabel(first.recordingId)?.direction,
            "重送即使帶著不同方向，也不能覆蓋第一次收下的標籤",
        )
        assertEquals(1, vault.allCallLabels().count { it.recording_id == first.recordingId })
    }

    @Test
    fun `重開 App 的新連線仍讀得到同一個標籤`() {
        val directory = TestDatabaseDirs.newDir("call-label-db-")
        val file = File(directory, "vault.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        try {
            val firstVault = Vault(MissyDatabase(driver), clock)
            val stored = stored(
                CallHandoffStore(firstVault, filesDir, clock, HandoffFixtures.WORKSPACE, "dev", 1, ownership)
                    .accept(handoff(source = HandoffSource.PHONE_OUTGOING), open()),
            )
            driver.close()
            val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
            try {
                val reopened = Vault(MissyDatabase(reopenedDriver), clock)
                assertEquals("OUTGOING", reopened.callLabel(stored.recordingId)?.direction)
            } finally {
                reopenedDriver.close()
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `換另一個帳號的 Vault 看不到甲的標籤`() {
        val mine = stored(store().accept(handoff(source = HandoffSource.PHONE_INCOMING), open()))
        val otherVault = Vault(testDatabase(), clock)

        assertNull(otherVault.callLabel(mine.recordingId), "每個帳號自己的 Vault 才看得到自己的通話標籤")
        assertTrue(otherVault.allCallLabels().isEmpty())
    }

    @Test
    fun `只收已授權且唯一的顯示名，電話號碼不算姓名`() {
        assertEquals("和林玉芬的通話", CallLabels.title("林玉芬"))
        assertEquals("和林玉芬的通話", CallLabels.title("  林玉芬  "))
        assertEquals("這通通話", CallLabels.title(null))
        assertEquals("這通通話", CallLabels.title("   "))
        assertEquals("這通通話", CallLabels.title("0912-345-678"), "電話號碼不可當姓名顯示")
        assertEquals("這通通話", CallLabels.title("+886 912 345 678"), "電話號碼不可當姓名顯示")
        assertEquals("這通通話", CallLabels.title("0912345678"))
    }

    @Test
    fun `顯示名寫入後可讀回，重複寫入不覆蓋第一次`() {
        vault.saveSession(session("rec_named"))
        vault.insertCallLabelIfAbsent("rec_named", "INCOMING", "林玉芬")
        vault.insertCallLabelIfAbsent("rec_named", "OUTGOING", "別人")

        val label = vault.callLabel("rec_named")
        assertEquals("INCOMING", label?.direction)
        assertEquals("林玉芬", label?.counterpart_name)
    }

    @Test
    fun `舊版資料庫升級到有新表，原場次與逐字稿資料原封不動`() {
        Class.forName("org.sqlite.JDBC")
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val vault = Vault(MissyDatabase(driver), clock)
        vault.saveSession(session("rec_old"))
        vault.insertCallLabelIfAbsent("rec_old", "INCOMING", null)
        assertTrue(hasTable(driver, "call_label"))

        driver.execute(null, "DROP TABLE call_label", 0)
        driver.dropDealStageColumns()
        driver.execute(null, "PRAGMA user_version = 4", 0)
        assertFalse(hasTable(driver, "call_label"))

        MissyDatabase.Schema.migrate(driver, 4, MissyDatabase.Schema.version).value

        assertTrue(hasTable(driver, "call_label"), "升級後要補上 call_label")
        val upgraded = Vault(MissyDatabase(driver), clock)
        assertEquals(OCCURRED, upgraded.session("rec_old")?.started_at, "舊場次不能被升級清掉")
        upgraded.insertCallLabelIfAbsent("rec_old", "OUTGOING", null)
        assertEquals("OUTGOING", upgraded.callLabel("rec_old")?.direction)
    }

    @Test
    fun `標籤跟著所屬場次的逐字稿清理一起刪除，其他場次不受影響`() {
        val mine = stored(store().accept(handoff(source = HandoffSource.PHONE_INCOMING), open()))
        val otherId = "hnd_other_label"
        val theirs = stored(store().accept(handoff(handoffId = otherId, source = HandoffSource.PHONE_OUTGOING), open()))

        vault.deleteTranscript(mine.recordingId)

        assertNull(vault.callLabel(mine.recordingId), "場次清理後不能留下通話標籤")
        assertEquals("OUTGOING", vault.callLabel(theirs.recordingId)?.direction, "其他場次的標籤照常")
    }

    // ---------------------------------------------------------------- helpers

    private fun store(): CallHandoffStore =
        CallHandoffStore(vault, filesDir, clock, HandoffFixtures.WORKSPACE, "dev_test", 3, ownership)

    private fun stored(result: CallHandoffResult): CallHandoffResult.Stored {
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return result as CallHandoffResult.Stored
    }

    private fun session(recordingId: String) = Recording_session(
        recording_id = recordingId,
        workspace_id = HandoffFixtures.WORKSPACE,
        device_id = "dev_test",
        meeting_id = "",
        brand_id = "",
        started_at = OCCURRED,
        ended_at = OCCURRED + 60_000,
        duration_ms = 60_000,
        segment_count = 1,
        consent_version = 3,
        audio_expires_at = OCCURRED + 7L * 86_400_000,
        transcript_expires_at = OCCURRED + 30L * 86_400_000,
        interrupted_at = null,
    )

    private fun hasTable(driver: JdbcSqliteDriver, name: String): Boolean =
        driver.executeQuery(
            identifier = null,
            sql = "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = ?",
            mapper = { cursor -> QueryResult.Value(cursor.next().value && cursor.getLong(0) == 1L) },
            parameters = 1,
            binders = { bindString(0, name) },
        ).value
}
