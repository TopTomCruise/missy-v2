package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.summary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.time.ZoneId

/**
 * 保留期限跟登入無關：清理走過這支手機每一個帳號的資料庫，含沒有主人的舊檔。
 * 一個打不開就跳過它，其他照清，下次再試，不刪它的檔。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountRetentionTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val fortyDays: Long = 40L * 24 * 60 * 60 * 1000

    override val appZone: ZoneId get() = taipei

    /** 登入的是乙，或根本沒人登入：甲滿期的原音與逐字稿照刪，草稿保留。 */
    @Test
    fun 保留期限跟登入無關沒人登入或登入的是乙都照清草稿保留() = runBlocking {
        var app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        seedExpired(jia.vault, "rec_jia_old", "ws_jia")
        app.signIn("ws_yi")
        val yi = app.currentAccount()
        seedExpired(yi.vault, "rec_yi_old", "ws_yi")

        // 登入的是乙：甲那一份照清。
        app.accounts.cleanupExpired(clock.nowMs())
        assertExpiredCleaned(jia.vault, "rec_jia_old")
        assertNotNull("甲的草稿依契約保留", jia.vault.draftRow("draft_ws_jia"))

        // 沒人登入、重開（這一支手機沒有任何一組開著）：乙那份照清。
        session.saved = null
        app = launchApp()
        assertNull("重開後沒人登入", app.account)
        app.accounts.cleanupExpired(clock.nowMs())
        val yiVault = Vault(database(fileNameOf("ws_yi")), clock) { taipei }
        assertExpiredCleaned(yiVault, "rec_yi_old")
        assertNotNull("草稿依契約保留", yiVault.draftRow("draft_ws_yi"))
    }

    /** 一個帳號的資料庫打不開：跳過它、其他帳號照清，下次再試，不刪它的檔。 */
    @Test
    fun 一個帳號的資料庫打不開就跳過它其他照清下次再試不刪檔() = runBlocking<Unit> {
        val app = launchApp()
        app.signIn("ws_yi")
        val yi = app.currentAccount()
        seedExpired(yi.vault, "rec_yi_old", "ws_yi")

        // 甲有一份映射，但檔案本身打不開（不是 SQLite）。
        accountPrefs.edit().putString("db:ws_jia", "missy_ws_jia.db").commit()
        // Windows 上 SQLite 開不了唯讀檔：這就是「這個帳號的資料庫打不開」。
        val broken = File(databaseDir, "missy_ws_jia.db").apply {
            writeText("這不是一個 SQLite 檔")
            setReadOnly()
        }
        val brokenSize = broken.length()

        app.accounts.cleanupExpired(clock.nowMs())
        assertExpiredCleaned(yi.vault, "rec_yi_old")
        assertTrue("打不開那一個的檔不能刪", broken.isFile)
        assertEquals("也不能被換成空資料庫", brokenSize, broken.length())

        // 下次再試：再一次也不炸。
        app.accounts.cleanupExpired(clock.nowMs())
        assertTrue(broken.isFile)
        broken.setWritable(true)
    }

    /** 「沒有主人」的舊資料庫：一樣照期限清理。 */
    @Test
    fun 沒有主人的舊資料庫一樣照期限清理() = runBlocking {
        val legacy = Vault(database("missy.db"), clock) { taipei }
        seedExpired(legacy, "rec_legacy_old", workspaceId = "")

        val app = launchApp()
        assertNull("更新後第一次開是登出狀態，舊檔也沒有主人", app.account)

        app.accounts.cleanupExpired(clock.nowMs())
        val after = Vault(database("missy.db"), clock) { taipei }
        assertExpiredCleaned(after, "rec_legacy_old")
        assertNotNull("草稿保留", after.draftRow("draft_legacy"))
        assertTrue("舊檔本身不刪", File(databaseDir, "missy.db").isFile)
    }

    /** 錄音還沒傳完就滿 7 天：照現有規則清原音，不改。 */
    @Test
    fun 錄音還沒傳完就滿七天照現有規則清原音() = runBlocking {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        jia.seedRecording("rec_jia_unfinished", localSegments = listOf(0), startedAtMs = clock.nowMs() - fortyDays)
        val audio = jia.audioFileOf("rec_jia_unfinished", 0)
        assertTrue(audio.isFile)

        app.accounts.cleanupExpired(clock.nowMs())

        assertTrue("原音照期限刪掉", !audio.isFile)
        assertEquals(1L, jia.vault.segment("rec_jia_unfinished", 0)!!.audio_removed)
        assertEquals(
            "段落狀態不改，只是音檔沒了",
            ProcessingCoordinator.PHASE_LOCAL,
            jia.vault.segment("rec_jia_unfinished", 0)!!.state,
        )
        assertTrue("沒傳完也不會偷偷上傳", cloud("ws_jia").uploads.isEmpty())
    }

    // ---------------------------------------------------------------- 測試資料

    private fun fileNameOf(workspaceId: String): String =
        requireNotNull(accountPrefs.getString("db:$workspaceId", null)) { "$workspaceId 沒有資料庫檔" }

    /** 一場 40 天前結束的錄音：原音與逐字稿都已經滿期，草稿留著。 */
    private fun seedExpired(vault: Vault, recordingId: String, workspaceId: String) {
        val started = clock.nowMs() - fortyDays
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = workspaceId,
                device_id = "device_test",
                meeting_id = "",
                brand_id = "",
                started_at = started,
                ended_at = started + 600_000,
                duration_ms = 600_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        val dir = File(databaseDir, "recordings/$recordingId").apply { mkdirs() }
        val audio = File(dir, "00000.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 0,
                start_ms = 0,
                end_ms = 600_000,
                file_path = audio.absolutePath,
                local_digest = "sha256:$recordingId",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = started + 600_000,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 1_200, "滿期的逐字稿")
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId(workspaceId)
                .setDraftId(if (workspaceId.isEmpty()) "draft_legacy" else "draft_$workspaceId")
                .setRecordingId(recordingId)
                .setRevision(1)
                .setSummary(summary { conclusion = "結構化筆記要留下來" })
                .build(),
        )
    }

    private fun assertExpiredCleaned(vault: Vault, recordingId: String) {
        val segment = vault.segment(recordingId, 0)!!
        assertTrue("原音要刪掉：${segment.file_path}", !File(segment.file_path).isFile)
        assertEquals("段落的音檔標記要更新", 1L, segment.audio_removed)
        assertTrue("逐字稿要刪掉", vault.transcriptLines(recordingId).isEmpty())
    }
}
