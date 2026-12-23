package com.toptomcruise.missy.v2.data.handoff

import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.File

/** 票 #233：交接當下用既有的手機正規化比對本機聯絡人；命中不問模型，記成聯絡人。 */
class HandoffContactMatchTest {
    private val clock = FixedClock(HandoffFixtures.OCCURRED + 60_000)
    private val filesDir: File = TestDatabaseDirs.newDir("contact-match-")
    private val vault: Vault = testVault(clock)
    private val ownership = HandoffFixtures.Ownership()

    private fun store() = CallHandoffStore(vault, filesDir, clock, HandoffFixtures.WORKSPACE, "dev_test", 0, ownership)

    private fun accept(handoffId: String, phone: String?): CallHandoffResult.Stored {
        val result = store().accept(
            handoff = HandoffFixtures.handoff(handoffId = handoffId),
            open = { ByteArrayInputStream(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)) },
            verifiedCallerName = null,
            verifiedPhoneNumber = phone,
        )
        assertTrue(result is CallHandoffResult.Stored, "預期收下：$result")
        return result as CallHandoffResult.Stored
    }

    @Test
    fun `電話正規化後相同就是聯絡人，不另寫一套比對`() {
        vault.createContact(
            ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "+886 912-345-678"),
        )
        val stored = accept("hnd_contact_1", phone = "0912-345-678")
        val row = vault.callJudgement(stored.recordingId)
        assertEquals(CallJudgementOutcome.CONTACT, row?.result)
        assertEquals(clock.now, row?.judgedAtMs)
        assertNull(row?.manualPrivateAtMs)
    }

    @Test
    fun `公司電話上的號碼也算已存聯絡人`() {
        vault.createContact(
            ContactDraft(name = "晴禾總機", brandIds = listOf("brand_a"), companyPhone = "02-2712-3456"),
        )
        val stored = accept("hnd_contact_company", phone = "+886 2 2712 3456")
        assertEquals(CallJudgementOutcome.CONTACT, vault.callJudgement(stored.recordingId)?.result)
    }

    @Test
    fun `沒有號碼或不在聯絡人時不先寫結果，交給雲端判斷`() {
        vault.createContact(
            ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"),
        )
        val unknown = accept("hnd_contact_unknown", phone = "0987-654-321")
        assertNull(vault.callJudgement(unknown.recordingId))
        val noPhone = accept("hnd_contact_none", phone = null)
        assertNull(vault.callJudgement(noPhone.recordingId))
    }

    @Test
    fun `同一份重送不重寫第一次的聯絡人結果`() {
        vault.createContact(
            ContactDraft(name = "林玉芬", brandIds = listOf("brand_a"), phone = "0912-345-678"),
        )
        val handoff = HandoffFixtures.handoff(handoffId = "hnd_contact_dup")
        val first = store().accept(
            handoff,
            open = { ByteArrayInputStream(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)) },
            verifiedCallerName = null,
            verifiedPhoneNumber = "0912-345-678",
        ) as CallHandoffResult.Stored
        clock.now += 5_000
        val second = store().accept(
            handoff,
            open = { ByteArrayInputStream(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)) },
            verifiedCallerName = null,
            verifiedPhoneNumber = "0912-345-678",
        ) as CallHandoffResult.Stored
        assertTrue(second.duplicate)
        assertEquals(first.recordingId, second.recordingId)
        assertEquals(1, vault.allCallJudgements().size)
        assertEquals(HandoffFixtures.OCCURRED + 60_000, vault.callJudgement(first.recordingId)?.judgedAtMs)
    }
}
