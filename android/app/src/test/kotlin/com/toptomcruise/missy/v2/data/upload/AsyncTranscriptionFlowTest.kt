package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.TranscriptionFailure
import com.toptomcruise.missy.v2.TranscriptionJob
import com.toptomcruise.missy.v2.TranscriptionJobState
import com.toptomcruise.missy.v2.TranscriptionPullResponse
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.pendingTranscript
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import com.toptomcruise.missy.v2.transcriptionPullResponse
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException

/** 票 #486：手機分段快傳回 202 不等待，背景完成後拉回暫存逐字稿與草稿，落地後才確認清除。 */
class AsyncTranscriptionFlowTest {
    private val clock = FixedClock()
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var coordinator: ProcessingCoordinator

    @BeforeEach
    fun setUp() {
        vault = testVault(clock)
        api = FakeCloudApi()
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_async")
            .setRecordingId("rec_async")
            .setRevision(1)
            .build()
        api.pullResponse = { com.toptomcruise.missy.v2.TranscriptionPullResponse.getDefaultInstance() }
        seed("rec_async", 2)
        coordinator = ProcessingCoordinator(
            vault,
            api,
            SegmentUploader(api, { emptyList() }),
            clock,
            timezone = { "Asia/Taipei" },
        )
    }

    private fun seed(recordingId: String, count: Int) {
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_test",
                device_id = "device_test",
                meeting_id = "meeting_1",
                brand_id = "brand_1",
                started_at = clock.now,
                ended_at = clock.now + count * 600_000L,
                duration_ms = count * 600_000L,
                segment_count = count.toLong(),
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(clock.now),
                transcript_expires_at = Retention.transcriptExpiresAt(clock.now),
                interrupted_at = null,
            ),
        )
        for (index in 0 until count) {
            val file = File(tempDir(), "$index.wav").apply { writeBytes(ByteArray(16)) }
            vault.saveSegment(
                Recording_segment(
                    recording_id = recordingId,
                    idx = index.toLong(),
                    start_ms = index * 600_000L,
                    end_ms = index * 600_000L + 600_000L,
                    file_path = file.absolutePath,
                    local_digest = "sha256:$recordingId:$index",
                    state = ProcessingCoordinator.PHASE_LOCAL,
                    attempts = 0,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0,
                ),
            )
        }
    }

    private fun accepted(index: Int, startMs: Long = index * 600_000L) = segmentUploadResponse {
        segment = recordingSegment {
            workspaceId = "ws_test"
            recordingId = "rec_async"
            this.index = index
            this.startMs = startMs
            endMs = startMs + 600_000
            localDigest = "sha256:rec_async:$index"
            state = SegmentState.SEGMENT_STATE_UPLOADED
        }
    }

    private fun readyPull() = transcriptionPullResponse {
        state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_WAITING_PULL
        draftId = "draft_async"
        transcripts.add(
            pendingTranscript {
                index = 0
                text = "第一段原話"
                segments.add(transcriptSegment { speakerLabel = "講者 1"; startMs = 0; endMs = 1_000; text = "第一段原話" })
            },
        )
        transcripts.add(
            pendingTranscript {
                index = 1
                text = "第二段原話"
                segments.add(transcriptSegment { speakerLabel = "講者 2"; startMs = 600_000; endMs = 601_000; text = "第二段原話" })
            },
        )
    }

    @Test
    fun `上傳回 202 標 uploaded 不等待，拉回草稿與逐字稿落地後才確認清暫存`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }

        val first = coordinator.process("rec_async")
        assertEquals(ProcessOutcome.Pending, first)
        assertEquals(2, api.uploads.size)
        assertEquals(
            listOf(ProcessingCoordinator.PHASE_UPLOADED, ProcessingCoordinator.PHASE_UPLOADED),
            vault.segments("rec_async").map { it.state },
        )
        assertNull(vault.draftForRecording("rec_async"))
        assertTrue(api.confirmCalls.isEmpty(), "草稿與逐字稿還沒拉回，不能先確認清除")

        api.pullResponse = { readyPull() }
        val second = coordinator.process("rec_async")
        assertTrue(second is ProcessOutcome.Ready, "拉回草稿後要 Ready：$second")
        assertEquals("draft_async", vault.draftForRecording("rec_async")!!.draft_id)
        assertEquals(
            listOf("第一段原話", "第二段原話"),
            vault.transcriptLines("rec_async").map { it.text },
        )
        assertEquals(
            listOf(ProcessingCoordinator.PHASE_TRANSCRIBED, ProcessingCoordinator.PHASE_TRANSCRIBED),
            vault.segments("rec_async").map { it.state },
        )
        // 確認只送一次，帶草稿編號與已落本機的段；重跑不再重送也不重拉。
        assertEquals(1, api.confirmCalls.size)
        assertEquals("draft_async", api.confirmCalls.single().draftId)
        assertEquals(listOf(0, 1), api.confirmCalls.single().segmentIndices)
        assertEquals(2, api.uploads.size)
        val again = coordinator.process("rec_async")
        assertTrue(again is ProcessOutcome.Ready)
        assertEquals(1, api.confirmCalls.size)
    }

    @Test
    fun `斷網後重送只補傳未受理的段，已受理的段不重送`() = runBlocking {
        var failedOnce = false
        api.uploadResponse = { call ->
            if (call.index == 1 && !failedOnce) {
                failedOnce = true
                throw ApiException.network(IOException("上傳到一半斷網"))
            }
            accepted(call.index, call.startMs)
        }

        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_async"))
        assertEquals(ProcessingCoordinator.PHASE_UPLOADED, vault.segment("rec_async", 0)!!.state)
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, vault.segment("rec_async", 1)!!.state)
        assertEquals(1, vault.segment("rec_async", 1)!!.attempts)
        assertEquals(listOf(0, 1), api.uploads.map { it.index })

        assertEquals(ProcessOutcome.Pending, coordinator.process("rec_async"))
        assertEquals(listOf(0, 1, 1), api.uploads.map { it.index }, "已受理的第 0 段不能重送")
        assertEquals(ProcessingCoordinator.PHASE_UPLOADED, vault.segment("rec_async", 1)!!.state)
    }

    @Test
    fun `配額失敗後按再試一次會帶重試標頭並在雲端完成後拿到草稿`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        api.pullResponseWithRetry = { _, retry ->
            if (!retry) {
                transcriptionPullResponse {
                    state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                    failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_DRAFT_UNAVAILABLE
                }
            } else {
                readyPull()
            }
        }
        val first = coordinator.process("rec_async")
        assertEquals(
            ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, TranscriptionFailure.TRANSCRIPTION_FAILURE_DRAFT_UNAVAILABLE.name),
            first,
        )
        assertEquals(listOf(false), api.pullRetries)

        coordinator.retryDraft("rec_async")
        val second = coordinator.process("rec_async")
        assertTrue(second is ProcessOutcome.Ready, "按再試一次要帶重試標頭拿到草稿：$second")
        assertEquals(listOf(false, true), api.pullRetries)
        assertEquals("draft_async", vault.draftForRecording("rec_async")!!.draft_id)
        assertEquals(2, vault.transcriptLines("rec_async").size)
        assertEquals(1, api.confirmCalls.size)

        // 已拿到草稿後再跑一次不重打雲端。
        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(listOf(false, true), api.pullRetries)
    }

    @Test
    fun `第一次拉回雲端還在轉錄回 Pending 背景會再查，稍後就緒同一次工作拉回並只通知一次`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        var pulls = 0
        api.pullResponse = {
            pulls += 1
            if (pulls == 1) {
                transcriptionPullResponse { state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_ACTIVE }
            } else {
                readyPull()
            }
        }
        var notified = 0
        coordinator = ProcessingCoordinator(
            vault,
            api,
            SegmentUploader(api, { emptyList() }),
            clock,
            timezone = { "Asia/Taipei" },
            onDraftReady = { notified += 1 },
        )

        val first = coordinator.process("rec_async")
        assertEquals(ProcessOutcome.Pending, first)
        assertEquals(ProcessingCoordinator.PHASE_UPLOADING, vault.processing("rec_async")!!.phase)
        assertEquals(ProcessingCoordinator.PHASE_UPLOADED, vault.segment("rec_async", 0)!!.state)
        assertNull(vault.draftForRecording("rec_async"))
        assertTrue(api.confirmCalls.isEmpty())

        // 模擬背景工作稍後再跑一次（不重開 App、也沒收到推播）：這次雲端好了就拉回、確認、通知一次。
        val second = coordinator.process("rec_async")
        assertTrue(second is ProcessOutcome.Ready, "第二次拉回要拿到草稿：$second")
        assertEquals(1, notified)
        assertEquals(1, api.confirmCalls.size)
        assertEquals("draft_async", vault.draftForRecording("rec_async")!!.draft_id)
        assertEquals(2, vault.transcriptLines("rec_async").size)

        // 再跑或重複門鈴：不再拉、不再確認、不再通知。
        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(1, notified)
        assertEquals(1, api.confirmCalls.size)
    }

    @Test
    fun `上傳回應遺失後重送回 202 UPLOADED 仍走拉回流程，不拿空逐字稿建草稿`() = runBlocking {
        var calls = 0
        api.uploadResponse = { call ->
            calls += 1
            if (calls == 1) throw ApiException.network(IOException("202 回應遺失"))
            accepted(call.index, call.startMs)
        }
        api.pullResponse = { readyPull() }

        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_async"))
        assertEquals(ProcessingCoordinator.PHASE_LOCAL, vault.segment("rec_async", 0)!!.state)
        val replay = coordinator.process("rec_async")
        assertTrue(replay is ProcessOutcome.Ready, "重送拿到 202 後要拉回草稿：$replay")
        assertEquals("draft_async", vault.draftForRecording("rec_async")!!.draft_id)
        assertEquals(2, vault.transcriptLines("rec_async").size)
        assertEquals(1, api.confirmCalls.size)
    }

    @Test
    fun `雲端轉錄失敗或過期明確停在失敗，不再假裝上傳中`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
            }
        }
        val failed = coordinator.process("rec_async")
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, "TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE"), failed)
        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.processing("rec_async")!!.phase)
        assertNull(vault.draftForRecording("rec_async"))

        val other = "rec_expired"
        seed(other, 1)
        api.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = "ws_test"
                    recordingId = other
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_UPLOADED
                }
            }
        }
        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_EXPIRED
                // 過期時就算雲端還帶著草稿編號，也不能跳過 EXPIRED 直接 Ready。
                draftId = "draft_async"
            }
        }
        assertEquals(
            ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, "transcription_expired"),
            coordinator.process(other),
        )
    }

    @Test
    fun `確認失敗會有限重試，第三次後停在失敗不再打雲端`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        api.pullResponse = { readyPull() }
        api.confirmFailure = ApiException.network(IOException("確認回應逾時"))

        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_async"))
        assertEquals("draft_async", vault.draftForRecording("rec_async")!!.draft_id)
        assertEquals(2, vault.transcriptLines("rec_async").size, "第一次拉回兩段各留一份")
        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_async"))
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ApiException.CODE_NETWORK), coordinator.process("rec_async"))
        assertEquals(3, api.confirmCalls.size)
        // 重跑也不再打第四次。
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ApiException.CODE_NETWORK), coordinator.process("rec_async"))
        assertEquals(3, api.confirmCalls.size)
        // 本機逐字稿沒有重複寫入。
        assertEquals(1, vault.transcriptLines("rec_async").count { it.segment_index == 0L })
    }

    @Test
    fun `草稿已存本機、確認時雲端剛好過期，仍是整理好而不是失敗`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        api.pullResponse = { readyPull() }
        api.confirmFailure = ApiException("conflict", 409, "這場錄音的轉寫已結束，不能再確認")

        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(ProcessingCoordinator.PHASE_READY, vault.processing("rec_async")!!.phase)
        assertEquals("draft_async", vault.draftForRecording("rec_async")!!.draft_id)
        // 雲端已經自己清掉暫存：不再一直補確認。
        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(1, api.confirmCalls.size)
    }

    @Test
    fun `上次確認沒送到、再拉時雲端已過期，本機已有草稿就照常可用`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        api.pullResponse = { readyPull() }
        api.confirmFailure = ApiException.network(IOException("確認回應逾時"))
        assertEquals(ProcessOutcome.Retry, coordinator.process("rec_async"))

        api.pullResponse = { transcriptionPullResponse { state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_EXPIRED } }
        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(ProcessingCoordinator.PHASE_READY, vault.processing("rec_async")!!.phase)
        assertEquals(2, vault.transcriptLines("rec_async").size)
    }

    private fun addThirdSegment() {
        val file = File(tempDir(), "2.wav").apply { writeBytes(ByteArray(16)) }
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_async",
                idx = 2,
                start_ms = 1_200_000,
                end_ms = 1_800_000,
                file_path = file.absolutePath,
                local_digest = "sha256:rec_async:2",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
    }

    private fun failedJob(failedIndex: Int, count: Int): TranscriptionJob =
        TranscriptionJob.newBuilder()
            .setWorkspaceId("ws_test")
            .setRecordingId("rec_async")
            .setState(TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED)
            .setFailure(TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE)
            .apply {
                for (index in 0 until count) {
                    addSegments(
                        recordingSegment {
                            workspaceId = "ws_test"
                            recordingId = "rec_async"
                            this.index = index
                            startMs = index * 600_000L
                            endMs = index * 600_000L + 600_000L
                            localDigest = "sha256:rec_async:$index"
                            state = if (index == failedIndex) {
                                SegmentState.SEGMENT_STATE_FAILED
                            } else {
                                SegmentState.SEGMENT_STATE_TRANSCRIBED
                            }
                            if (index == failedIndex) failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
                        },
                    )
                }
            }
            .build()

    private fun readyPullFor(indices: List<Int>): TranscriptionPullResponse =
        transcriptionPullResponse {
            state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_WAITING_PULL
            draftId = "draft_async"
            for (index in indices) {
                transcripts.add(
                    pendingTranscript {
                        this.index = index
                        text = "第 ${index + 1} 段原話"
                        segments.add(
                            transcriptSegment {
                                speakerLabel = "講者 ${index + 1}"
                                startMs = index * 600_000L
                                endMs = index * 600_000L + 1_000L
                                text = "第 ${index + 1} 段原話"
                            },
                        )
                    },
                )
            }
        }

    private fun skipJob(skippedIndex: Int, count: Int): TranscriptionJob =
        failedJob(skippedIndex, count).toBuilder().apply {
            for (i in 0 until segmentsCount) {
                if (segmentsList[i].index == skippedIndex) {
                    setSegments(
                        i,
                        segmentsList[i].toBuilder()
                            .setState(SegmentState.SEGMENT_STATE_SKIPPED)
                            .clearFailure()
                            .build(),
                    )
                }
            }
        }.build()

    @Test
    fun `背景失敗指出是哪一段，按重試只補那一份聲音，三段齊全才整理`() = runBlocking {
        addThirdSegment()
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        assertEquals(ProcessOutcome.Pending, coordinator.process("rec_async"))
        assertEquals(listOf(0, 1, 2), api.uploads.map { it.index })

        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
            }
        }
        api.transcriptionResponse = { failedJob(1, 3) }
        val failed = coordinator.process("rec_async")
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.SEGMENT_FAILED), failed)
        assertEquals(
            listOf(ProcessingCoordinator.PHASE_TRANSCRIBED, ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.PHASE_TRANSCRIBED),
            vault.segments("rec_async").map { it.state },
        )
        assertEquals(listOf(1), vault.segments("rec_async").filter { it.state == ProcessingCoordinator.PHASE_FAILED }.map { it.idx.toInt() })

        val outcome = coordinator.retrySegment("rec_async", 1)
        assertEquals(SegmentActionOutcome.Accepted, outcome)
        assertEquals(listOf(0, 1, 2, 1), api.uploads.map { it.index }, "只重送失敗的第 1 段，其他段不重傳")
        assertEquals(ProcessingCoordinator.PHASE_UPLOADED, vault.segment("rec_async", 1)!!.state)

        api.pullResponse = { readyPullFor(listOf(0, 1, 2)) }
        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(listOf("第 1 段原話", "第 2 段原話", "第 3 段原話"), vault.transcriptLines("rec_async").sortedBy { it.segment_index }.map { it.text })
        assertEquals(listOf(0, 1, 2), api.confirmCalls.single().segmentIndices)
    }

    @Test
    fun `背景失敗後按略過，雲端跳過後只拉其餘段並留下缺口`() = runBlocking {
        addThirdSegment()
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        assertEquals(ProcessOutcome.Pending, coordinator.process("rec_async"))
        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
            }
        }
        api.transcriptionResponse = { failedJob(1, 3) }
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.SEGMENT_FAILED), coordinator.process("rec_async"))

        api.skipResponse = { _, index -> skipJob(index, 3) }
        assertEquals(SegmentActionOutcome.Accepted, coordinator.skipSegment("rec_async", 1))
        assertEquals(listOf("rec_async" to 1), api.skipCalls)
        assertEquals(ProcessingCoordinator.PHASE_SKIPPED, vault.segment("rec_async", 1)!!.state)

        api.pullResponse = { readyPullFor(listOf(0, 2)) }
        assertTrue(coordinator.process("rec_async") is ProcessOutcome.Ready)
        assertEquals(listOf("第 1 段原話", "第 3 段原話"), vault.transcriptLines("rec_async").sortedBy { it.segment_index }.map { it.text })
        assertEquals("600000:1200000", vault.missingRanges("rec_async"))
        assertEquals(listOf(0, 2), api.confirmCalls.single().segmentIndices)
        assertEquals(ProcessingCoordinator.PHASE_SKIPPED, vault.segment("rec_async", 1)!!.state)
    }

    @Test
    fun `全部段落都略過時明確停在沒有內容，不顯示成已完成也不重送`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        assertEquals(ProcessOutcome.Pending, coordinator.process("rec_async"))
        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_EMPTY_TRANSCRIPT
            }
        }
        api.transcriptionResponse = {
            TranscriptionJob.newBuilder()
                .setWorkspaceId("ws_test")
                .setRecordingId("rec_async")
                .setState(TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED)
                .setFailure(TranscriptionFailure.TRANSCRIPTION_FAILURE_EMPTY_TRANSCRIPT)
                .addSegments(
                    recordingSegment {
                        workspaceId = "ws_test"
                        recordingId = "rec_async"
                        index = 0
                        startMs = 0
                        endMs = 600_000
                        localDigest = "sha256:rec_async:0"
                        state = SegmentState.SEGMENT_STATE_SKIPPED
                    },
                )
                .addSegments(
                    recordingSegment {
                        workspaceId = "ws_test"
                        recordingId = "rec_async"
                        index = 1
                        startMs = 600_000
                        endMs = 1_200_000
                        localDigest = "sha256:rec_async:1"
                        state = SegmentState.SEGMENT_STATE_SKIPPED
                    },
                )
                .build()
        }
        assertEquals(
            ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.DRAFT_EMPTY_TRANSCRIPT),
            coordinator.process("rec_async"),
        )
        assertEquals(
            listOf(ProcessingCoordinator.PHASE_SKIPPED, ProcessingCoordinator.PHASE_SKIPPED),
            vault.segments("rec_async").map { it.state },
        )
        assertNull(vault.draftForRecording("rec_async"))
        assertEquals(2, api.uploads.size)
    }

    @Test
    fun `略過送出時斷網照實說並保留原卡片，連網再按一次才生效`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        assertEquals(ProcessOutcome.Pending, coordinator.process("rec_async"))
        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
            }
        }
        api.transcriptionResponse = { failedJob(1, 2) }
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.SEGMENT_FAILED), coordinator.process("rec_async"))

        api.skipFailure = ApiException.network(IOException("送略過時斷網"))
        assertEquals(SegmentActionOutcome.Offline, coordinator.skipSegment("rec_async", 1))
        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.segment("rec_async", 1)!!.state)
        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.processing("rec_async")!!.phase)
        assertNull(vault.draftForRecording("rec_async"))

        api.skipFailure = null
        api.skipResponse = { _, index -> skipJob(index, 2) }
        assertEquals(SegmentActionOutcome.Accepted, coordinator.skipSegment("rec_async", 1))
        assertEquals(ProcessingCoordinator.PHASE_SKIPPED, vault.segment("rec_async", 1)!!.state)
        assertEquals(2, api.skipCalls.size)
    }

    @Test
    fun `重試送出時斷網照實說並保留失敗，連網再按一次才送出`() = runBlocking {
        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        assertEquals(ProcessOutcome.Pending, coordinator.process("rec_async"))
        api.pullResponse = {
            transcriptionPullResponse {
                state = TranscriptionJobState.TRANSCRIPTION_JOB_STATE_FAILED
                failure = TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
            }
        }
        api.transcriptionResponse = { failedJob(1, 2) }
        assertEquals(ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, ProcessingCoordinator.SEGMENT_FAILED), coordinator.process("rec_async"))

        api.uploadResponse = { throw ApiException.network(IOException("送重試時斷網")) }
        assertEquals(SegmentActionOutcome.Offline, coordinator.retrySegment("rec_async", 1))
        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.segment("rec_async", 1)!!.state)
        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.processing("rec_async")!!.phase)
        assertNull(vault.draftForRecording("rec_async"))

        api.uploadResponse = { call -> accepted(call.index, call.startMs) }
        assertEquals(SegmentActionOutcome.Accepted, coordinator.retrySegment("rec_async", 1))
        assertEquals(ProcessingCoordinator.PHASE_UPLOADED, vault.segment("rec_async", 1)!!.state)
        assertEquals(listOf(0, 1, 1, 1), api.uploads.map { it.index })
    }
}
