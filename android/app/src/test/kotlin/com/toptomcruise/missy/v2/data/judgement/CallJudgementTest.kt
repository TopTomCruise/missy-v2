package com.toptomcruise.missy.v2.data.judgement

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.CallHandoffStore
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.HandoffSegment
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference

/**
 * 票 #233 第一支：助手交來的通話在轉逐字稿前先判斷，結果只留類別與時間；
 * 判斷失敗與各種狀況都照常整理，不重複判斷、不重複整理。
 */
class CallJudgementTest {
    private val clock = FixedClock(HandoffFixtures.OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("judgement-")
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var coordinator: ProcessingCoordinator

    @BeforeEach
    fun setUp() {
        vault = testVault(clock)
        api = FakeCloudApi()
        coordinator = coordinator()
    }

    private fun coordinator(
        online: Boolean = true,
        log: (CallJudgementOutcome) -> Unit = {},
        skipMode: CallSkipMode = CallSkipMode.CURRENT,
    ) = ProcessingCoordinator(
        vault = vault,
        api = api,
        uploader = SegmentUploader(api) { vault.rememberedTerms() },
        clock = clock,
        timezone = { "Asia/Taipei" },
        online = { online },
        judgementLog = log,
        skipMode = skipMode,
    )

    private fun store(): CallHandoffStore = CallHandoffStore(
        vault = vault,
        filesDir = filesDir,
        clock = clock,
        workspaceId = HandoffFixtures.WORKSPACE,
        deviceId = "dev_test",
        consentVersion = 0,
        ownership = HandoffFixtures.Ownership(),
    )

    private fun accept(
        handoffId: String = HandoffFixtures.HANDOFF_ID,
        segments: Int = 2,
        bytesBySequence: Map<Int, ByteArray> = (1..segments).associateWith { wav() },
        source: HandoffSource = HandoffSource.PHONE_INCOMING,
        verifiedName: String? = null,
        verifiedPhone: String? = null,
    ): CallHandoffResult.Stored {
        val handoff = HandoffFixtures.handoff(
            handoffId = handoffId,
            source = source,
            segments = segments,
        )
        val result = store().accept(
            handoff = handoff,
            open = { uri ->
                val sequence = uri.substringAfterLast('/').removeSuffix(".wav").toInt()
                bytesBySequence[sequence]?.let(::ByteArrayInputStream)
            },
            verifiedCallerName = verifiedName,
            verifiedPhoneNumber = verifiedPhone,
        )
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return result as CallHandoffResult.Stored
    }

    private fun wav(dataBytes: Int = HandoffFixtures.LONG_CALL_BYTES, marker: Byte = 0): ByteArray =
        HandoffFixtures.wavBytes(dataBytes).also { if (it.size > 44) it[44] = marker }

    private fun prepareUpload(recordingId: String) {
        api.uploadResponse = { call ->
            segmentUploadResponse {
                segment = recordingSegment {
                    workspaceId = HandoffFixtures.WORKSPACE
                    this.recordingId = call.recordingId
                    index = call.index
                    startMs = call.startMs
                    endMs = call.endMs
                    localDigest = call.digest
                    state = SegmentState.SEGMENT_STATE_TRANSCRIBED
                }
                text = "我們先用POS。"
                segments.add(
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = call.startMs
                        endMs = call.startMs + 1_200
                        text = "我們先用POS。"
                    },
                )
            }
        }
        api.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE)
            .setDraftId("draft_$recordingId")
            .setRecordingId(recordingId)
            .setRevision(1)
            .build()
    }

    private fun judgeAs(result: CallJudgementResult) {
        api.judgementResponse = {
            CallJudgementResponse.newBuilder().setResult(result).build()
        }
    }

    @Test
    fun `已存聯絡人的號碼不問模型照常整理並記成聯絡人`() = runBlocking {
        val contact = vault.createContact(
            com.toptomcruise.missy.v2.data.contact.ContactDraft(
                name = "林玉芬",
                brandIds = listOf("brand_a"),
                phone = "+886 912-345-678",
            ),
        )
        assertTrue(contact is com.toptomcruise.missy.v2.data.contact.ContactWriteResult.Saved)
        val stored = accept(verifiedName = "林玉芬", verifiedPhone = "0912-345-678")
        val result = vault.callJudgement(stored.recordingId)
        assertEquals(CallJudgementOutcome.CONTACT, result?.result)
        assertEquals(clock.now, result?.judgedAtMs)
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertTrue(api.judgementCalls.isEmpty(), "已存聯絡人不送判斷端點")
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `未存聯絡人只送第一段的實際檔案，記下結果並照常整理`() = runBlocking {
        val firstBytes = wav(marker = 7)
        val secondBytes = wav(marker = 9)
        val stored = accept(segments = 2, bytesBySequence = mapOf(1 to firstBytes, 2 to secondBytes))
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(1, api.judgementCalls.size)
        val call = api.judgementCalls.single()
        assertEquals(stored.recordingId, call.recordingId)
        assertTrue(call.audio.contentEquals(firstBytes), "送出第一段的原始位元組，不另轉檔")
        val row = vault.callJudgement(stored.recordingId)
        assertEquals(CallJudgementOutcome.BUSINESS, row?.result)
        assertEquals(clock.now, row?.judgedAtMs)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `第一段超過三分鐘只送開頭 180 秒，標頭長度正確、原檔不動，判成私人後沒有別的段送出`() = runBlocking {
        val original = wav(dataBytes = 200 * 32_000).also {
            it[44] = 1
            it[44 + 180 * 32_000 - 1] = 2
            it[44 + 180 * 32_000] = 3
        }
        val stored = accept(segments = 2, bytesBySequence = mapOf(1 to original, 2 to wav()))
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        prepareUpload(stored.recordingId)

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(stored.recordingId))

        val sent = api.judgementCalls.single().audio
        assertEquals(44 + 5_760_000, sent.size)
        val header = ByteBuffer.wrap(sent).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 5_760_000, header.getInt(4), "RIFF 大小")
        assertEquals(5_760_000, header.getInt(40), "data 大小")
        assertTrue(sent.copyOfRange(44, sent.size).contentEquals(original.copyOfRange(44, sent.size)), "就是開頭那一段")
        assertTrue(api.uploads.isEmpty(), "除了那 3 分鐘沒有任何一段送出手機")
        val first = vault.segments(stored.recordingId).first { it.idx == 0L }
        assertTrue(File(first.file_path).readBytes().contentEquals(original), "原檔不能動")
    }

    @Test
    fun `LINE 等其他來源的交來通話也會判斷`() = runBlocking {
        val stored = accept(source = HandoffSource.LINE_CALL)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        prepareUpload(stored.recordingId)

        assertTrue(coordinator(skipMode = CallSkipMode.MARK_ONLY).process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(1, api.judgementCalls.size)
        assertEquals(CallJudgementOutcome.PERSONAL, vault.callJudgement(stored.recordingId)?.result)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `業務自己按開始錄音的不判斷`() = runBlocking {
        val file = File(filesDir, "self.wav").apply { writeBytes(wav()) }
        vault.saveSession(
            Recording_session(
                recording_id = "rec_self",
                workspace_id = HandoffFixtures.WORKSPACE,
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = clock.now,
                ended_at = clock.now + 1_000,
                duration_ms = 1_000,
                segment_count = 1,
                consent_version = 0,
                audio_expires_at = Retention.audioExpiresAt(clock.now),
                transcript_expires_at = Retention.transcriptExpiresAt(clock.now),
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = "rec_self",
                idx = 0,
                start_ms = 0,
                end_ms = 1_000,
                file_path = file.absolutePath,
                local_digest = "sha256:self",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        prepareUpload("rec_self")

        assertTrue(coordinator.process("rec_self") is ProcessOutcome.Ready)

        assertTrue(api.judgementCalls.isEmpty())
        assertNull(vault.callJudgement("rec_self"))
        assertNotNull(vault.draftForRecording("rec_self"))
    }

    @Test
    fun `私人結果照常整理並記成私人`() = runBlocking {
        val stored = accept()
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        prepareUpload(stored.recordingId)

        assertTrue(coordinator(skipMode = CallSkipMode.MARK_ONLY).process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(CallJudgementOutcome.PERSONAL, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `不確定記成不確定且照常整理`() = runBlocking {
        val stored = accept()
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_UNCERTAIN)
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(CallJudgementOutcome.UNCERTAIN, vault.callJudgement(stored.recordingId)?.result)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `判斷失敗照常整理並記成失敗`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException("upstream_unavailable", 502, "上游失敗") }
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(CallJudgementOutcome.FAILED, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `判斷逾時先重試不立刻放行，恢復後判成私人就略過`() = runBlocking {
        val stored = accept()
        var calls = 0
        api.judgementResponse = {
            calls++
            if (calls == 1) throw ApiException.timeout(IOException("timeout"))
            CallJudgementResponse.newBuilder().setResult(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL).build()
        }
        prepareUpload(stored.recordingId)

        assertEquals(ProcessOutcome.Retry, coordinator.process(stored.recordingId))
        assertEquals(1, api.judgementCalls.size)
        assertNull(vault.callJudgement(stored.recordingId), "逾時還沒判定前不寫結果")
        assertTrue(api.uploads.isEmpty(), "逾時還沒判定前不先上傳放行")

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(stored.recordingId))
        assertEquals(2, api.judgementCalls.size)
        assertEquals(CallJudgementOutcome.PERSONAL, vault.callJudgement(stored.recordingId)?.result)
        assertTrue(api.uploads.isEmpty())
        assertNotNull(vault.callSkips.skipped(stored.recordingId))
    }

    @Test
    fun `判斷逾時達三次上限才停止重試並照常整理`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException.timeout(IOException("timeout")) }
        prepareUpload(stored.recordingId)

        repeat(2) {
            assertEquals(ProcessOutcome.Retry, coordinator.process(stored.recordingId))
            assertNull(vault.callJudgement(stored.recordingId))
            assertTrue(api.uploads.isEmpty(), "達上限前不上傳")
        }
        assertEquals(2, api.judgementCalls.size)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)
        assertEquals(3, api.judgementCalls.size)
        assertEquals(CallJudgementOutcome.TIMEOUT, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)
        assertEquals(3, api.judgementCalls.size, "達上限記下結果後不再重判")
    }

    @Test
    fun `斷網恢復後有限次數重判，重開 App 仍沿用已失敗次數`() = runBlocking {
        val stored = accept()
        prepareUpload(stored.recordingId)
        api.judgementResponse = { throw ApiException.network(IOException("連不上")) }

        assertEquals(ProcessOutcome.Retry, coordinator.process(stored.recordingId))
        assertNull(vault.callJudgement(stored.recordingId))
        assertTrue(api.uploads.isEmpty())

        // 重開 App（新的 Coordinator）失敗次數仍保留，第二、三次之間恢復網路就成功。
        assertEquals(ProcessOutcome.Retry, coordinator().process(stored.recordingId))
        assertEquals(2, api.judgementCalls.size)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        assertTrue(coordinator().process(stored.recordingId) is ProcessOutcome.Ready)
        assertEquals(3, api.judgementCalls.size)
        assertEquals(CallJudgementOutcome.BUSINESS, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `判斷 429 額度用完照常整理並記成額度`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException("quota_exceeded", 429, "今天的額度用完了") }
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(CallJudgementOutcome.QUOTA, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `判斷 500 沒設定金鑰照常整理並記成伺服器設定`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException("internal", 500, "伺服器設定錯誤：GEMINI_API_KEY 未設定") }
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(CallJudgementOutcome.SERVER_CONFIG, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `沒網路先重試不立刻放行，三次達上限才照常整理並記成沒網路`() = runBlocking {
        val stored = accept()
        prepareUpload(stored.recordingId)
        val offline = coordinator(online = false)

        repeat(2) {
            assertEquals(ProcessOutcome.Retry, offline.process(stored.recordingId))
            assertNull(vault.callJudgement(stored.recordingId))
            assertTrue(api.uploads.isEmpty(), "沒網路達上限前不先上傳放行")
        }
        assertTrue(api.judgementCalls.isEmpty(), "沒網路不送判斷")

        assertTrue(offline.process(stored.recordingId) is ProcessOutcome.Ready)
        assertTrue(api.judgementCalls.isEmpty(), "沒網路不送判斷")
        assertEquals(CallJudgementOutcome.NETWORK, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))

        assertTrue(offline.process(stored.recordingId) is ProcessOutcome.Ready)
        assertTrue(api.judgementCalls.isEmpty(), "達上限記下結果後不再重判")
    }

    @Test
    fun `網路錯誤三次達上限記成沒網路，恢復後不重判`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException.network(IOException("連不上")) }
        prepareUpload(stored.recordingId)

        repeat(2) {
            assertEquals(ProcessOutcome.Retry, coordinator.process(stored.recordingId))
            assertNull(vault.callJudgement(stored.recordingId))
            assertTrue(api.uploads.isEmpty())
        }
        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)
        assertEquals(3, api.judgementCalls.size)
        assertEquals(CallJudgementOutcome.NETWORK, vault.callJudgement(stored.recordingId)?.result)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `格式不對的第一段不送並記成音檔失敗，照常整理`() = runBlocking {
        val stored = accept()
        val first = File(vault.segments(stored.recordingId).first { it.idx == 0L }.file_path)
        first.writeBytes(ByteArray(12) { 0x41 })
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertTrue(api.judgementCalls.isEmpty(), "格式不對不送端點")
        assertEquals(CallJudgementOutcome.INVALID_AUDIO, vault.callJudgement(stored.recordingId)?.result)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `超過十分鐘的第一段仍裁開頭三分鐘送判，不當壞檔放行`() = runBlocking {
        val stored = accept()
        val first = File(vault.segments(stored.recordingId).first { it.idx == 0L }.file_path)
        // 10 分鐘再多 1 毫秒：合法 16k 單聲道 WAV 標頭，檔案用稀疏長度，避免測試真的寫 19 MB。
        val dataBytes = 19_200_032
        writeSparseWav(first, dataBytes)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        prepareUpload(stored.recordingId)

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(stored.recordingId))

        val sent = api.judgementCalls.single().audio
        assertEquals(44 + 5_760_000, sent.size)
        val sentHeader = ByteBuffer.wrap(sent).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 5_760_000, sentHeader.getInt(4), "RIFF 大小")
        assertEquals(5_760_000, sentHeader.getInt(40), "data 大小")
        assertEquals(CallJudgementOutcome.PERSONAL, vault.callJudgement(stored.recordingId)?.result)
        assertTrue(api.uploads.isEmpty(), "判成私人後沒有任何一段上傳")
        assertEquals(44L + dataBytes, first.length(), "原檔不能動")
    }

    @Test
    fun `一到兩小時的單段通話仍只裁開頭三分鐘送判，不讀整份也不當壞檔`() = runBlocking {
        val stored = accept()
        val first = File(vault.segments(stored.recordingId).first { it.idx == 0L }.file_path)
        val dataBytes = 90 * 60 * 32_000 // 90 分鐘，約 165 MB，超過舊 25 MB 上限
        writeSparseWav(first, dataBytes)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        prepareUpload(stored.recordingId)

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(stored.recordingId))

        val sent = api.judgementCalls.single().audio
        assertEquals(44 + 5_760_000, sent.size)
        val sentHeader = ByteBuffer.wrap(sent).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + 5_760_000, sentHeader.getInt(4), "RIFF 大小")
        assertEquals(5_760_000, sentHeader.getInt(40), "data 大小")
        assertEquals(CallJudgementOutcome.PERSONAL, vault.callJudgement(stored.recordingId)?.result)
        assertTrue(api.uploads.isEmpty())
        assertEquals(44L + dataBytes, first.length(), "原檔不能動")
    }

    @Test
    fun `雙聲道等其他格式也不送端點`() = runBlocking {
        val stored = accept()
        val first = File(vault.segments(stored.recordingId).first { it.idx == 0L }.file_path)
        val header = header(64_000).also { bytes ->
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(22, 2)
        }
        first.writeBytes(header + ByteArray(64_000))
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertTrue(api.judgementCalls.isEmpty())
        assertEquals(CallJudgementOutcome.INVALID_AUDIO, vault.callJudgement(stored.recordingId)?.result)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `判斷收到三開頭也記成失敗類別，照常整理`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException("bad_request", 307, "轉址不跟隨") }
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)

        assertEquals(CallJudgementOutcome.FAILED, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `通話判斷總期限涵蓋雲端重試最壞情況與傳輸`() {
        assertEquals(150_000L, ApiClient.JUDGEMENT_DEADLINE_MS)
        assertEquals(20_000L, ApiClient.CALENDAR_EVENT_JUDGEMENT_DEADLINE_MS)
    }

    @Test
    fun `判斷總期限涵蓋完整回應，晚到的答案逾時算一次失敗不採用也不放行`() = runBlocking {
        val stored = accept()
        prepareUpload(stored.recordingId)
        val server = ServerSocket(0)
        val accepted = AtomicReference<Socket?>()
        val body = """{"result":"CALL_JUDGEMENT_RESULT_PERSONAL"}""".toByteArray()
        val worker = Thread({
            runCatching {
                val socket = server.accept()
                accepted.set(socket)
                socket.use { s ->
                    // 讀完請求（含音檔本文）後先回標頭，本文延遲才送：測總期限涵蓋讀完整份回應。
                    val input = s.getInputStream()
                    val header = ByteArrayOutputStream()
                    while (!header.toString(Charsets.ISO_8859_1.name()).contains("\r\n\r\n")) {
                        val byte = input.read()
                        if (byte < 0) return@use
                        header.write(byte)
                    }
                    val head = header.toString(Charsets.ISO_8859_1.name())
                    val contentLength = Regex("(?i)content-length:\\s*(\\d+)")
                        .find(head)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    var remaining = contentLength
                    val buffer = ByteArray(8192)
                    while (remaining > 0) {
                        val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                        if (read < 0) return@use
                        remaining -= read
                    }
                    val output = s.getOutputStream()
                    output.write(
                        ("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    output.flush()
                    Thread.sleep(700)
                    runCatching { output.write(body); output.flush() }
                }
            }
        }, "slow-judgement-server").apply { isDaemon = true; start() }
        try {
            val real = ApiClient(
                "http://127.0.0.1:${server.localPort}",
                TokenProvider { "session-token" },
                DeviceIdProvider { "dev_test" },
                callJudgementDeadlineMs = 200,
            )
            val wrapped = object : CloudApi by api {
                override suspend fun judgeCall(recordingId: String, audio: ByteArray) =
                    real.judgeCall(recordingId, audio)
            }
            val slow = ProcessingCoordinator(
                vault = vault,
                api = wrapped,
                uploader = SegmentUploader(wrapped) { vault.rememberedTerms() },
                clock = clock,
                timezone = { "Asia/Taipei" },
                online = { true },
            )
            val startedAt = System.nanoTime()
            val outcome = slow.process(stored.recordingId)
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
            assertEquals(ProcessOutcome.Retry, outcome)
            assertNull(vault.callJudgement(stored.recordingId), "逾時晚到的答案不採用")
            assertTrue(elapsedMs < 1_500, "總期限要涵蓋讀完整份回應（實際 ${elapsedMs}ms）")
            assertTrue(api.uploads.isEmpty(), "逾時未判定前不放行上傳")
        } finally {
            runCatching { accepted.get()?.close() }
            runCatching { server.close() }
            worker.interrupt()
        }
    }

    @Test
    fun `判斷失敗只記一次並照常走上傳重試`() = runBlocking {
        val stored = accept()
        api.judgementResponse = { throw ApiException("upstream_unavailable", 502, "上游失敗") }
        var uploads = 0
        api.uploadResponse = { call ->
            uploads++
            if (uploads == 1) {
                segmentUploadResponse {
                    segment = recordingSegment {
                        workspaceId = HandoffFixtures.WORKSPACE
                        recordingId = call.recordingId
                        index = call.index
                        startMs = call.startMs
                        endMs = call.endMs
                        localDigest = call.digest
                        state = SegmentState.SEGMENT_STATE_FAILED
                    }
                }
            } else {
                prepareUpload(stored.recordingId)
                api.uploadResponse(call)
            }
        }
        api.draft = Draft.newBuilder()
            .setWorkspaceId(HandoffFixtures.WORKSPACE)
            .setDraftId("draft_retry")
            .setRecordingId(stored.recordingId)
            .setRevision(1)
            .build()

        assertEquals(ProcessOutcome.Retry, coordinator.process(stored.recordingId))
        assertEquals(CallJudgementOutcome.FAILED, vault.callJudgement(stored.recordingId)?.result)
        assertEquals(1, api.judgementCalls.size)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)
        assertEquals(1, api.judgementCalls.size, "已有結果的重試不再判斷")
        assertEquals(1, vault.allCallJudgements().size)
        assertNotNull(vault.draftForRecording(stored.recordingId))
    }

    @Test
    fun `同一通重送判斷只留一個結果也不重複整理`() = runBlocking {
        val stored = accept()
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        prepareUpload(stored.recordingId)

        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)
        assertTrue(coordinator.process(stored.recordingId) is ProcessOutcome.Ready)
        val runner = CallJudgementRunner(vault, api, clock)
        runner.ensureJudged(stored.recordingId)

        assertEquals(1, api.judgementCalls.size)
        assertEquals(1, api.draftCalls.size)
        assertEquals(1, vault.allCallJudgements().size)
        assertEquals(CallJudgementOutcome.BUSINESS, vault.callJudgement(stored.recordingId)?.result)
    }

    @Test
    fun `判斷到一半被關掉重開後已有結果不重判已整理不重做，沒結果的照常整理`() = runBlocking {
        // 有結果但還沒開始整理：重開後直接整理，不再問模型。
        val judged = accept(handoffId = "hnd_resume_judged")
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        CallJudgementRunner(vault, api, clock).ensureJudged(judged.recordingId)
        assertEquals(1, api.judgementCalls.size)
        prepareUpload(judged.recordingId)

        assertTrue(coordinator.process(judged.recordingId) is ProcessOutcome.Ready)
        assertEquals(1, api.judgementCalls.size, "已有結果不重判")
        assertEquals(1, api.draftCalls.size)

        // 已有結果也有草稿：重開再跑不重判、不重傳、不重做草稿。
        val uploadsBefore = api.uploads.size
        val judgementBefore = api.judgementCalls.size
        val draftsBefore = api.draftCalls.size
        assertTrue(coordinator.process(judged.recordingId) is ProcessOutcome.Ready)
        assertEquals(judgementBefore, api.judgementCalls.size)
        assertEquals(uploadsBefore, api.uploads.size)
        assertEquals(draftsBefore, api.draftCalls.size)

        // 沒結果的（判斷到一半被關掉）：重開後照常判斷與整理一次。
        val unjudged = accept(handoffId = "hnd_resume_unjudged")
        prepareUpload(unjudged.recordingId)
        assertTrue(coordinator.process(unjudged.recordingId) is ProcessOutcome.Ready)
        assertEquals(2, api.judgementCalls.size)
        assertNotNull(vault.draftForRecording(unjudged.recordingId))
    }

    @Test
    fun `結果與按下標成私人的時間只存在本機 Vault，重開後還在`() {
        val directory = TestDatabaseDirs.newDir("judgement-db-")
        val file = File(directory, "vault.db")
        val driver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        com.toptomcruise.missy.v2.data.db.MissyDatabase.Schema.create(driver).value
        try {
            val first = Vault(com.toptomcruise.missy.v2.data.db.MissyDatabase(driver), clock)
            first.recordCallJudgementIfAbsent("rec_keep", CallJudgementOutcome.PERSONAL, clock.now)
            first.setCallJudgementManualPrivate("rec_keep", clock.now + 5_000)
            val reopenedDriver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
            try {
                val reopened = Vault(com.toptomcruise.missy.v2.data.db.MissyDatabase(reopenedDriver), clock)
                val row = reopened.callJudgement("rec_keep")
                assertEquals(CallJudgementOutcome.PERSONAL, row?.result)
                assertEquals(clock.now, row?.judgedAtMs)
                assertEquals(clock.now + 5_000, row?.manualPrivateAtMs)
            } finally {
                reopenedDriver.close()
            }
        } finally {
            driver.close()
            directory.deleteRecursively()
        }
    }

    @Test
    fun `到期清理刪逐字稿沿用同一條路，也清掉講者與場次為鍵的設定`() {
        val recordingId = "rec_retention_same_path"
        vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 100, "到期逐字稿")
        vault.renameSpeaker(recordingId, "講者 1", "到期講者")
        vault.insertCallLabelIfAbsent(recordingId, "INCOMING", "到期標籤")
        vault.setSetting("note:$recordingId", "到期私人設定")

        vault.deleteTranscript(recordingId)

        assertTrue(vault.transcriptLines(recordingId).isEmpty())
        assertTrue(vault.speakerNames(recordingId).isEmpty())
        assertNull(vault.callLabel(recordingId))
        assertNull(vault.setting("note:$recordingId"))
    }

    private fun writeSparseWav(file: File, dataBytes: Int) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(44L + dataBytes)
            raf.seek(0)
            raf.write(header(dataBytes))
        }
    }

    private fun header(dataBytes: Int): ByteArray {
        val out = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(36 + dataBytes)
        out.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1)
        out.putShort(1)
        out.putInt(16_000)
        out.putInt(32_000)
        out.putShort(2)
        out.putShort(16)
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(dataBytes)
        return out.array()
    }
}
