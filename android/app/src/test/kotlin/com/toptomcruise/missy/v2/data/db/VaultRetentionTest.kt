package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VaultRetentionTest {
    @Test
    fun `原音 7 天到期、逐字稿 30 天到期`() {
        val started = 1_700_000_000_000L
        assertEquals(started + 7L * 24 * 60 * 60 * 1000, Retention.audioExpiresAt(started))
        assertEquals(started + 30L * 24 * 60 * 60 * 1000, Retention.transcriptExpiresAt(started))
        assertTrue(Retention.isExpired(started + 7L * 24 * 60 * 60 * 1000, started + 7L * 24 * 60 * 60 * 1000))
    }

    @Test
    fun `到期清除只動過期的場次`() {
        val clock = FixedClock(1_700_000_000_000L)
        val vault = testVault(clock)
        val old = session("rec_old", startedAt = clock.now - 8L * 24 * 60 * 60 * 1000)
        val recent = session("rec_new", startedAt = clock.now - 1L * 24 * 60 * 60 * 1000)
        vault.saveSession(old)
        vault.saveSession(recent)
        vault.saveSegment(segment(old.recording_id, "/tmp/old.wav"))
        vault.appendTranscriptLine(old.recording_id, 0, 0, "講者 1", 0, 100, "舊的逐字稿")

        assertEquals(listOf("rec_old"), vault.expiredAudioSessions(clock.now).map { it.recording_id })
        assertTrue(vault.expiredTranscriptSessions(clock.now).isEmpty())

        clock.now += 31L * 24 * 60 * 60 * 1000
        assertEquals(setOf("rec_old", "rec_new"), vault.expiredTranscriptSessions(clock.now).map { it.recording_id }.toSet())
        vault.deleteTranscript(old.recording_id)
        assertTrue(vault.transcriptLines(old.recording_id).isEmpty())
    }

    @Test
    fun `未結束的場次是中斷場次`() {
        val vault = testVault()
        vault.saveSession(
            session("rec_live", startedAt = 1000).copy(ended_at = null),
        )
        assertEquals("rec_live", vault.interruptedSession()?.recording_id)
        vault.finishSession("rec_live", endedAt = 2000, durationMs = 1000, segmentCount = 1, interruptedAt = null)
        assertNull(vault.interruptedSession())
    }

    private fun session(id: String, startedAt: Long) = Recording_session(
        recording_id = id,
        workspace_id = "ws_test",
        device_id = "device_test",
        meeting_id = "meeting_1",
        brand_id = "brand_1",
        started_at = startedAt,
        ended_at = startedAt + 1000,
        duration_ms = 1000,
        segment_count = 1,
        consent_version = 3,
        audio_expires_at = Retention.audioExpiresAt(startedAt),
        transcript_expires_at = Retention.transcriptExpiresAt(startedAt),
        interrupted_at = null,
    )

    private fun segment(recordingId: String, path: String) = Recording_segment(
        recording_id = recordingId,
        idx = 0,
        start_ms = 0,
        end_ms = 1000,
        file_path = path,
        local_digest = "sha256:abc",
        state = "SEGMENT_STATE_TRANSCRIBED",
        attempts = 1,
        failure = null,
        transcribed_at = 1,
        audio_removed = 0,
    )
}
