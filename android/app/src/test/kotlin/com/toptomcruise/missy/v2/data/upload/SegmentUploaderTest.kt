package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.RecordingSegment
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.SegmentUploadResponse
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.net.UploadDraftContext
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.terms.RememberedTermsCodec
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

class SegmentUploaderTest {
    private lateinit var server: MockWebServer
    private lateinit var vault: com.toptomcruise.missy.v2.data.db.Vault
    private lateinit var api: ApiClient
    private lateinit var uploader: SegmentUploader
    private lateinit var file: File

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        vault = testVault(FixedClock())
        api = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = TokenProvider { "session-token" },
            deviceId = DeviceIdProvider { "device_test" },
        )
        uploader = SegmentUploader(api, { vault.rememberedTerms() })
        file = File(tempDir(), "00000.wav").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `上傳帶 digest、時間範圍、記住的詞與 Bearer`() = runBlocking {
        vault.rememberTerm("九一APP", "91APP")
        vault.rememberTerm("歐卡", "Ocard")
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                ProtoJson.write(
                    segmentUploadResponse {
                        segment = recordingSegment {
                            workspaceId = "ws_test"
                            recordingId = "rec_test"
                            index = 0
                            startMs = 600_000
                            endMs = 1_200_000
                            localDigest = "sha256:abc"
                            state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                        }
                        text = "我們先用POS。"
                        segments.add(
                            transcriptSegment {
                                speakerLabel = "講者 1"
                                startMs = 600_000
                                endMs = 601_200
                                text = "我們先用POS。"
                            },
                        )
                    },
                ),
            ),
        )

        val outcome = uploader.upload(segment())
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/v1/recordings/rec_test/segments/0", request.path)
        assertEquals("Bearer session-token", request.getHeader("authorization"))
        assertEquals("sha256:abc", request.getHeader("x-local-digest"))
        assertEquals("600000", request.getHeader("x-segment-start-ms"))
        assertEquals("1200000", request.getHeader("x-segment-end-ms"))
        val terms = RememberedTermsCodec.decode(request.getHeader("x-remembered-terms")!!)
        assertEquals(listOf("九一APP", "歐卡"), terms.map { it.original })
        assertEquals(byteArrayOf(1, 2, 3, 4).toList(), request.body.readByteArray().toList())

        assertTrue(outcome is UploadOutcome.Transcribed)
        outcome as UploadOutcome.Transcribed
        assertEquals("我們先用POS。", outcome.text)
        assertEquals("講者 1", outcome.lines.single().speakerLabel)
    }

    @Test
    fun `記住的詞超過 8 KB 時標頭仍在上限內`() = runBlocking {
        repeat(200) { index ->
            vault.rememberTerm("錯字$index" + "x".repeat(20), "正字$index" + "y".repeat(20))
        }
        server.enqueue(MockResponse().setResponseCode(200).setBody(ProtoJson.write(failedResponse())))
        uploader.upload(segment())
        val header = server.takeRequest().getHeader("x-remembered-terms")!!
        assertTrue(header.toByteArray().size <= RememberedTermsCodec.MAX_HEADER_BYTES)
        assertTrue(RememberedTermsCodec.decode(header).isNotEmpty())
    }

    @Test
    fun `500 可重試、400 不重試`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"internal","message":"壞了"}}"""))
        val retryable = uploader.upload(segment())
        assertTrue(retryable is UploadOutcome.Failed)
        assertTrue((retryable as UploadOutcome.Failed).retryable)

        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"bad_request","message":"格式錯誤"}}"""))
        val fatal = uploader.upload(segment())
        assertTrue(fatal is UploadOutcome.Failed)
        assertFalse((fatal as UploadOutcome.Failed).retryable)
    }

    @Test
    fun `音檔不在就不送空白音訊`() = runBlocking {
        file.delete()
        val outcome = uploader.upload(segment())
        assertNull(server.takeRequest(100, java.util.concurrent.TimeUnit.MILLISECONDS))
        assertTrue(outcome is UploadOutcome.Failed)
        assertEquals(SegmentUploader.FAILURE_UNREADABLE, (outcome as UploadOutcome.Failed).failure)
    }

    @Test
    fun `202 已受理回 Accepted 並帶會議整理上下文，不把 uploaded 當失敗`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(202).setBody(
                ProtoJson.write(
                    segmentUploadResponse {
                        segment = recordingSegment {
                            workspaceId = "ws_test"
                            recordingId = "rec_test"
                            index = 0
                            startMs = 600_000
                            endMs = 1_200_000
                            localDigest = "sha256:abc"
                            state = SegmentState.SEGMENT_STATE_UPLOADED
                        }
                    },
                ),
            ),
        )
        val outcome = uploader.upload(
            segment(),
            UploadDraftContext(
                startedAtMs = 1_700_000_000_000L,
                timezone = "Asia/Taipei",
                durationMs = 1_200_000,
                segmentCount = 2,
                brandId = "brand_1",
                dealId = "deal_1",
            ),
        )
        assertTrue(outcome is UploadOutcome.Accepted)
        val request = server.takeRequest()
        assertEquals("1700000000000", request.getHeader("x-recording-started-at"))
        assertEquals("Asia/Taipei", request.getHeader("x-timezone"))
        assertEquals("1200000", request.getHeader("x-duration-ms"))
        assertEquals("2", request.getHeader("x-segment-count"))
        assertEquals("brand_1", request.getHeader("x-brand-id"))
        assertEquals("deal_1", request.getHeader("x-deal-id"))
    }

    @Test
    fun `202 失敗狀態：聽不懂不重試，上游暫時失敗可重試`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(202).setBody(
                ProtoJson.write(
                    segmentUploadResponse {
                        segment = recordingSegment {
                            workspaceId = "ws_test"
                            recordingId = "rec_test"
                            index = 0
                            startMs = 0
                            endMs = 600_000
                            localDigest = "sha256:abc"
                            state = SegmentState.SEGMENT_STATE_FAILED
                            failure = com.toptomcruise.missy.v2.TranscriptionFailure.TRANSCRIPTION_FAILURE_AUDIO_UNREADABLE
                        }
                    },
                ),
            ),
        )
        val unreadable = uploader.upload(segment())
        assertTrue(unreadable is UploadOutcome.Failed)
        assertFalse((unreadable as UploadOutcome.Failed).retryable)
        assertEquals(SegmentUploader.FAILURE_UNREADABLE, unreadable.failure)

        server.enqueue(
            MockResponse().setResponseCode(202).setBody(
                ProtoJson.write(
                    segmentUploadResponse {
                        segment = recordingSegment {
                            workspaceId = "ws_test"
                            recordingId = "rec_test"
                            index = 0
                            startMs = 0
                            endMs = 600_000
                            localDigest = "sha256:abc"
                            state = SegmentState.SEGMENT_STATE_FAILED
                            failure = com.toptomcruise.missy.v2.TranscriptionFailure.TRANSCRIPTION_FAILURE_UPSTREAM_UNAVAILABLE
                        }
                    },
                ),
            ),
        )
        val upstream = uploader.upload(segment())
        assertTrue(upstream is UploadOutcome.Failed)
        assertTrue((upstream as UploadOutcome.Failed).retryable)
    }

    @Test
    fun `重試次數上限是首次加兩次`() {
        assertTrue(UploadRetry.canRetry(0))
        assertTrue(UploadRetry.canRetry(2))
        assertEquals(false, UploadRetry.canRetry(3))
    }

    private fun segment(): Recording_segment = Recording_segment(
        recording_id = "rec_test",
        idx = 0,
        start_ms = 600_000,
        end_ms = 1_200_000,
        file_path = file.absolutePath,
        local_digest = "sha256:abc",
        state = "SEGMENT_STATE_LOCAL",
        attempts = 0,
        failure = null,
        transcribed_at = null,
        audio_removed = 0,
    )

    private fun failedResponse(): SegmentUploadResponse = segmentUploadResponse {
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
