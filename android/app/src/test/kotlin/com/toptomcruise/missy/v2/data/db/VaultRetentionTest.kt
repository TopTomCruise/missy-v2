package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.Instant
import java.time.ZoneId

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
    fun `已標私人刪除的場次到期清理仍把既有段落標成音檔已移除`() {
        val clock = FixedClock(0L)
        val vault = testVault(clock)
        val filesDir = tempDir()
        val audio = File(tempDir(), "00000.wav").apply { writeBytes(ByteArray(16)) }
        val recordingId = "rec_private_cleanup"
        val draftId = "draft_private_cleanup"
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_test",
                device_id = "device_test",
                meeting_id = "",
                brand_id = "",
                started_at = 0,
                ended_at = 60_000,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = 604_800_000L,
                transcript_expires_at = 30L * 24 * 60 * 60 * 1000,
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 0,
                start_ms = 0,
                end_ms = 60_000,
                file_path = audio.absolutePath,
                local_digest = "sha256:private-cleanup",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = 60_000,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 100, "私人逐字稿")
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(draftId)
                .setRecordingId(recordingId)
                .setRevision(1)
                .setSummary(summary { conclusion = "私人草稿" })
                .build(),
        )
        assertTrue(vault.beginPrivateDeletion(draftId, "tok_private_cleanup", 0L, 4_000L))
        vault.expirePrivateDeletions(4_002L)
        assertTrue(vault.isDraftDeleted(draftId))
        assertTrue(vault.isRecordingDraftDeleted(recordingId))
        assertEquals(0L, vault.segment(recordingId, 0)!!.audio_removed)
        assertTrue(audio.isFile)

        RetentionCleanup.run(vault, filesDir, 604_800_001L)

        assertTrue(!audio.isFile, "檔案要刪掉：${audio.absolutePath}")
        val segment = vault.segment(recordingId, 0)!!
        assertEquals(1L, segment.audio_removed, "既有段落要標成音檔已移除")
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, segment.state)
        assertEquals(1L, segment.attempts)
        assertEquals(60_000L, segment.transcribed_at)
        assertNull(segment.failure)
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

    @Test
    fun `每日清理只清原音與逐字稿，不動還沒到期、仍是 ADDED 的待辦`() {
        val clock = FixedClock(1_700_000_000_000L)
        val vault = testVault(clock)
        val old = session("rec_old", startedAt = clock.now - 31L * 24 * 60 * 60 * 1000)
        vault.saveSession(old)
        vault.saveSegment(segment(old.recording_id, "/tmp/old.wav"))
        vault.appendTranscriptLine(old.recording_id, 0, 0, "講者 1", 0, 100, "舊的逐字稿")
        val due = Instant.ofEpochMilli(clock.now).atZone(ZoneId.of("Asia/Taipei")).toLocalDate().plusDays(1).toString()
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId("draft_keep")
                .setRecordingId("rec_keep")
                .setRevision(1)
                .addTodos(
                    todoCard {
                        workspaceId = "ws_test"
                        todoId = "todo_keep"
                        draftId = "draft_keep"
                        text = "明天要做的待辦"
                        state = TodoState.TODO_STATE_ADDED
                        this.due = todoDue {
                            state = TodoDueState.TODO_DUE_STATE_FIXED
                            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                            dueDate = due
                        }
                        revision = 1
                    },
                )
                .build(),
        )

        // 與 CleanupWorker 相同的清理路徑：先音檔、再逐字稿。
        for (session in vault.expiredAudioSessions(clock.now)) {
            for (segment in vault.segments(session.recording_id)) {
                vault.updateSegment(session.recording_id, segment.idx.toInt(), segment.state, 1, null, null, true)
            }
        }
        for (session in vault.expiredTranscriptSessions(clock.now)) vault.deleteTranscript(session.recording_id)

        val kept = vault.todo("todo_keep")
        assertEquals(TodoState.TODO_STATE_ADDED, kept?.state)
        assertEquals(due, kept?.due?.dueDate)
        assertTrue(vault.transcriptLines(old.recording_id).isEmpty())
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
