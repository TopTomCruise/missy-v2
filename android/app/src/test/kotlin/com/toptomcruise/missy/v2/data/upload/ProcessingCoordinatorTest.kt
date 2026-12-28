package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException

class ProcessingCoordinatorTest {
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var coordinator: ProcessingCoordinator
    private lateinit var file: File

    @BeforeEach
    fun setUp() {
        val clock = FixedClock()
        vault = testVault(clock)
        api = FakeCloudApi()
        file = File(tempDir(), "00000.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSession(
            Recording_session(
                recording_id = "rec_test",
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
                recording_id = "rec_test",
                idx = 0,
                start_ms = 0,
                end_ms = 600_000,
                file_path = file.absolutePath,
                local_digest = "sha256:abc",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_test")
            .setRecordingId("rec_test")
            .setRevision(1)
            .build()
        coordinator = ProcessingCoordinator(
            vault,
            api,
            SegmentUploader(api, { emptyList() }),
            clock,
            timezone = { "Asia/Taipei" },
        )
    }

    @Test
    fun `暫時失敗回重試，下一次成功才建草稿`() = runBlocking {
        var calls = 0
        api.uploadResponse = {
            calls++
            if (calls == 1) {
                failed()
            } else {
                transcribed()
            }
        }
        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_test"))
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, vault.segment("rec_test", 0)!!.state)
        assertEquals(1, vault.segment("rec_test", 0)!!.attempts)

        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, vault.segment("rec_test", 0)!!.state)
        assertEquals("我們先用POS。", vault.transcriptLines("rec_test").single().text)
        assertEquals("draft_test", vault.latestDraft()!!.draft_id)
    }

