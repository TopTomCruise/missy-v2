package com.toptomcruise.missy.v2.data.judgement

import com.toptomcruise.missy.v2.CallJudgementResponse
import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.SegmentState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.CallHandoffStore
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffSource
import com.toptomcruise.missy.v2.data.state.SkipRuleUi
import com.toptomcruise.missy.v2.data.state.SkippedAudio
import com.toptomcruise.missy.v2.data.state.SkippedCallsUi
import com.toptomcruise.missy.v2.data.state.skippedCalls
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.ui.toView
import com.toptomcruise.missy.v2.recordingSegment
import com.toptomcruise.missy.v2.segmentUploadResponse
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.time.ZoneId

/** 票 #339：判成私人的通話自動略過。入口與 [CallJudgementTest] 同一條：收件 → 處理協調器 → 假雲端。 */
class CallSkipTest {
    private val clock = FixedClock(HandoffFixtures.OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("skip-")
    private lateinit var vault: Vault
    private lateinit var api: FakeCloudApi
    private lateinit var coordinator: ProcessingCoordinator

    @BeforeEach
    fun setUp() {
        vault = testVault(clock)
        api = FakeCloudApi()
        coordinator = coordinator()
    }

    private fun coordinator(online: Boolean = true, mode: CallSkipMode = CallSkipMode.CURRENT) = ProcessingCoordinator(
        vault = vault,
        api = api,
        uploader = SegmentUploader(api) { vault.rememberedTerms() },
        clock = clock,
        timezone = { "Asia/Taipei" },
        online = { online },
        skipMode = mode,
    )

    private fun accept(
        handoffId: String = HandoffFixtures.HANDOFF_ID,
        source: HandoffSource = HandoffSource.PHONE_INCOMING,
        verifiedName: String? = null,
        verifiedPhone: String? = null,
        verifiedLine: String? = null,
        appName: String? = null,
        segments: Int = 2,
        occurredAtMs: Long = HandoffFixtures.OCCURRED,
    ): String {
        val store = CallHandoffStore(
            vault = vault,
            filesDir = filesDir,
            clock = clock,
            workspaceId = HandoffFixtures.WORKSPACE,
            deviceId = "dev_test",
            consentVersion = 0,
            ownership = HandoffFixtures.Ownership(),
        )
        val result = store.accept(
            handoff = HandoffFixtures.handoff(handoffId = handoffId, source = source, segments = segments)
                .copy(occurredAtMs = occurredAtMs),
            open = { ByteArrayInputStream(HandoffFixtures.wavBytes(32_000)) },
            verifiedCallerName = verifiedName,
            verifiedPhoneNumber = verifiedPhone,
            verifiedLineName = verifiedLine,
            appCallerName = appName,
        )
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return (result as CallHandoffResult.Stored).recordingId
    }

    private fun cloudWorks(recordingId: String) {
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
                        endMs = call.startMs + 900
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
        api.judgementResponse = { CallJudgementResponse.newBuilder().setResult(result).build() }
    }

    @Test
    fun `判成私人就略過：除了判斷用的第一段沒有任何一段送出手機`() = runBlocking {
        val recordingId = accept()
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        cloudWorks(recordingId)

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(recordingId))

        assertEquals(1, api.judgementCalls.size, "只送判斷用的第一段")
        assertTrue(api.uploads.isEmpty(), "略過的通話一段都不上傳：${api.uploads}")
        assertNull(vault.draftForRecording(recordingId))
        assertTrue(vault.transcriptLines(recordingId).isEmpty())
        assertTrue(vault.segments(recordingId).all { File(it.file_path).isFile }, "錄音留在手機")
    }

    // ---------------------------------------------------------------- 照常整理：只有明確私人才略過

