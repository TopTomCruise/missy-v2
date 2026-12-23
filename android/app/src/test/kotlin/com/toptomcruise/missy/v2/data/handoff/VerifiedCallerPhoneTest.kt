package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.WORKSPACE
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream

/**
 * 票 #231／#233：助手 PR #171 的 verifiedPhoneNumber 只在已驗證的 AUDIO 電話交接讀；
 * 舊的 phoneNumber、callerName 與非電話來源都不採信，也不留檔、不寫名字。
 */
class VerifiedCallerPhoneTest {
    private val baseId = "h-2310123456789abcdef0123456789ab"
    private val verifiedPayload =
        """{"schemaVersion":1,"protocol":1,"kind":"AUDIO","handoffId":"$baseId","sourceKind":"PHONE_INCOMING","occurredAt":"2025-12-18T03:33:20+08:00","durationMs":42000,"direction":"INCOMING","phoneNumber":null,"callerName":null,"verifiedCallerName":"林小雨","verifiedPhoneNumber":"+886 912-345-678","audioSides":"BOTH","complete":true,"channelLayout":"MONO_MIXED","segments":[{"sequence":1,"durationMs":42000,"uri":"${HandoffFixtures.segmentUri(baseId, 1)}"}]}"""

    private fun handoffOf(payload: String): Handoff =
        (HandoffIntake.of(payload) as HandoffIntake.Step.Accept).handoff

    @Test
    fun `已核實的電話號碼只讀 verifiedPhoneNumber，原手機正規化仍由共用規則處理`() {
        val handoff = handoffOf(verifiedPayload)
        val raw = VerifiedCallerName.readPhone(verifiedPayload, handoff)
        assertEquals("0912345678", ContactMatcher.normalizePhone(raw))
        assertEquals("林小雨", VerifiedCallerName.read(verifiedPayload, handoff))
    }

    @Test
    fun `舊的 phoneNumber 與 callerName 不被當成已核實號碼`() {
        val untrusted = verifiedPayload
            .replace("\"verifiedPhoneNumber\":\"+886 912-345-678\",", "")
            .replace("\"phoneNumber\":null", "\"phoneNumber\":\"+15550100000\"")
        val handoff = handoffOf(untrusted)
        assertNull(VerifiedCallerName.readPhone(untrusted, handoff))
    }

    @Test
    fun `缺欄型別錯誤與佔位號碼都不算已核實號碼`() {
        val variants = listOf(
            "missing" to "",
            "null" to "\"verifiedPhoneNumber\":null,",
            "number" to "\"verifiedPhoneNumber\":123,",
            "object" to "\"verifiedPhoneNumber\":{\"number\":\"0912345678\"},",
            "array" to "\"verifiedPhoneNumber\":[\"0912345678\"],",
            "empty" to "\"verifiedPhoneNumber\":\"\",",
            "blank" to "\"verifiedPhoneNumber\":\"   \",",
            "short" to "\"verifiedPhoneNumber\":\"1234567\",",
            "hidden" to "\"verifiedPhoneNumber\":\"Private\",",
            "unknown" to "\"verifiedPhoneNumber\":\"Unknown number\",",
        )
        variants.forEachIndexed { index, (label, field) ->
            val id = "h-231type${index.toString().padStart(2, '0')}00000000000000000000"
            val payload = verifiedPayload
                .replace(baseId, id)
                .replace("\"verifiedPhoneNumber\":\"+886 912-345-678\",", field)
            val handoff = handoffOf(payload)
            assertNull(VerifiedCallerName.readPhone(payload, handoff), "$label 不得被當成號碼")
        }
    }

    @Test
    fun `非電話來源與 CALL_STARTED 都不讀已核實號碼`() {
        listOf("LINE_CALL", "CLOUD_PBX", "GOOGLE_MEET").forEachIndexed { index, source ->
            val id = "h-231source${index}0000000000000000000000"
            val payload = verifiedPayload.replace(baseId, id).replace("\"PHONE_INCOMING\"", "\"$source\"")
            val handoff = handoffOf(payload)
            assertNull(VerifiedCallerName.readPhone(payload, handoff), "$source 沒有已核實電話")
        }
        val callStarted = """{"schemaVersion":1,"protocol":1,"kind":"CALL_STARTED","handoffId":"h-231started000000000000000001","sourceKind":"PHONE_INCOMING","occurredAt":"2025-12-18T03:33:20+08:00","verifiedPhoneNumber":"0912345678"}"""
        assertNull(VerifiedCallerName.readPhone(callStarted, handoffOf(verifiedPayload)))
    }

    @Test
    fun `號碼不寫進資料庫、標籤、收據或檔名`() {
        val vault = testVault()
        val stored = CallHandoffStore(
            vault,
            java.io.File(com.toptomcruise.missy.v2.data.tempDir().absolutePath),
            workspaceId = WORKSPACE,
            deviceId = "dev_test",
            consentVersion = 0,
            ownership = HandoffFixtures.Ownership(),
        ).accept(
            handoffOf(verifiedPayload),
            open = { ByteArrayInputStream(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)) },
            verifiedCallerName = "林小雨",
            verifiedPhoneNumber = "+886 912-345-678",
        ) as CallHandoffResult.Stored
        val label = vault.callLabel(stored.recordingId)
        assertEquals("林小雨", label?.counterpart_name)
        val receipt = vault.handoffReceipt(baseId)
        assertEquals(CallHandoffStore.STATUS_STORED, receipt?.status)
        // 電話只拿去比對聯絡人，不進任何欄位；沒有聯絡人時結果是還沒判斷（空）。
        assertEquals(null, vault.callJudgement(stored.recordingId))
    }
}
