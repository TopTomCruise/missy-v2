package com.toptomcruise.missy.v2.ui

import android.app.Notification
import android.content.Intent
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.MailCircleResponse
import com.toptomcruise.missy.v2.MailDoorbellResponse
import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.WaitingMailsResponse
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.handoff.GmailDoorbellScope
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import com.toptomcruise.missy.v2.data.handoff.RecorderHandoffReceiver
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 票 #453 第 2 段：從送名單、收到門鈴到跳通知（沿用共用 MailNotice 規則）與中斷清空的旅程。 */
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = LeaveTestApp::class)
class GmailDoorbellJourneyTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")
    override val appClock get() = clock
    override val appZone: ZoneId get() = taipei

    @Test
    fun 收到門鈴去雲端查一次並立刻通知_LINE訊息與未連Gmail忽略() {
        val account = startApp(at(10, 0))
        val fake = cloud("ws_jia").reference.fallback
        val receiver = RecorderHandoffReceiver()

        // LINE_MESSAGE 同一個 action，必須忽略，不查雲端。
        receiver.handleDoorbell(
            account,
            """{"protocol":1,"schemaVersion":1,"kind":"LINE_MESSAGE","hintId":"l-1","senderName":"王小明"}""",
        )
        assertTrue(fake.doorbellCalls.isEmpty())

        // 雲端回 checked=true, read=1 且有 waiting mail → 立刻跳通知。
        fake.doorbellReply = { _, _, _ ->
            fake.waiting = WaitingMailsResponse.newBuilder().addMails(
                WaitingMail.newBuilder()
                    .setMailId("m_bell_1")
                    .setBrandId("brand_a")
                    .setBrandDisplayName("山霧美業")
                    .setDealId("deal_a")
                    .setSenderName("林經理")
                    .setReceivedOn("2025-12-18")
                    .setReceivedAtMs(at(9, 59))
                    .setExcerpt("問報價何時寄出"),
            ).build()
            MailDoorbellResponse.newBuilder().setChecked(true).setRead(1).build()
        }
        receiver.handleDoorbell(
            account,
            """{"protocol":1,"schemaVersion":1,"kind":"GMAIL_HINT","hintId":"g-1-7","fromEmail":null,"senderName":"林經理","subject":"Re: 報價"}""",
        )
        assertEquals(listOf(Triple("", "林經理", false)), fake.doorbellCalls)
        assertEquals(listOf("山霧美業回信了，在等你"), replies())

        // 同一封信再響一次：共用 ToldNotices 去重，不重複跳通知。
        receiver.handleDoorbell(
            account,
            """{"protocol":1,"schemaVersion":1,"kind":"GMAIL_HINT","hintId":"g-2-7","fromEmail":null,"senderName":"林經理","subject":"Re: 報價"}""",
        )
        assertEquals(listOf("山霧美業回信了，在等你"), replies())
    }

    @Test
    fun 送名單合併聯絡人與寄過信的人_中斷清空且版號遞增() {
        val account = startApp(at(10, 0))
        val fake = cloud("ws_jia").reference.fallback
        account.vault.createContact(ContactDraft(name = "林經理", brandIds = listOf("brand_a"), email = "lin@mist.example"))
        fake.mailCircle = MailCircleResponse.newBuilder().addEmails("ceo@mist.example").addNames("王總").build()

        val sent = mutableListOf<Intent>()
        runBlocking {
            GmailDoorbellScope.sync(context, account.vault, account.api, clock) { sent += it }
        }
        val firstPayload = sent.single().getStringExtra(HandoffProtocol.EXTRA_PAYLOAD).orEmpty()
        assertEquals(HandoffProtocol.ACTION_INTAKE_SCOPE, sent.single().action)
        assertTrue(firstPayload.contains("lin@mist.example"))
        assertTrue(firstPayload.contains("ceo@mist.example"))
        assertTrue(firstPayload.contains("林經理"))
        assertTrue(firstPayload.contains("王總"))

        // 中斷 Gmail：送空名單且版號嚴格大於前一份。
        GmailDoorbellScope.clear(context, account.vault, clock) { sent += it }
        val clearedPayload = sent.last().getStringExtra(HandoffProtocol.EXTRA_PAYLOAD).orEmpty()
        assertTrue(clearedPayload.contains(""""contactEmails":[]"""))
        assertTrue(clearedPayload.contains(""""contactNames":[]"""))
        assertFalse(clearedPayload.contains("lin@mist.example"))
        val rev1 = Regex(""""revision":(\d+)""").find(firstPayload)!!.groupValues[1].toLong()
        val rev2 = Regex(""""revision":(\d+)""").find(clearedPayload)!!.groupValues[1].toLong()
        assertTrue("中斷版號要嚴格遞增", rev2 > rev1)
    }

    private fun startApp(now: Long): AccountData {
        clock.now = now
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn("ws_jia")
        val account = app.currentAccount()
        cloud("ws_jia").reference.fallback.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        runBlocking {
            account.repository.refreshGmailConnection()
            retryBusy {
                account.vault.saveDeal(
                    Deal.newBuilder().setWorkspaceId("ws_jia").setDealId("deal_a").setBrandId("brand_a")
                        .setBrandDisplayName("山霧美業").setShortName("案").setRevision(1).build(),
                )
            }
        }
        return account
    }

    private fun replies(): List<String> =
        posted().filter { it.channelId == "mail_reply" }.map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }

    private fun at(hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDate.parse("2025-12-18"), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()
}
