package com.toptomcruise.missy.v2.data.judgement

import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.db.Handoff_receipt
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.state.SkipReason
import com.toptomcruise.missy.v2.data.state.SkipRuleUi
import com.toptomcruise.missy.v2.data.state.skippedCalls
import com.toptomcruise.missy.v2.ui.toView
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.time.ZoneId
import java.util.UUID

/** 票 #477：略過卡直接設定以後都略過、名單只留身分、原因與分秒、取消與復原。 */
class SkipPrivacyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(1_766_000_000_000L)

    private fun vault(): Vault = testVault(clock, taipei)

    private fun skipped(
        vault: Vault,
        id: String,
        durationMs: Long,
        outcome: CallJudgementOutcome?,
        phone: String? = null,
        name: String? = null,
        source: CallSourceKind = CallSourceKind.PHONE,
        occurredAtMs: Long = clock.now - 60_000,
    ): String {
        val file = File(System.getProperty("java.io.tmpdir"), "missy-skip-$id-${UUID.randomUUID()}.wav")
        file.writeBytes(ByteArray(1024) { 1 })
        vault.saveSession(
            Recording_session(
                recording_id = id,
                workspace_id = "ws_test",
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = occurredAtMs,
                ended_at = occurredAtMs + durationMs,
                duration_ms = durationMs,
                segment_count = 1,
                consent_version = 0,
                audio_expires_at = Retention.audioExpiresAt(occurredAtMs),
                transcript_expires_at = Retention.transcriptExpiresAt(occurredAtMs),
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = id,
                idx = 0,
                start_ms = 0,
                end_ms = durationMs,
                file_path = file.absolutePath,
                local_digest = "sha256:test",
                state = ProcessingCoordinator.PHASE_LOCAL,
                attempts = 0,
                failure = null,
                transcribed_at = null,
                audio_removed = 0,
            ),
        )
        vault.callSkips.saveIdentityIfAbsent(CallIdentity(id, source, phone, name))
        if (outcome != null) {
            vault.recordCallJudgementIfAbsent(id, outcome, occurredAtMs, skip = true)
        } else {
            vault.callSkips.skip(id, occurredAtMs)
        }
        return id
    }

    @Test
    fun `一般通話顯示實際分秒與可信原因，65 秒整算短通話，缺原因不猜`() {
        val v = vault()
        val short = skipped(v, "rec_short", 65_000, CallJudgementOutcome.TOO_SHORT, phone = "0912345678")
        val model = skipped(v, "rec_model", 222_000, CallJudgementOutcome.PERSONAL, name = "陳怡君")
        val unknown = skipped(v, "rec_unknown", 41_000, null, phone = "0987654321")

        val ui = skippedCalls(v, clock.now, taipei, online = true)
        val byId = ui.calls.associateBy { it.recordingId }
        assertEquals(SkipReason.SHORT, byId.getValue(short).reason)
        assertEquals(SkipReason.MODEL_PRIVATE, byId.getValue(model).reason)
        assertEquals(SkipReason.UNKNOWN, byId.getValue(unknown).reason)
        assertEquals(65_000L, byId.getValue(short).durationMs)
        assertEquals("0912345678", byId.getValue(short).phone)

        val views = ui.toView().calls.associateBy { it.recordingId }
        fun plain(text: String) = text.replace('\u00A0', ' ').replace("\u2060", "")
        assertTrue(plain(views.getValue(short).timeLabel).contains("1 分 05 秒"), views.getValue(short).timeLabel)
        assertTrue(plain(views.getValue(model).timeLabel).contains("3 分 42 秒"), views.getValue(model).timeLabel)
        assertEquals("因短通話略過（65 秒以內）", plain(views.getValue(short).reasonLabel))
        assertEquals("超過 65 秒，開頭 3 分鐘由模型判斷是私人通話", plain(views.getValue(model).reasonLabel))
        assertEquals("沒有留下略過的原因", views.getValue(unknown).reasonLabel)
    }

    @Test
    fun `從略過卡設定以後都略過立刻隱藏同對象舊卡與短通話，不刪資料，可復原且重複不加規則`() {
        val v = vault()
        val short = skipped(v, "rec_old_short", 52_000, CallJudgementOutcome.TOO_SHORT, phone = "0912345678")
        val long = skipped(v, "rec_old_long", 252_000, CallJudgementOutcome.PERSONAL, phone = "0912345678")
        val other = skipped(v, "rec_other", 41_000, CallJudgementOutcome.TOO_SHORT, phone = "0987654321")
        val identity = v.callIdentityFromLocalRows(short)

        val added = v.callSkips.addRuleFromSkipped(
            identity,
            atMs = clock.now,
            expiresAtMs = clock.now + 4_000,
        )
        assertTrue(added is SkipRuleAddResult.Added, "$added")
        val change = (added as SkipRuleAddResult.Added).change
        assertEquals("0912345678", change.label)

        val hidden = skippedCalls(v, clock.now, taipei, online = true)
        assertEquals(listOf(other), hidden.calls.map { it.recordingId })
        assertEquals(1, hidden.rescuableCount)
        assertEquals(listOf("0912345678"), hidden.rules.map { it.phone })
        assertNotNull(v.callSkips.skipped(short), "隱藏不刪略過紀錄")
        assertNotNull(v.callSkips.skipped(long), "隱藏不刪略過紀錄")
        assertNotNull(v.session(short), "隱藏不刪場次")
        assertTrue(File(v.segments(short).single().file_path).isFile, "隱藏不刪錄音")

        val again = v.callSkips.addRuleFromSkipped(
            identity,
            atMs = clock.now + 10,
            expiresAtMs = clock.now + 4_010,
        )
        assertTrue(again is SkipRuleAddResult.Already, "$again")
        assertEquals(1, v.callSkips.rules().size)

        assertTrue(v.callSkips.undo(change.token, clock.now + 3_999))
        assertEquals(0, v.callSkips.rules().size)
        assertEquals(setOf(short, long, other), skippedCalls(v, clock.now, taipei, online = true).calls.map { it.recordingId }.toSet())
    }

    @Test
    fun `復原超過四秒就不能還原，規則留下`() {
        val v = vault()
        val call = skipped(v, "rec_a", 41_000, CallJudgementOutcome.TOO_SHORT, phone = "0912345678")
        val added = v.callSkips.addRuleFromSkipped(
            v.callIdentityFromLocalRows(call),
            atMs = clock.now,
            expiresAtMs = clock.now + 4_000,
        ) as SkipRuleAddResult.Added
        assertFalse(v.callSkips.undo(added.change.token, clock.now + 4_001))
        assertEquals(1, v.callSkips.rules().size)
        assertTrue(skippedCalls(v, clock.now + 4_001, taipei, online = true).calls.isEmpty())
    }

    @Test
    fun `兩個未命名號碼各自取消只影響選中的規則，取消可復原且重複取消不再生效`() {
        val v = vault()
        val a = skipped(v, "rec_a", 65_000, CallJudgementOutcome.TOO_SHORT, phone = "0912000101")
        val b = skipped(v, "rec_b", 41_000, CallJudgementOutcome.TOO_SHORT, phone = "0912000102")
        val ruleA = (v.callSkips.addRuleFromSkipped(v.callIdentityFromLocalRows(a), clock.now, clock.now + 4_000) as SkipRuleAddResult.Added).change
        val ruleB = (v.callSkips.addRuleFromSkipped(v.callIdentityFromLocalRows(b), clock.now + 10, clock.now + 4_010) as SkipRuleAddResult.Added).change
        assertTrue(skippedCalls(v, clock.now, taipei, online = true).calls.isEmpty())

        val cancelled = v.callSkips.cancelRule(ruleA.ruleId, clock.now + 100, clock.now + 4_100)
        assertNotNull(cancelled)
        val after = skippedCalls(v, clock.now + 100, taipei, online = true)
        assertEquals(listOf(a), after.calls.map { it.recordingId })
        assertEquals("0912000101", after.calls.single().phone)
        assertEquals(listOf("0912000102"), after.rules.map { it.phone })
        assertNull(v.callSkips.cancelRule(ruleA.ruleId, clock.now + 101, clock.now + 4_101), "已取消的規則重複取消不生效")

        assertTrue(v.callSkips.undo(cancelled!!.token, clock.now + 1_000))
        assertTrue(skippedCalls(v, clock.now + 1_000, taipei, online = true).calls.isEmpty())
        assertEquals(setOf("0912000101", "0912000102"), v.callSkips.rules().map { it.phoneNorm }.toSet())
    }

    @Test
    fun `取消超過四秒不能復原，原本被隱藏的卡回來且另一條規則不變`() {
        val v = vault()
        val a = skipped(v, "rec_a", 41_000, CallJudgementOutcome.TOO_SHORT, phone = "0912000101")
        val b = skipped(v, "rec_b", 41_000, CallJudgementOutcome.TOO_SHORT, phone = "0912000102")
        v.callSkips.addRuleFromSkipped(v.callIdentityFromLocalRows(a), clock.now, clock.now + 4_000)
        v.callSkips.addRuleFromSkipped(v.callIdentityFromLocalRows(b), clock.now + 1, clock.now + 4_001)
        val rule = v.callSkips.rules().single { it.phoneNorm == "0912000101" }
        val cancelled = v.callSkips.cancelRule(rule.ruleId, clock.now + 10, clock.now + 4_010)!!
        assertFalse(v.callSkips.undo(cancelled.token, clock.now + 4_011))
        val after = skippedCalls(v, clock.now + 4_011, taipei, online = true)
        assertEquals(listOf(a), after.calls.map { it.recordingId })
        assertEquals(listOf("0912000102"), after.rules.map { it.phone })
    }

    @Test
    fun `同名規則靠只有本機看得到的稱呼分辨，比對仍用原姓名，重複稱呼不建立`() {
        val v = vault()
        val lineOld = skipped(v, "rec_line", 310_000, CallJudgementOutcome.PERSONAL, name = "陳怡君", source = CallSourceKind.LINE)
        val phoneOld = skipped(v, "rec_phone", 222_000, CallJudgementOutcome.PERSONAL, phone = "0912345678", name = "陳怡君", source = CallSourceKind.PHONE)
        v.callSkips.addRuleFromSkipped(v.callIdentityFromLocalRows(phoneOld), clock.now, clock.now + 4_000)
        val alias = v.callSkips.addRuleFromSkipped(
            v.callIdentityFromLocalRows(lineOld),
            clock.now + 1,
            clock.now + 4_001,
            localAlias = "工作",
        )
        assertTrue(alias is SkipRuleAddResult.Added, "$alias")
        val rule = (alias as SkipRuleAddResult.Added).change
        assertEquals("陳怡君（工作）", rule.label)
        val stored = v.callSkips.rules().single { it.ruleId == rule.ruleId }
        assertEquals("陳怡君", stored.name)
        assertEquals("工作", stored.localAlias)
        assertTrue(stored.matches(CallIdentity("rec_new", CallSourceKind.LINE, null, "陳怡君")))
        assertFalse(stored.matches(CallIdentity("rec_new", CallSourceKind.PHONE, "0912345678", "陳怡君")))

        val same = v.callSkips.addRuleFromSkipped(
            CallIdentity("rec_new", CallSourceKind.LINE, null, "陳怡君"),
            clock.now + 2,
            clock.now + 4_002,
            localAlias = "工作",
        )
        assertTrue(same is SkipRuleAddResult.Already, "$same")
        val taken = v.callSkips.addRuleFromSkipped(
            CallIdentity("rec_other_phone", CallSourceKind.PHONE, "0987654321", "陳怡君"),
            clock.now + 3,
            clock.now + 4_003,
            localAlias = "工作",
        )
        assertEquals(SkipRuleAddResult.LabelTaken("陳怡君（工作）"), taken)
    }

    @Test
    fun `原音到期只剩紀錄時仍可直接設定固定略過，隱藏不刪原紀錄`() {
        val v = vault()
        val call = skipped(v, "rec_exp", 70_000, CallJudgementOutcome.PERSONAL, phone = "0912345678")
        clock.now += Retention.AUDIO_MS + 1
        val ui = skippedCalls(v, clock.now, taipei, online = true)
        assertEquals(com.toptomcruise.missy.v2.data.state.SkippedAudio.EXPIRED, ui.calls.single().audio)
        val added = v.callSkips.addRuleFromSkipped(
            v.callIdentityFromLocalRows(call),
            clock.now,
            clock.now + 4_000,
        )
        assertTrue(added is SkipRuleAddResult.Added, "$added")
        assertTrue(skippedCalls(v, clock.now, taipei, online = true).calls.isEmpty())
        assertNotNull(v.callSkips.skipped(call))
    }

    @Test
    fun legacyNamesRemainDistinct() {
        val v = vault()
        listOf("0912000101", "0912000102").forEachIndexed { i, phone ->
            val id = skipped(v, "rec_$i", 52_000L, CallJudgementOutcome.TOO_SHORT, phone, "陳怡君")
            v.callSkips.addRuleFor(v.callIdentityFromLocalRows(id), clock.now + i)
        }
        val rows = skippedCalls(v, clock.now, taipei, true).toView().rules
        assertEquals(2, rows.size)
        assertEquals(2, rows.map { it.label }.distinct().size)
    }

    @Test
    fun `以後都略過名單只剩身分，沒名稱又沒號碼顯示未知來電且不附時間`() {
        val rule = SkipRuleUi("r1", CallSourceKind.PHONE, name = null, phone = null, createdAtMs = clock.now)
        val shown = com.toptomcruise.missy.v2.data.state.SkippedCallsUi(rules = listOf(rule), nowMs = clock.now)
            .toView().rules.single()
        assertEquals("未知來電", shown.label)
    }
}
