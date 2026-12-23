package com.toptomcruise.missy.v2.data.upload

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.TranscriptLineInput
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.testVault
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException

/** 票 #402：雲端回「整理失敗」最多自動試三輪；斷網不算；「比平常久一點」從開始整理算。 */
class DraftRetryLimitTest {
    private val clock = FixedClock()
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi

    private val cloudFailure = ApiException("upstream_unavailable", 502, "摘要服務暫時不可用")
    private val failed = ProcessOutcome.Failed(ProcessingCoordinator.PHASE_FAILED, "upstream_unavailable")

    /** 每次叫都是一個新的：App 關掉再開時只剩資料庫。 */
    private fun coordinator() = ProcessingCoordinator(
        vault,
        api,
        SegmentUploader(api, { emptyList() }),
        clock,
        timezone = { "Asia/Taipei" },
    )

    private fun process() = runBlocking { coordinator().process("rec_test") }

    @BeforeEach
    fun setUp() {
        vault = testVault(clock)
        api = FakeCloudApi()
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_test")
            .setRecordingId("rec_test")
            .setRevision(1)
            .build()
        // 一小時的會議，轉逐字稿已經做完。
        val started = clock.now - 3_600_000
        vault.saveSession(
            Recording_session(
                recording_id = "rec_test",
                workspace_id = "ws_test",
                device_id = "device_test",
                meeting_id = "meeting_1",
                brand_id = "brand_1",
                started_at = started,
                ended_at = clock.now,
                duration_ms = 3_600_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_test",
                idx = 0,
                start_ms = 0,
                end_ms = 3_600_000,
                file_path = "unused",
                local_digest = "sha256:abc",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        vault.replaceSegmentTranscript(
            recordingId = "rec_test",
            segmentIndex = 0,
            lines = listOf(TranscriptLineInput(speakerLabel = "講者 1", startMs = 0, endMs = 1_200, text = "我們先用POS。")),
            state = ProcessingCoordinator.PHASE_TRANSCRIBED,
            attempts = 1,
            failure = null,
            transcribedAt = clock.now,
            audioRemoved = false,
        )
    }

    @Test
    fun `雲端回整理失敗，自動試三輪後標成失敗，之後不再打雲端`() {
        api.draftFailure = cloudFailure

        assertEquals(ProcessOutcome.Retry, process())
        assertEquals(ProcessOutcome.Retry, process())
        assertEquals(failed, process())

        assertEquals(ProcessingCoordinator.PHASE_FAILED, vault.processing("rec_test")!!.phase)
        assertEquals("upstream_unavailable", vault.processing("rec_test")!!.detail)
        // 背景工作被系統重跑（寫完失敗、還沒回報就被關掉）：不再打第四次。
        assertEquals(failed, process())
        assertEquals(3, api.draftCalls.size)
        assertEquals("我們先用POS。", vault.transcriptLines("rec_test").single().text)
    }

    @Test
    fun `斷網、逾時沒回覆與雲端還在處理都不算次數`() {
        val notCounted = listOf(
            ApiException.network(IOException("沒有網路")),
            ApiException.timeout(IOException("回應逾時")),
            ApiException(ApiException.CODE_IN_PROGRESS, 409, "還在處理"),
        )
        for (failure in notCounted) {
            api.draftFailure = failure
            repeat(5) { assertEquals(ProcessOutcome.Retry, process()) }
        }
        api.draftFailure = cloudFailure
        assertEquals(ProcessOutcome.Retry, process())
        api.draftFailure = notCounted.first()
        assertEquals(ProcessOutcome.Retry, process())
        api.draftFailure = cloudFailure
        assertEquals(ProcessOutcome.Retry, process())
        assertEquals(failed, process())
    }

    @Test
    fun `按再試一次次數歸零，又有三輪`() {
        api.draftFailure = cloudFailure
        repeat(3) { process() }

        coordinator().retryDraft("rec_test")

        // 按下去馬上改回整理中，沒網路時也看得到按了有用。
        assertEquals(ProcessingCoordinator.PHASE_DRAFTING, vault.processing("rec_test")!!.phase)
        assertEquals(ProcessOutcome.Retry, process())
        assertEquals(ProcessOutcome.Retry, process())
        assertEquals(failed, process())
        assertEquals(6, api.draftCalls.size)
    }

    @Test
    fun `比平常久一點從開始整理算，不是從開始錄音算`() {
        api.draftFailure = cloudFailure
        assertFalse(coordinator().draftingSlow("rec_test"), "還沒開始整理")

        process()
        assertFalse(coordinator().draftingSlow("rec_test"), "一小時的會議剛開始整理")

        clock.now += 3 * 60_000
        assertFalse(coordinator().draftingSlow("rec_test"))
        clock.now += 1
        assertTrue(coordinator().draftingSlow("rec_test"))
        // 自動重試不重新起算。
        process()
        assertTrue(coordinator().draftingSlow("rec_test"))

        coordinator().retryDraft("rec_test")
        assertFalse(coordinator().draftingSlow("rec_test"), "按了再試一次重新起算")
    }
}
