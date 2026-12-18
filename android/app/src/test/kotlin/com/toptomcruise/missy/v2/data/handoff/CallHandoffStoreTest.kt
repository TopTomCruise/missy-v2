package com.toptomcruise.missy.v2.data.handoff

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.HANDOFF_ID
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OCCURRED
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.OTHER_WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 助手交接落地（票 #181）：本機多一場已結束的錄音、各段排進上傳；
 * 同一份重送不多第二場；壞掉或中斷的那一份不留半份，其他場次照常。
 */
class CallHandoffStoreTest {
    private val clock = FixedClock(OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("handoff-")
    private val vault = Vault(testDatabase(), clock)

    @Test
    fun `S-148 沒有行事曆事件仍建立一場錄音且不是會議`() {
        val stored = stored(store().accept(handoff(), open()))

        assertFalse(stored.duplicate)
        val session = vault.session(stored.recordingId)!!
        assertEquals("", session.meeting_id, "沒有對到行事曆就沒有 meeting，但仍是一場可整理的錄音")
        assertEquals("", session.brand_id, "這一場的來源是 #184 的範圍，這次不猜品牌")
        assertEquals(OCCURRED, session.started_at, "場次時間是通話發生時間，不是交接時間")
        assertEquals(2_000L, session.duration_ms)
        assertEquals(2L, session.segment_count)
        assertTrue(session.ended_at != null, "交接進來就是已結束的場次，首頁才排得上處理")
        val segments = vault.segments(stored.recordingId)
        assertEquals(listOf(0L, 1L), segments.map { it.idx })
        assertEquals(
            listOf(ProcessingCoordinator.PHASE_LOCAL, ProcessingCoordinator.PHASE_LOCAL),
            segments.map { it.state },
            "兩段都要排進既有分段上傳",
        )
        assertEquals(listOf(0L, 1_000L), segments.map { it.start_ms })
        assertEquals(listOf(1_000L, 2_000L), segments.map { it.end_ms })
        segments.forEach { segment ->
            assertTrue(File(segment.file_path).isFile, "段檔要在本機沙盒：${segment.file_path}")
            assertTrue(segment.local_digest.startsWith("sha256:"), "上了上傳要比對的指紋")
        }
        assertEquals(CallHandoffStore.STATUS_STORED, vault.handoffReceipt(HANDOFF_ID)!!.status)
    }

    @Test
    fun `S-159 同一份交接重送只建立一場錄音`() {
        val first = stored(store().accept(handoff(), open()))
        val second = stored(store().accept(handoff(), open()))

        assertTrue(second.duplicate, "第二份是重送，不是新的一場")
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, vault.allSessions().count { it.recording_id == first.recordingId })
        assertEquals(2, vault.segments(first.recordingId).size, "重送不覆蓋掉第一份的各段")
    }

    @Test
    fun `換一個 Vault 連線後重送仍是同一場`() {
        // 真的資料庫檔：App 重開是新的連線，不是記憶體裡的同一個 Vault。
        val directory = TestDatabaseDirs.newDir("handoff-db-")
        val file = File(directory, "vault.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        try {
            val firstVault = Vault(MissyDatabase(driver), clock)
            val first = stored(
                CallHandoffStore(firstVault, filesDir, clock, WORKSPACE, "dev", 1).accept(handoff(), open()),
            )
            val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
            try {
                val reopened = Vault(MissyDatabase(reopenedDriver), clock)
                val again = stored(
                    CallHandoffStore(reopened, filesDir, clock, WORKSPACE, "dev", 1).accept(handoff(), open()),
                )
                assertTrue(again.duplicate)
                assertEquals(first.recordingId, again.recordingId)
                assertEquals(1, reopened.allSessions().count { it.recording_id == first.recordingId })
            } finally {
                reopenedDriver.close()
            }
        } finally {
            driver.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun `壞 WAV 不留半份錄音且其他場次照常`() {
        vault.saveSession(otherSession("rec_other", startedAt = OCCURRED - 3_600_000))
        val recordingId = HandoffProtocol.recordingIdFor(HANDOFF_ID)

        val result = store().accept(handoff(), open(wavBytes(valid = false)))

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_BAD_AUDIO), result)
        assertNull(vault.session(recordingId))
        assertTrue(vault.segments(recordingId).isEmpty())
        assertFalse(File(filesDir, "recordings/$recordingId").exists(), "不留半份檔")
        assertTrue(vault.session("rec_other") != null, "其他場次照常")
        assertEquals(
            CallHandoffStore.REASON_BAD_AUDIO,
            vault.handoffReceipt(HANDOFF_ID)!!.reason,
            "拒收要留下可查的原因",
        )
    }

