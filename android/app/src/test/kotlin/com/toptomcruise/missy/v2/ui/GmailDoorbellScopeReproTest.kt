package com.toptomcruise.missy.v2.ui

import android.content.ContextWrapper
import android.content.Intent
import android.os.Looper
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.MailCircleResponse
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.handoff.GmailDoorbellScope
import com.toptomcruise.missy.v2.data.handoff.HandoffProtocol
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** PR #470 審查重現測試：名單廣播簽章權限、過期後中斷清空、以及新增聯絡人同步。 */
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = LeaveTestApp::class)
class GmailDoorbellScopeReproTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")
    override val appClock get() = clock
    override val appZone: ZoneId get() = taipei

    @Test
    fun 門鈴名單廣播必須帶簽章權限保護_不能無權限送出客戶名單() {
        val account = startApp(at(10, 0))
        val fake = cloud("ws_jia").reference.fallback
        account.vault.createContact(ContactDraft(name = "林經理", brandIds = listOf("brand_a"), email = "lin@mist.example"))
        fake.mailCircle = MailCircleResponse.newBuilder().addEmails("ceo@mist.example").addNames("王總").build()

        val sent = mutableListOf<Pair<Intent, String?>>()
        val wrapper = object : ContextWrapper(context) {
            override fun sendBroadcast(intent: Intent) {
                sent += intent to null
            }

            override fun sendBroadcast(intent: Intent, receiverPermission: String?) {
                sent += intent to receiverPermission
            }
        }

        runBlocking { GmailDoorbellScope.sync(wrapper, account.vault, account.api, clock) }
        GmailDoorbellScope.clear(wrapper, account.vault, clock)

        assertEquals("應送出同步與清空兩筆廣播", 2, sent.size)
        assertEquals(
            "送出客戶名單必須帶簽章權限，防止未簽章同包名 App 收到個資",
            HandoffProtocol.PERMISSION,
            sent[0].second,
        )
        assertEquals(
            "清空名單也必須帶同一個簽章權限",
            HandoffProtocol.PERMISSION,
            sent[1].second,
        )
    }

    @Test
    fun 背景檢查發現授權過期後_按下中斷Gmail仍須送出空名單清空小app() {
        val account = startApp(at(10, 0))
        val fake = cloud("ws_jia").reference.fallback
        awaitScopeBroadcast { payload -> payload.contains("lin@mist.example") }

        // 1. 雲端授權過期，排程／開機檢查（checkMailWake）先看到過期並把 hint 改寫成 0。
        fake.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED, "tom@qinghe.example")
        runBlocking { account.reschedule() }

        // 2. 使用者在設定頁看到「授權已過期」並按下「中斷連接」。
        val beforeDisconnect = scopeBroadcasts().size
        clock.now += 1_000L
        runBlocking { account.repository.disconnectGmail() }

        // 等背景協程跑完
        repeat(40) {
            shadowOf(Looper.getMainLooper()).idle()
            if (scopeBroadcasts().size > beforeDisconnect) return@repeat
            Thread.sleep(25)
        }

        val afterDisconnect = scopeBroadcasts().drop(beforeDisconnect)
        assertTrue("中斷連接後必須再送出一筆清空名單的 ACTION_INTAKE_SCOPE 廣播", afterDisconnect.isNotEmpty())
        val lastPayload = afterDisconnect.last().getStringExtra(HandoffProtocol.EXTRA_PAYLOAD).orEmpty()
        assertTrue("清空廣播的 contactEmails 必須為空：$lastPayload", lastPayload.contains(""""contactEmails":[]"""))
        assertTrue("清空廣播的 contactNames 必須為空：$lastPayload", lastPayload.contains(""""contactNames":[]"""))
    }

    @Test
    fun Gmail已連接期間新增聯絡人_小app門鈴名單要跟著更新() {
        val account = startApp(at(10, 0))
        awaitScopeBroadcast { payload -> payload.contains("lin@mist.example") }

        val beforeAdd = scopeBroadcasts().size
        clock.now += 1_000L
        runBlocking {
            account.repository.createContactOnline(
                draft = ContactDraft(name = "陳經理", brandIds = listOf("brand_a"), email = "chen@new.example"),
                clientMutationId = "cm_add_contact_repro",
                localCreate = account.vault::saveCloudCreatedContact,
            )
        }

        repeat(40) {
            shadowOf(Looper.getMainLooper()).idle()
            if (scopeBroadcasts().size > beforeAdd) return@repeat
            Thread.sleep(25)
        }

        val afterAdd = scopeBroadcasts().drop(beforeAdd)
        assertTrue("新增聯絡人後應同步更新門鈴名單給小 app", afterAdd.isNotEmpty())
        val lastPayload = afterAdd.last().getStringExtra(HandoffProtocol.EXTRA_PAYLOAD).orEmpty()
        assertTrue("新名單應包含新聯絡人信箱：$lastPayload", lastPayload.contains("chen@new.example"))
        assertTrue("新名單應包含新聯絡人姓名：$lastPayload", lastPayload.contains("陳經理"))
    }

    private fun startApp(now: Long): AccountData {
        clock.now = now
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn("ws_jia")
        val account = app.currentAccount()
        runBlocking {
            retryBusy {
                account.vault.saveDeal(
                    Deal.newBuilder().setWorkspaceId("ws_jia").setDealId("deal_a").setBrandId("brand_a")
                        .setBrandDisplayName("山霧美業").setShortName("案").setRevision(1).build(),
                )
                account.vault.createContact(ContactDraft(name = "林經理", brandIds = listOf("brand_a"), email = "lin@mist.example"))
            }
        }
        cloud("ws_jia").reference.fallback.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        runBlocking { account.repository.refreshGmailConnection() }
        return account
    }

    private fun scopeBroadcasts(): List<Intent> =
        shadowOf(context).broadcastIntents.filter { it.action == HandoffProtocol.ACTION_INTAKE_SCOPE }

    private fun awaitScopeBroadcast(predicate: (String) -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (scopeBroadcasts().any { predicate(it.getStringExtra(HandoffProtocol.EXTRA_PAYLOAD).orEmpty()) }) return
            Thread.sleep(20)
        }
        error("等不到預期的 ACTION_INTAKE_SCOPE 廣播；目前收到=${scopeBroadcasts().map { it.getStringExtra(HandoffProtocol.EXTRA_PAYLOAD) }}")
    }

    private fun at(hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDate.parse("2025-12-18"), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()
}