    @Test
    fun `業務通話照常整理`() = assertProcessedNormally { judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS) }

    @Test
    fun `不確定照常整理`() = assertProcessedNormally { judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_UNCERTAIN) }

    @Test
    fun `判斷失敗照常整理`() = assertProcessedNormally { failJudgement(ApiException("upstream_unavailable", 502, "上游失敗")) }

    @Test
    fun `判斷逾時照常整理`() = assertProcessedNormally { failJudgement(ApiException.timeout(IOException("timeout"))) }

    @Test
    fun `判斷額度用完照常整理`() = assertProcessedNormally { failJudgement(ApiException("quota_exceeded", 429, "額度用完")) }

    @Test
    fun `伺服器沒設定好照常整理`() = assertProcessedNormally { failJudgement(ApiException("internal", 500, "伺服器設定錯誤")) }

    @Test
    fun `判斷時連不上照常整理`() = assertProcessedNormally { failJudgement(ApiException.network(IOException("連不上"))) }

    @Test
    fun `沒有網路照常整理`() = assertProcessedNormally(coordinator = { coordinator(online = false) }) {
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
    }

    @Test
    fun `第一段音檔格式不對照常整理`() = assertProcessedNormally(
        prepare = { File(vault.segments(it).first { segment -> segment.idx == 0L }.file_path).writeBytes(ByteArray(12) { 0x41 }) },
    ) { judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL) }

    @Test
    fun `只標記模式下判成私人照常整理`() = assertProcessedNormally(
        coordinator = { coordinator(mode = CallSkipMode.MARK_ONLY) },
    ) { judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL) }

    // ---------------------------------------------------------------- 順序：聯絡人 → 以後都略過 → 模型

    @Test
    fun `以後都略過的號碼不上傳也不問模型`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", verifiedPhone = "0912-345-678", verifiedName = "林美玲"))

        val next = accept("hnd_b", verifiedPhone = "+886 912 345 678", verifiedName = "別的名字")
        assertSkippedWithoutSending(next)
        assertEquals(CallJudgementOutcome.SKIP_RULE, vault.callJudgement(next)?.result)
    }

    @Test
    fun `已存聯絡人比以後都略過優先`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", verifiedPhone = "0912-345-678"))
        vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"))

        val next = accept("hnd_b", verifiedPhone = "0912-345-678")
        cloudWorks(next)
        val calls = api.judgementCalls.size

        assertTrue(coordinator.process(next) is ProcessOutcome.Ready)
        assertEquals(calls, api.judgementCalls.size, "聯絡人直接整理，不送模型")
        assertEquals(CallJudgementOutcome.CONTACT, vault.callJudgement(next)?.result)
    }

    @Test
    fun `號碼不同就不套用略過`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", verifiedPhone = "0912-345-678", verifiedName = "林美玲"))

        val other = accept("hnd_b", verifiedPhone = "0987-654-321", verifiedName = "林美玲")
        cloudWorks(other)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)

        assertTrue(coordinator.process(other) is ProcessOutcome.Ready)
    }

    @Test
    fun `LINE 的略過要同一來源與完整名稱`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", source = HandoffSource.LINE_CALL, verifiedLine = "王淑芬"))
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)

        val partial = accept("hnd_b", source = HandoffSource.LINE_CALL, verifiedLine = "王淑芬 業務")
        cloudWorks(partial)
        assertTrue(coordinator.process(partial) is ProcessOutcome.Ready, "名稱不完整相同不算")

        val phone = accept("hnd_c", verifiedName = "王淑芬")
        cloudWorks(phone)
        assertTrue(coordinator.process(phone) is ProcessOutcome.Ready, "電話和 LINE 是不同來源")

        val same = accept("hnd_d", source = HandoffSource.LINE_CALL, verifiedLine = "王淑芬")
        assertSkippedWithoutSending(same)
    }

    @Test
    fun `沒有號碼和名稱的通話不能加入以後都略過`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a"))

        assertTrue(vault.callSkips.rules().isEmpty())
    }

    @Test
    fun `已存聯絡人的通話標成私人也不加入以後都略過`() = runBlocking {
        val recordingId = processedCall("hnd_a", verifiedPhone = "0912-345-678")
        vault.createContact(ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"))

        markPrivateAlways(recordingId)

        assertTrue(vault.callSkips.rules().isEmpty())
    }

    @Test
    fun `舊通話已經整理過就不回頭套用略過`() = runBlocking {
        val old = processedCall("hnd_old", verifiedPhone = "0912-345-678")
        markPrivateAlways(processedCall("hnd_new", verifiedPhone = "0912-345-678"))
        val uploads = api.uploads.size

        coordinator.process(old)

        assertNotNull(vault.draftForRecording(old))
        assertNull(vault.callSkips.skipped(old))
        assertEquals(uploads, api.uploads.size)
    }

    // ---------------------------------------------------------------- 救回

    @Test
    fun `這是業務通話：開始整理而且不再判斷`() = runBlocking {
        val recordingId = skippedCall()

        assertTrue(vault.requestCallRescue(recordingId, clock.now))
        assertTrue(coordinator.process(recordingId) is ProcessOutcome.Ready)

        assertEquals(1, api.judgementCalls.size)
        assertEquals(2, api.uploads.size)
        assertEquals(CallJudgementOutcome.RESCUED, vault.callJudgement(recordingId)?.result)
        assertNull(vault.callSkips.skipped(recordingId), "離開略過清單")
        assertNotNull(vault.draftForRecording(recordingId))
    }

    @Test
    fun `沒網路按救回：卡片留著，連上才開始`() = runBlocking {
        val recordingId = skippedCall()
        api.uploadResponse = { throw ApiException.network(IOException("連不上")) }

        vault.requestCallRescue(recordingId, clock.now)
        assertEquals(ProcessOutcome.Retry, coordinator.process(recordingId))
        assertTrue(vault.callSkips.isRescuing(recordingId), "雲端還沒回覆，不能先消失")

        cloudWorks(recordingId)
        assertTrue(coordinator.process(recordingId) is ProcessOutcome.Ready)
        assertNull(vault.callSkips.skipped(recordingId))
    }

    @Test
    fun `救回不會取消以後都略過`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", verifiedPhone = "0912-345-678"))
        val next = accept("hnd_b", verifiedPhone = "0912-345-678")
        assertSkippedWithoutSending(next)
        cloudWorks(next)

        vault.requestCallRescue(next, clock.now)
        assertTrue(coordinator.process(next) is ProcessOutcome.Ready)

        assertEquals(1, vault.callSkips.rules().size)
    }

    @Test
    fun `錄音到期就救不回來`() = runBlocking {
        val recordingId = skippedCall()
        clock.now += Retention.AUDIO_MS

        assertFalse(vault.requestCallRescue(recordingId, clock.now))
        assertNotNull(vault.callSkips.skipped(recordingId))
    }

    @Test
    fun `等網路等到錄音到期：不上傳，回到只剩紀錄`() = runBlocking {
        val recordingId = skippedCall()
        vault.requestCallRescue(recordingId, clock.now)
        clock.now += Retention.AUDIO_MS

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(recordingId))

        assertTrue(api.uploads.isEmpty())
        assertTrue(vault.callSkips.isHeld(recordingId))
    }

    // ---------------------------------------------------------------- 手動標成私人與復原

    @Test
    fun `標成私人後四秒內復原：草稿回來，略過清單和規則一起撤掉`() = runBlocking {
        val recordingId = processedCall("hnd_a", verifiedPhone = "0912-345-678", verifiedName = "林美玲")
        markPrivate(recordingId, alwaysSkip = true)
        assertNotNull(vault.callSkips.skipped(recordingId))
        assertEquals(1, vault.callSkips.rules().size)

        assertTrue(vault.restorePrivateDeletion("token_$recordingId", clock.now + 1_000))

        assertNotNull(vault.draftForRecording(recordingId))
        assertNull(vault.callSkips.skipped(recordingId))
        assertTrue(vault.callSkips.rules().isEmpty())
    }

    @Test
    fun `手動標私人的通話也能救回`() = runBlocking {
        val recordingId = processedCall("hnd_a", verifiedName = "林美玲")
        markPrivate(recordingId, alwaysSkip = false)
        clock.now += 10_000
        cloudWorks(recordingId)

        assertTrue(vault.requestCallRescue(recordingId, clock.now))
        assertTrue(coordinator.process(recordingId) is ProcessOutcome.Ready)

        assertNotNull(vault.draftForRecording(recordingId))
        assertNull(vault.callSkips.skipped(recordingId))
    }

    // ---------------------------------------------------------------- 中途被關掉、重送

    @Test
    fun `判斷到一半 App 被關掉：重開接著判斷，只略過一次`() = runBlocking {
        val recordingId = accept()
        cloudWorks(recordingId)
        api.judgementResponse = { throw CancellationException("程序被收掉") }
        runCatching { coordinator.process(recordingId) }
        assertNull(vault.callJudgement(recordingId))

        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        val restarted = coordinator()
        assertEquals(ProcessOutcome.NothingToDo, restarted.process(recordingId))
        assertEquals(ProcessOutcome.NothingToDo, restarted.process(recordingId))
        accept()

        assertEquals(1, vault.callSkips.allSkipped().size)
        assertTrue(api.uploads.isEmpty())
    }

    // ---------------------------------------------------------------- 清單投影

    @Test
    fun `到期的紀錄不算進略過幾通，滿三十天刪掉`() = runBlocking {
        skippedCall("hnd_old")
        clock.now += Retention.AUDIO_MS
        skippedCall("hnd_new", occurredAtMs = clock.now - 60_000)

        val week = skippedCalls(vault, clock.now, TAIPEI, online = true)
        assertEquals(listOf(SkippedAudio.KEPT, SkippedAudio.EXPIRED), week.calls.map { it.audio })
        assertEquals(1, week.rescuableCount)

        clock.now += Retention.TRANSCRIPT_MS - Retention.AUDIO_MS
        val month = skippedCalls(vault, clock.now, TAIPEI, online = true)
        assertEquals(1, month.calls.size)
        assertEquals(0, month.rescuableCount)
    }

    @Test
    fun `LINE 已存聯絡人比以後都略過優先`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", source = HandoffSource.LINE_CALL, verifiedLine = "王淑芬"))
        vault.createContact(ContactDraft(name = "王淑芬", brandIds = listOf("brand_a"), lineName = "王淑芬"))
        val next = accept("hnd_b", source = HandoffSource.LINE_CALL, verifiedLine = "王淑芬")
        cloudWorks(next)
        val judged = api.judgementCalls.size

        assertTrue(coordinator.process(next) is ProcessOutcome.Ready)

        assertEquals(judged, api.judgementCalls.size)
        assertNull(vault.callSkips.skipped(next))
    }

    @Test
    fun `每日清理：七天只清錄音，三十天連姓名號碼一起刪`() = runBlocking {
        val id = accept(verifiedPhone = "0912-345-678", verifiedName = "林美玲")
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        coordinator.process(id)
        val files = vault.segments(id).map { File(it.file_path) }

        clock.now = HandoffFixtures.OCCURRED + Retention.AUDIO_MS - 1
        RetentionCleanup.run(vault, filesDir, clock.now)
        assertTrue(files.all { it.isFile }, "不提早")
        assertTrue(vault.isCallAudioAvailable(id, clock.now))

        clock.now += 1
        RetentionCleanup.run(vault, filesDir, clock.now)
        assertTrue(files.none { it.exists() }, "不延長")
        val expired = skippedCalls(vault, clock.now, TAIPEI, online = true).calls.single()
        assertEquals(SkippedAudio.EXPIRED, expired.audio)
        assertEquals("林美玲", expired.name)

        clock.now = HandoffFixtures.OCCURRED + Retention.TRANSCRIPT_MS
        RetentionCleanup.run(vault, filesDir, clock.now)
        assertNull(vault.callSkips.identity(id))
        assertNull(vault.callLabel(id))
        assertTrue(skippedCalls(vault, clock.now, TAIPEI, online = true).calls.isEmpty())
    }

    @Test
    fun `有名稱的對象清單不帶號碼，沒名稱的才帶`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", verifiedPhone = "0912-345-678", verifiedName = "林美玲"))
        markPrivateAlways(processedCall("hnd_b", verifiedPhone = "0987-654-321"))

        val rules = skippedCalls(vault, clock.now, TAIPEI, online = true).rules

        assertEquals(setOf("林美玲" to null, null to "0987654321"), rules.map { it.name to it.phone }.toSet())
    }

    @Test
    fun `沒名稱也沒號碼的對象寫未知來電和加入時間`() {
        val rule = SkipRuleUi("r1", CallSourceKind.PHONE, name = null, phone = null, createdAtMs = clock.now)

        val shown = SkippedCallsUi(rules = listOf(rule), nowMs = clock.now).toView().rules.single().name

        assertTrue(shown.matches(Regex("""未知來電（今天 \d{2}:\d{2}）""")), shown)
    }

    @Test
    fun `另一個帳號的金庫看不到略過清單與對象`() = runBlocking {
        markPrivateAlways(processedCall("hnd_a", verifiedPhone = "0912-345-678"))

        val other = testVault(clock)

        assertTrue(other.callSkips.allSkipped().isEmpty())
        assertTrue(other.callSkips.rules().isEmpty())
    }

    // ---------------------------------------------------------------- 支撐

    private fun failJudgement(error: ApiException) {
        api.judgementResponse = { throw error }
    }

    private fun assertProcessedNormally(
        coordinator: () -> ProcessingCoordinator = { this.coordinator },
        prepare: (String) -> Unit = {},
        judgement: () -> Unit,
    ) = runBlocking {
        val recordingId = accept()
        judgement()
        cloudWorks(recordingId)
        prepare(recordingId)

        assertTrue(coordinator().process(recordingId) is ProcessOutcome.Ready)

        assertEquals(2, api.uploads.size)
        assertNotNull(vault.draftForRecording(recordingId))
        assertNull(vault.callSkips.skipped(recordingId))
    }

    private suspend fun assertSkippedWithoutSending(recordingId: String) {
        val judged = api.judgementCalls.size
        val uploaded = api.uploads.size

        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(recordingId))

        assertEquals(judged, api.judgementCalls.size)
        assertEquals(uploaded, api.uploads.size)
        assertNotNull(vault.callSkips.skipped(recordingId))
    }

    /** 一通整理完、有草稿的業務通話。 */
    private suspend fun processedCall(
        handoffId: String,
        source: HandoffSource = HandoffSource.PHONE_INCOMING,
        verifiedName: String? = null,
        verifiedPhone: String? = null,
        verifiedLine: String? = null,
    ): String {
        val recordingId = accept(handoffId, source, verifiedName, verifiedPhone, verifiedLine)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        cloudWorks(recordingId)
        assertTrue(coordinator.process(recordingId) is ProcessOutcome.Ready)
        return recordingId
    }

    private suspend fun skippedCall(
        handoffId: String = HandoffFixtures.HANDOFF_ID,
        occurredAtMs: Long = HandoffFixtures.OCCURRED,
    ): String {
        val recordingId = accept(handoffId, occurredAtMs = occurredAtMs)
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL)
        cloudWorks(recordingId)
        assertEquals(ProcessOutcome.NothingToDo, coordinator.process(recordingId))
        return recordingId
    }

    private fun markPrivate(recordingId: String, alwaysSkip: Boolean) {
        val draftId = vault.draftForRecording(recordingId)!!.draft_id
        assertTrue(
            vault.beginPrivateDeletion(draftId, "token_$recordingId", clock.now, clock.now + 4_000, alwaysSkip),
        )
    }

    private fun markPrivateAlways(recordingId: String) = markPrivate(recordingId, alwaysSkip = true)

    private companion object {
        val TAIPEI: ZoneId = ZoneId.of("Asia/Taipei")
    }

    @Test
    fun `公司電話略過後清單看得到對方名稱，但不能加入以後都略過`() = runBlocking {
        val recordingId = accept("hnd_pbx", source = HandoffSource.CLOUD_PBX, appName = "王經理")
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        cloudWorks(recordingId)
        assertTrue(coordinator.process(recordingId) is ProcessOutcome.Ready)

        markPrivateAlways(recordingId)

        val list = skippedCalls(vault, clock.nowMs(), ZoneId.of("Asia/Taipei"), online = true)
        assertEquals("王經理", list.calls.single().name)
        assertTrue(list.rules.isEmpty())
    }

    @Test
    fun `公司電話標成私人後救回，對方名稱還在`() = runBlocking {
        val recordingId = accept("hnd_pbx", source = HandoffSource.CLOUD_PBX, appName = "王經理")
        judgeAs(CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS)
        cloudWorks(recordingId)
        assertTrue(coordinator.process(recordingId) is ProcessOutcome.Ready)
        markPrivateAlways(recordingId)
        assertNull(vault.callLabel(recordingId))

        assertTrue(vault.requestCallRescue(recordingId, clock.now))

        assertEquals("王經理", vault.callLabel(recordingId)?.counterpart_name)
    }
}
