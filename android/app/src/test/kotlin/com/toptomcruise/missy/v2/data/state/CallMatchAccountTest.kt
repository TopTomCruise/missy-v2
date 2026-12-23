package com.toptomcruise.missy.v2.data.state

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.account.TestWorkApp
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.handoff.HandoffFixtures
import com.toptomcruise.missy.v2.data.handoff.HandoffIntake
import com.toptomcruise.missy.v2.data.handoff.VerifiedCallerName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 票 #232：換帳號不用前一個帳號的聯絡人配對，暫存也不跨帳號。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class CallMatchAccountTest : AccountSwitchTestBase() {
    @Test
    fun 換帳號不用前一個帳號的聯絡人配對且暫存清掉() {
        val app = launchApp()
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val brand = com.toptomcruise.missy.v2.brand {
            brandId = "brand_jia"; displayName = "甲的品牌"; revision = 1
            createdAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
            updatedAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
        }
        jia.vault.replaceBrandCache(listOf(brand))
        jia.vault.createContact(ContactDraft(name = "甲的通訊錄", brandIds = listOf("brand_jia"), phone = "0912-345-678"))

        val payloadJia = HandoffFixtures.payload("hnd_232_acct_jia", segments = 1)
            .replace("\"callerName\":null", "\"callerName\":null,\"verifiedPhoneNumber\":\"0912-345-678\"")
        val stepJia = HandoffIntake.of(payloadJia) as HandoffIntake.Step.Accept
        val storedJia = jia.repository.acceptCallHandoff(
            stepJia.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            null, VerifiedCallerName.readPhone(payloadJia, stepJia.handoff), null,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored
        assertNotNull(jia.vault.localCallMatch(storedJia.recordingId)?.chosenBrandId)

        app.signIn("ws_yi")
        val yi = app.currentAccount()
        val brandYi = com.toptomcruise.missy.v2.brand {
            brandId = "brand_yi"; displayName = "乙的品牌"; revision = 1
            createdAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
            updatedAt = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(1)
        }
        yi.vault.replaceBrandCache(listOf(brandYi))
        val payloadYi = HandoffFixtures.payload("hnd_232_acct_yi", segments = 1)
            .replace("\"callerName\":null", "\"callerName\":null,\"verifiedPhoneNumber\":\"0912-345-678\"")
        val stepYi = HandoffIntake.of(payloadYi) as HandoffIntake.Step.Accept
        val storedYi = yi.repository.acceptCallHandoff(
            stepYi.handoff, HandoffFixtures.open(HandoffFixtures.wavBytes(HandoffFixtures.LONG_CALL_BYTES)),
            null, VerifiedCallerName.readPhone(payloadYi, stepYi.handoff), null,
        ) as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored

        val matchYi = yi.vault.localCallMatch(storedYi.recordingId)!!
        assertEquals("乙看不到甲的聯絡人", 0, matchYi.candidateBrandIds.size)
        assertNull(matchYi.chosenBrandId)
        assertEquals("0912345678", matchYi.phoneNorm)
        assertNull("甲的暫存不帶到乙", yi.vault.localCallMatch(storedJia.recordingId))
        assertEquals(0, yi.vault.allContacts().size)

        app.signIn("ws_jia")
        assertEquals(listOf("brand_jia"), app.currentAccount().vault.localCallMatch(storedJia.recordingId)?.candidateBrandIds)
        assertNull(app.currentAccount().vault.localCallMatch(storedYi.recordingId))
    }
}