    @Test
    fun `第一次回應遺失，第二次 process 仍補回完整逐字稿`() = runBlocking {
        var calls = 0
        api.uploadResponse = {
            calls++
            if (calls == 1) throw ApiException.network(IOException("回應在網路上遺失"))
            transcribed()
        }

        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_test"))
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, vault.segment("rec_test", 0)!!.state)
        assertEquals(1, vault.segment("rec_test", 0)!!.attempts)

        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, vault.segment("rec_test", 0)!!.state)
        assertEquals(1, vault.transcriptLines("rec_test").size)
        assertEquals("我們先用POS。", vault.transcriptLines("rec_test").single().text)
        assertEquals(2, api.uploads.size)
    }

    @Test
    fun `雲端成功但沒有聲音的段落仍是 transcribed，不是失敗`() = runBlocking {
        val second = File(tempDir(), "00001.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_test",
                idx = 1,
                start_ms = 600_000,
                end_ms = 1_200_000,
                file_path = second.absolutePath,
                local_digest = "sha256:def",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = 1,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine("rec_test", 0, 1, "講者 1", 600_000, 601_200, "第二段有轉到")
        api.uploadResponse = { silentTranscribed() }

        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, vault.segment("rec_test", 0)!!.state)
        assertEquals(1, vault.transcriptLines("rec_test").size)
        assertEquals(1L, vault.transcriptLines("rec_test").single().segment_index)
        assertEquals(1, api.draftCalls.size)
    }

    @Test
    fun `整場都沒有內容時維持 empty transcript，且不呼叫草稿 API`() = runBlocking {
        api.uploadResponse = { silentTranscribed() }

        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Failed)
        assertEquals(ProcessingCoordinator.PHASE_TRANSCRIBED, vault.segment("rec_test", 0)!!.state)
        assertTrue(vault.transcriptLines("rec_test").isEmpty())
        assertTrue(api.draftCalls.isEmpty())
        val processing = vault.processing("rec_test")!!
        assertEquals(ProcessingCoordinator.PHASE_FAILED, processing.phase)
        assertEquals(ProcessingCoordinator.DRAFT_EMPTY_TRANSCRIPT, processing.detail)
    }

    @Test
    fun `缺段補上後逐字稿依時間排序，既有段落的人工修改留在原行`() = runBlocking {
        val second = File(tempDir(), "00001.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_test",
                idx = 1,
                start_ms = 600_000,
                end_ms = 1_200_000,
                file_path = second.absolutePath,
                local_digest = "sha256:def",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        var firstSegmentCalls = 0
        api.uploadResponse = { call ->
            if (call.index == 0) {
                firstSegmentCalls++
                if (firstSegmentCalls == 1) failed() else transcribed(text = "第一段補上。")
            } else {
                transcribed(index = 1, startMs = 600_000, text = "第二段先到。")
            }
        }

        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_test"))
        val edited = vault.transcriptLines("rec_test").single()
        val editedOrdinal = edited.ordinal
        vault.editTranscriptLine("rec_test", editedOrdinal.toInt(), "第二段改過。")

        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        val lines = vault.transcriptLines("rec_test")
        assertEquals(listOf("第一段補上。", "第二段改過。"), lines.map { it.text })
        assertEquals(listOf(0L, 600_000L), lines.map { it.start_ms })
        assertEquals(editedOrdinal, lines.single { it.text == "第二段改過。" }.ordinal)
        assertEquals(1L, lines.single { it.text == "第二段改過。" }.human_edited)

        val sent = api.draftCalls.single().transcript
        assertEquals(listOf("第一段補上。", "第二段改過。"), sent.map { it.text })
        assertEquals(listOf(0L, 600_000L), sent.map { it.startMs })
    }

    @Test
    fun `同一段寫入兩次只保留一份逐字稿`() = runBlocking {
        api.uploadResponse = { transcribed(text = "同一段。") }
        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        assertEquals(1, vault.transcriptLines("rec_test").size)

        vault.updateSegment(
            recordingId = "rec_test",
            index = 0,
            state = ProcessingCoordinator.PHASE_LOCAL,
            attempts = 0,
            failure = null,
            transcribedAt = null,
            audioRemoved = false,
        )
        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        assertEquals(1, vault.transcriptLines("rec_test").size)
        assertEquals("同一段。", vault.transcriptLines("rec_test").single().text)
    }

    @Test
    fun `草稿請求送結構化逐字稿：講者、時間、原話與會議時區，不再送扁平字串`() = runBlocking {
        api.uploadResponse = { transcribed() }
        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)

        val call = api.draftCalls.single()
        assertEquals("rec_test", call.recordingId)
        assertEquals("brand_1", call.brandId)
        assertEquals(1_700_000_000_000L, call.startedAtMs)
        assertEquals("Asia/Taipei", call.timezone)
        assertEquals(600_000L, call.durationMs)
        assertEquals(1, call.segmentCount)
        assertEquals(1, call.transcript.size)
        assertEquals("講者 1", call.transcript.single().speakerLabel)
        assertEquals(0L, call.transcript.single().startMs)
        assertEquals(1_200L, call.transcript.single().endMs)
        assertEquals("我們先用POS。", call.transcript.single().text)
    }

    @Test
    fun `草稿請求不含行程標題`() = runBlocking {
        val secretTitle = "機密行程標題-只留本機-不送雲端"
        vault.insertMeetingLabelIfAbsent("rec_test", secretTitle, 100, 200)
        api.uploadResponse = { transcribed() }
        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)

        val call = api.draftCalls.single()
        assertTrue(!call.toString().contains(secretTitle), "草稿請求物件不能帶行程標題")
        assertTrue(call.transcript.none { it.text.contains(secretTitle) }, "逐字稿內容不能混入行程標題")
        assertEquals("rec_test", call.recordingId)
        assertEquals("brand_1", call.brandId)
    }

    @Test
    fun `連續三次失敗才標失敗，讓使用者選重試或略過`() = runBlocking {
        api.uploadResponse = { failed() }
        repeat(2) {
            assertEquals(ProcessOutcome.Retry, coordinator.process("rec_test"))
        }
        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Failed)
        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.segment("rec_test", 0)!!.state)
        assertEquals(3, vault.segment("rec_test", 0)!!.attempts)
    }

    @Test
    fun `略過段落後仍可整理，缺段留洞`() = runBlocking {
        // 第二段先轉好，這樣第一段略過後仍有逐字稿可以送整理。
        val second = File(tempDir(), "00001.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_test",
                idx = 1,
                start_ms = 600_000,
                end_ms = 1_200_000,
                file_path = second.absolutePath,
                local_digest = "sha256:def",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = 1,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine("rec_test", 0, 1, "講者 1", 600_000, 601_200, "第二段有轉到")
        api.uploadResponse = { failed() }
        repeat(3) { coordinator.process("rec_test") }
        api.skipResponse = { _, index ->
            TranscriptionJob.newBuilder()
                .setWorkspaceId("ws_test")
                .setRecordingId("rec_test")
                .addSegments(
                    recordingSegment {
                        workspaceId = "ws_test"
                        recordingId = "rec_test"
                        this.index = index
                        startMs = 0
                        endMs = 600_000
                        localDigest = "sha256:abc"
                        state = SegmentState.SEGMENT_STATE_SKIPPED
                    },
                )
                .build()
        }
        assertEquals(SegmentActionOutcome.Accepted, coordinator.skipSegment("rec_test", 0))
        assertTrue(coordinator.process("rec_test") is ProcessOutcome.Ready)
        assertEquals("0:600000", vault.missingRanges("rec_test"))
        assertEquals(ProcessingCoordinator.PHASE_SKIPPED, vault.segment("rec_test", 0)!!.state)
    }

    private fun transcribed(index: Int = 0, startMs: Long = 0, text: String = "我們先用POS。") = segmentUploadResponse {
        segment = recordingSegment {
            workspaceId = "ws_test"
            recordingId = "rec_test"
            this.index = index
            this.startMs = startMs
            endMs = startMs + 600_000
            localDigest = if (index == 0) "sha256:abc" else "sha256:def"
            state = SegmentState.SEGMENT_STATE_TRANSCRIBED
        }
        this.text = text
        segments.add(transcriptSegment {
            speakerLabel = "講者 1"
            this.startMs = startMs
            endMs = startMs + 1_200
            this.text = text
        })
    }

    private fun silentTranscribed() = segmentUploadResponse {
        segment = recordingSegment {
            workspaceId = "ws_test"
            recordingId = "rec_test"
            index = 0
            startMs = 0
            endMs = 600_000
            localDigest = "sha256:abc"
            state = SegmentState.SEGMENT_STATE_TRANSCRIBED
        }
        text = ""
    }

    private fun failed() = segmentUploadResponse {
        segment = recordingSegment {
            workspaceId = "ws_test"
            recordingId = "rec_test"
            index = 0
            startMs = 0
            endMs = 600_000
            localDigest = "sha256:abc"
            state = SegmentState.SEGMENT_STATE_FAILED
        }
    }
}
