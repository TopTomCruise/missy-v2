package com.toptomcruise.missy.v2.data.recording

import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.tempDir
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * 行程被強制關閉時，最後一段已經寫到磁碟但沒登記進資料庫。
 * 恢復要依檔案實際長度修標頭、算 digest、登記；重跑冪等；接著錄不能覆寫。
 */
class RecordingRecoveryTest {
    @Test
    fun `未關檔的 WAV 被殺後恢復：幀數、時長、digest 與標頭都正確`() {
        val base = tempDir()
        val vault = testVault()
        val recordingId = "rec_killed"
        vault.saveSession(session(recordingId))
        val directory = SegmentRecorder.directoryFor(base, recordingId).apply { mkdirs() }
        val file = File(directory, "00000.wav")
        val writer = WavSegmentWriter(file, sampleRate = 100)
        // 250 幀＝2.5 秒；刻意不 close，模擬 process 在寫標頭前被殺。
        writer.write(ShortArray(250) { it.toShort() }, 0, 250)
        assertEquals(44 + 500, file.length().toInt())

        val recovered = RecordingRecovery(base, vault, sampleRate = 100).recoverInterrupted()
        writer.close()

        assertEquals(1, recovered)
        val segment = vault.segments(recordingId).single()
        assertEquals(0L, segment.start_ms)
        assertEquals(2500L, segment.end_ms)
        assertEquals("sha256:${sha256(file)}", segment.local_digest)
        assertEquals(RecordingService.SEGMENT_LOCAL, segment.state)

        val bytes = file.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, header.getInt(4))
        assertEquals(bytes.size - 44, header.getInt(40))
        assertEquals(250, header.getInt(40) / 2)

        val session = vault.session(recordingId)
        assertEquals(2500L, session?.duration_ms)
        assertEquals(1L, session?.segment_count)
        assertNull(session?.ended_at)
    }

    @Test
    fun `重跑恢復是冪等的，已登記的段不會重算 digest`() {
        val base = tempDir()
        val vault = testVault()
        val recordingId = "rec_idempotent"
        vault.saveSession(session(recordingId))
        val directory = SegmentRecorder.directoryFor(base, recordingId).apply { mkdirs() }
        val file = File(directory, "00000.wav")
        WavSegmentWriter(file, sampleRate = 100).apply {
            write(ShortArray(250), 0, 250)
            close()
        }
        // 已經登記過的段（例如正常關檔那一批）不能被恢復改寫。
        val registered = File(directory, "00001.wav")
        registered.writeBytes(byteArrayOf(1, 2, 3, 4))
        vault.saveSegment(segment(recordingId, index = 1, file = registered, digest = "sha256:manual"))
        val recovery = RecordingRecovery(base, vault, sampleRate = 100)

        assertEquals(1, recovery.recoverInterrupted())
        val first = vault.segments(recordingId)
        assertEquals(2, first.size)
        assertEquals("sha256:manual", first.first { it.idx == 1L }.local_digest)

        assertEquals(0, recovery.recoverInterrupted())
        val second = vault.segments(recordingId)
        assertEquals(first, second)
    }

    @Test
    fun `0 幀的檔不登記`() {
        val base = tempDir()
        val vault = testVault()
        val recordingId = "rec_empty"
        vault.saveSession(session(recordingId))
        val directory = SegmentRecorder.directoryFor(base, recordingId).apply { mkdirs() }
        WavSegmentWriter(File(directory, "00000.wav"), sampleRate = 100).close()

        assertEquals(0, RecordingRecovery(base, vault, sampleRate = 100).recoverInterrupted())
        assertTrue(vault.segments(recordingId).isEmpty())
    }

    @Test
    fun `正在錄的那一場不掃`() {
        val base = tempDir()
        val vault = testVault()
        val recordingId = "rec_live"
        vault.saveSession(session(recordingId))
        val directory = SegmentRecorder.directoryFor(base, recordingId).apply { mkdirs() }
        WavSegmentWriter(File(directory, "00000.wav"), sampleRate = 100).apply {
            write(ShortArray(100), 0, 100)
            close()
        }
        RecordingRuntime.reset()
        RecordingRuntime.begin(recordingId)
        try {
            assertEquals(0, RecordingRecovery(base, vault, sampleRate = 100).recoverInterrupted())
            assertTrue(vault.segments(recordingId).isEmpty())
        } finally {
            RecordingRuntime.end(recordingId)
            RecordingRuntime.reset()
        }
    }

    @Test
    fun `接著錄的段號接在後面，不覆寫剛救回來的檔案`() {
        val base = tempDir()
        val vault = testVault()
        val recordingId = "rec_resume"
        vault.saveSession(session(recordingId))
        val directory = SegmentRecorder.directoryFor(base, recordingId).apply { mkdirs() }
        val recoveredFile = File(directory, "00000.wav")
        WavSegmentWriter(recoveredFile, sampleRate = 100).apply {
            write(ShortArray(250), 0, 250)
            close()
        }
        assertEquals(1, RecordingRecovery(base, vault, sampleRate = 100).recoverInterrupted())
        val recoveredBytes = recoveredFile.readBytes()

        val segments = mutableListOf<SegmentFile>()
        // 即使呼叫端送舊的 firstIndex=0，也不能蓋掉磁碟上已存在的段。
        SegmentRecorder(directory, sampleRate = 100) { segments += it }.apply {
            start(recordingId, firstIndex = 0)
            write(ShortArray(50), 0, 50)
            finish()
        }

        assertTrue(recoveredBytes.contentEquals(recoveredFile.readBytes()))
        assertEquals(1, segments.single().index)
        assertTrue(File(directory, "00001.wav").isFile)
        assertEquals(1, vault.segments(recordingId).size)
    }

    private fun session(recordingId: String, startedAt: Long = 1000) = Recording_session(
        recording_id = recordingId,
        workspace_id = "ws_test",
        device_id = "device_test",
        meeting_id = "meeting_1",
        brand_id = "brand_1",
        started_at = startedAt,
        ended_at = null,
        duration_ms = 0,
        segment_count = 0,
        consent_version = 3,
        audio_expires_at = Retention.audioExpiresAt(startedAt),
        transcript_expires_at = Retention.transcriptExpiresAt(startedAt),
        interrupted_at = null,
    )

    private fun segment(recordingId: String, index: Int, file: File, digest: String) = Recording_segment(
        recording_id = recordingId,
        idx = index.toLong(),
        start_ms = index * 600_000L,
        end_ms = index * 600_000L + 600_000L,
        file_path = file.absolutePath,
        local_digest = digest,
        state = RecordingService.SEGMENT_LOCAL,
        attempts = 0,
        failure = null,
        transcribed_at = null,
        audio_removed = 0,
    )

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