    @Test
    fun `壞 WAV 之後同一份重送還是同一個可查的原因`() {
        store().accept(handoff(), open(wavBytes(valid = false)))

        val again = store().accept(handoff(), open())

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_BAD_AUDIO), again, "不重試壞掉的那一份")
    }

    @Test
    fun `讀不到來源那一份不留半份錄音`() {
        val recordingId = HandoffProtocol.recordingIdFor(HANDOFF_ID)

        val result = store().accept(handoff()) { null }

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_STORAGE_FAILED), result)
        assertNull(vault.session(recordingId))
        assertFalse(File(filesDir, "recordings/$recordingId").exists())
        assertEquals(CallHandoffStore.REASON_STORAGE_FAILED, vault.handoffReceipt(HANDOFF_ID)!!.reason)
    }

    @Test
    fun `超過協定上限的交接整份拒收並留下原因`() {
        val tooMany = Handoff(
            handoffId = HANDOFF_ID,
            kind = HandoffKind.AUDIO,
            sourceKind = HandoffSource.PHONE_INCOMING,
            occurredAtMs = OCCURRED,
            durationMs = 1_000,
            complete = true,
            segments = (1..HandoffProtocol.MAX_SEGMENTS + 1).map {
                HandoffSegment(it, HandoffFixtures.segmentUri(HANDOFF_ID, it), 1_000)
            },
        )

        val result = store().accept(tooMany, open())

        assertEquals(CallHandoffResult.Rejected(CallHandoffStore.REASON_TOO_MANY_SEGMENTS), result)
        assertEquals(CallHandoffStore.REASON_TOO_MANY_SEGMENTS, vault.handoffReceipt(HANDOFF_ID)!!.reason)
        assertTrue(vault.allSessions().isEmpty())
    }

    @Test
    fun `沒有音訊的交接不建立空場次`() {
        val metadataOnly = handoff(kind = HandoffKind.METADATA_ONLY, source = HandoffSource.LINE_CALL, segments = 0)

        val result = store().accept(metadataOnly, open())

        assertEquals(CallHandoffResult.NoAudio, result)
        assertTrue(vault.allSessions().isEmpty())
        assertNull(vault.handoffReceipt(HANDOFF_ID), "沒有收下任何東西，不必留收據")
    }

    @Test
    fun `本機檔名只有場次識別與段號，不含電話或姓名`() {
        val stored = stored(store().accept(handoff(), open()))

        val directory = File(filesDir, "recordings/${stored.recordingId}")
        val names = directory.listFiles().orEmpty().map { it.name }.sorted()
        assertEquals(listOf("00000.wav", "00001.wav"), names)
        assertTrue(names.none { it.contains("886") || it.contains("王") }, "檔名不能含電話或姓名：$names")
        val session = vault.session(stored.recordingId)!!
        assertTrue(session.recording_id.matches(Regex("""rec_[0-9a-f]{30}""")))
    }

    @Test
    fun `不同帳號的交接各進自己的金庫`() {
        val otherVault = Vault(testDatabase(), clock)
        val mine = stored(store().accept(handoff(), open()))
        val otherFiles = TestDatabaseDirs.newDir("handoff-other-")
        val theirs = stored(
            CallHandoffStore(otherVault, otherFiles, clock, OTHER_WORKSPACE, "dev_other", 1)
                .accept(handoff(handoffId = "hnd_other_account"), open()),
        )

        assertTrue(theirs.recordingId != mine.recordingId)
        assertNull(otherVault.session(mine.recordingId), "別人的資料庫看不到我這一場")
        assertNull(vault.session(theirs.recordingId))
    }

    // ---------------------------------------------------------------- 測試資料

    private fun store(): CallHandoffStore =
        CallHandoffStore(vault, filesDir, clock, workspaceId = WORKSPACE, deviceId = "dev_test", consentVersion = 3)

    private fun stored(result: CallHandoffResult): CallHandoffResult.Stored {
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return result as CallHandoffResult.Stored
    }

    private fun otherSession(recordingId: String, startedAt: Long) = Recording_session(
        recording_id = recordingId,
        workspace_id = WORKSPACE,
        device_id = "dev_test",
        meeting_id = "",
        brand_id = "",
        started_at = startedAt,
        ended_at = startedAt + 60_000,
        duration_ms = 60_000,
        segment_count = 0,
        consent_version = 3,
        audio_expires_at = startedAt + 7L * 86_400_000,
        transcript_expires_at = startedAt + 30L * 86_400_000,
        interrupted_at = null,
    )
}
