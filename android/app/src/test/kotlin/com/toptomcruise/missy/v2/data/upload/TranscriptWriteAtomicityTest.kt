package com.toptomcruise.missy.v2.data.upload

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class TranscriptWriteAtomicityTest {
    @Test
    fun `逐字稿寫到一半失敗時段落仍是 local，且不留下半份逐字稿`() = runBlocking {
        val clock = FixedClock()
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val vault = Vault(MissyDatabase(driver), clock)
        val file = File(tempDir(), "00000.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSession(
            Recording_session(
                recording_id = "rec_atomic",
                workspace_id = "ws_test",
                device_id = "device_test",
                meeting_id = "meeting_1",
                brand_id = "brand_1",
                started_at = clock.now,
                ended_at = clock.now + 600_000,
                duration_ms = 600_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(clock.now),
                transcript_expires_at = Retention.transcriptExpiresAt(clock.now),
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_atomic",
                idx = 0,
                start_ms = 0,
                end_ms = 600_000,
                file_path = file.absolutePath,
                local_digest = "sha256:atomic",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        driver.execute(
            null,
            """
            CREATE TRIGGER fail_transcript_insert
            BEFORE INSERT ON transcript_line
            WHEN NEW.text = 'boom'
            BEGIN
              SELECT RAISE(ABORT, 'boom');
            END;
            """.trimIndent(),
            0,
        )
        val api = FakeCloudApi()
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_atomic")
            .setRecordingId("rec_atomic")
            .setRevision(1)
            .build()
        api.uploadResponse = {
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = "ws_test"
                    recordingId = "rec_atomic"
                    index = 0
                    startMs = 0
                    endMs = 600_000
                    localDigest = "sha256:atomic"
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "第一行第二行"
                segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 0; endMs = 100; text = "ok" })
                segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 200; endMs = 300; text = "boom" })
            }
        }
        val coordinator = ProcessingCoordinator(vault, api, SegmentUploader(api, { emptyList() }), clock)

        var failed = false
        try {
            coordinator.process("rec_atomic")
        } catch (_: Exception) {
            failed = true
        }

        assertTrue(failed, "插入第二行時應該失敗")
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, vault.segment("rec_atomic", 0)!!.state)
        assertTrue(vault.transcriptLines("rec_atomic").isEmpty())
    }
}
