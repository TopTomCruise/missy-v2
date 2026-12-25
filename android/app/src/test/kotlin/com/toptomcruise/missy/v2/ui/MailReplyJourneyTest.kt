package com.toptomcruise.missy.v2.ui

import android.app.Notification
import android.os.Looper
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.MailRecord
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.WaitingMailsResponse
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 票 #433：雲端固定時段（12:00／18:00）讀到客戶回信 → 手機自己醒來響一則 → 點了在那個商機看得到這封信。
 * 真的 AppContainer、帳號那一組、通知列、鬧鐘與 MainActivity；只換雲端、session、資料庫驅動與時鐘。
 */
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = LeaveTestApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class MailReplyJourneyTest : AccountSwitchTestBase() {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val taipei = ZoneId.of("Asia/Taipei")
    override val appClock get() = clock
    override val appZone: ZoneId get() = taipei
    private var activity: ActivityController<MainActivity>? = null

    @After
    fun closeActivity() {
        RecordingRuntime.reset()
        activity?.pause()?.stop()?.destroy()
    }

    /** 對照組：同一份資料，只要手機有醒來就會響。 */
    @Test
    fun 手機在中午過後有醒來就會響() {
        val account = startApp(at(8, 0))
        cloudReadsReply()
        clock.now = at(12, 10)
        wake(account)
        assertEquals(listOf("山霧美業回信了，在等你"), replies())
    }

    @Test
    fun 上午客戶回信_雲端中午讀到_手機放口袋沒開App_當天也會響() {
        val account = startApp(at(8, 0))
        wake(account)
        // 不開 App、不改待辦：只有系統排著的鬧鐘會叫醒手機，一路走到晚上 21:00。
        repeat(200) {
            val next = alarms().minOfOrNull { it.triggerAtTime } ?: return@repeat
            if (next >= at(21, 0)) return@repeat
            clock.now = maxOf(next, clock.now + 60_000)
            // 雲端 12:00 固定檢查，10 分鐘內讀完。
            if (clock.now >= at(12, 10)) cloudReadsReply()
            wake(account)
        }
        assertEquals(listOf("山霧美業回信了，在等你"), replies())
    }

    @Test
    fun 拉取等回覆清單暫時失敗_會排重試鬧鐘不丟掉通知() {
        val account = startApp(at(12, 20))
        cloud("ws_jia").reference.fallback.waitingFailure = ApiException("offline", 503, "暫時連不上")
        wake(account)
        assertEquals(listOf(at(12, 35)), alarms().map { it.triggerAtTime })

        cloud("ws_jia").reference.fallback.waitingFailure = null
        cloudReadsReply()
        clock.now = at(12, 35)
        wake(account)
        assertEquals(listOf("山霧美業回信了，在等你"), replies())
    }

    /** 對照組：App 還活著時也一樣斷一次網。 */
    @Test
    fun 中午叫醒時剛好斷網_App還活著_連上後當天仍會響() = offlineAtNoon(killed = false)

    @Test
    fun 中午叫醒時剛好斷網_App已被系統關掉_連上後當天仍會響() = offlineAtNoon(killed = true)

    private fun offlineAtNoon(killed: Boolean) {
        var account = startApp(at(8, 0))
        val fake = cloud("ws_jia").reference.fallback
        runBlocking { account.repository.refreshGmailConnection() }
        account.let(::wake)
        assertEquals(listOf(at(12, 15)), alarms().map { it.triggerAtTime })

        cloudReadsReply()
        clock.now = at(12, 15)
        val down = ApiException(ApiException.CODE_NETWORK, 0, "連不上")
        fake.gmailGetFailure = down
        fake.waitingFailure = down
        if (killed) {
            val restarted = launchApp()
            (context as LeaveTestApp).container = restarted
            restarted.awaitAccount("ws_jia")
            account = restarted.currentAccount()
        }
        wake(account)

        // 12:20 恢復連線；之後只有系統排著的鬧鐘會叫醒手機。
        fake.gmailGetFailure = null
        fake.waitingFailure = null
        repeat(50) {
            val next = alarms().minOfOrNull { it.triggerAtTime } ?: return@repeat
            if (next >= at(21, 0)) return@repeat
            clock.now = maxOf(next, clock.now + 60_000)
            wake(account)
        }
        assertEquals(listOf("山霧美業回信了，在等你"), replies())
    }

    /** 對照組：上次看的是別家，點通知會換品牌、重讀，看得到這封信。 */
    @Test
    fun 上次看的是別家_點回信通知_商機頁看得到這封信() = tapShowsMail(lastSeen = "b")

    @Test
    fun 上次看的就是這一家_點回信通知_商機頁看得到這封信() = tapShowsMail(lastSeen = "a")

    @Test
    fun 手機停在這個商機頁就放著_點回信通知_看得到這封信() = tapShowsMail(lastSeen = "a", leaveOnDeal = true)

    @Test
    fun 對話面板開著時點回信通知_收起對話面板並打開商機() {
        val account = startApp(at(8, 0))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        onScreen { openMissy() }
        assertTrue("面板先開著", presenter().ui.value.missy != null)

        cloudReadsReply()
        clock.now = at(12, 10)
        wake(account)
        val notification = posted().single { it.channelId == "mail_reply" }
        requireNotNull(activity).newIntent(shadowOf(notification.contentIntent).savedIntent)
        waitTag("missy-screen:Deal")
        assertNull(presenter().ui.value.missy)
        waitUntil { SUMMARY in presenter().ui.value.dealPage.toString() }
    }

    @Test
    fun 錄音中點回信通知_留在錄音頁() {
        val account = startApp(at(8, 0))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        cloudReadsReply()
        clock.now = at(12, 10)
        wake(account)
        val notification = posted().single { it.channelId == "mail_reply" }

        RecordingRuntime.begin("rec_live")
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = "rec_live",
                workspaceId = "ws_jia",
                startedAtMs = clock.now,
                elapsedMs = 1_000,
                segmentsSaved = 0,
                silencedSinceMs = null,
                levels = emptyList(),
                autoStopAtMs = clock.now + 3_600_000,
            ),
        )
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            presenter().ui.value.screen == T1Screen.Recording
        }

        requireNotNull(activity).newIntent(shadowOf(notification.contentIntent).savedIntent)
        compose.waitForIdle()
        assertEquals(T1Screen.Recording, presenter().ui.value.screen)
    }

    private fun tapShowsMail(lastSeen: String, leaveOnDeal: Boolean = false) {
        val account = startApp(at(8, 0))
        activity = Robolectric.buildActivity(MainActivity::class.java).setup()
        compose.waitForIdle()
        onScreen { openDealOf("brand_$lastSeen", "deal_$lastSeen") }
        waitTag("missy-screen:Deal")
        waitUntil { snapshotReads > 0 }
        if (!leaveOnDeal) {
            onScreen { backHome() }
            waitTag("missy-screen:Home")
        }

        cloudReadsReply()
        clock.now = at(12, 10)
        wake(account)
        val notification = posted().single { it.channelId == "mail_reply" }
        requireNotNull(activity).newIntent(shadowOf(notification.contentIntent).savedIntent)
        waitTag("missy-screen:Deal")

        waitUntil { SUMMARY in presenter().ui.value.dealPage.toString() }
    }

    // ---------------------------------------------------------------- 場景

    @Volatile private var letterRead = false
    @Volatile private var snapshotReads = 0

    @Test
    fun 沒連Gmail時不排白天讀信叫醒鬧鐘() {
        val account = startApp(at(8, 0), gmailConnected = false)
        wake(account)
        // 早報本身仍會排隔天 07:30，但沒連 Gmail 不得排 12:15／18:15 讀信叫醒。
        assertTrue("沒連 Gmail 不應排 12:15 鬧鐘", alarms().none { it.triggerAtTime == at(12, 15) || it.triggerAtTime == at(18, 15) })
    }

    private fun startApp(now: Long, gmailConnected: Boolean = true): AccountData {
        clock.now = now
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn("ws_jia")
        val account = app.currentAccount()
        if (gmailConnected) {
            cloud("ws_jia").reference.fallback.seedGmail(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, "tom@qinghe.example")
        }
        for (id in listOf("a", "b")) runBlocking { retryBusy { account.vault.saveDeal(deal(id)) } }
        cloud("ws_jia").reference.fallback.dealSnapshotReply = { dealId ->
            val id = dealId.removePrefix("deal_")
            snapshotReads++
            DealSnapshot.newBuilder().setWorkspaceId("ws_jia").setDeal(deal(id)).apply {
                if (id == "a" && letterRead) {
                    addMails(
                        MailRecord.newBuilder().setMailId("m_1").setSenderName("林經理").setSenderEmail("lin@mist.example")
                            .setReceivedOn("2025-12-18").setExcerpt(SUMMARY).setWaitingForReply(true),
                    )
                }
            }.build()
        }
        return account
    }

    private fun deal(id: String): Deal = Deal.newBuilder().setWorkspaceId("ws_jia").setDealId("deal_$id").setBrandId("brand_$id")
        .setBrandDisplayName(if (id == "a") "山霧美業" else "小島餐飲").setShortName("案").setRevision(1).build()

    /** 雲端讀完那封 09:50 的客戶回信。 */
    private fun cloudReadsReply() {
        letterRead = true
        cloud("ws_jia").reference.fallback.waiting = WaitingMailsResponse.newBuilder().addMails(
            WaitingMail.newBuilder().setMailId("m_1").setBrandId("brand_a").setBrandDisplayName("山霧美業").setDealId("deal_a")
                .setSenderName("林經理").setReceivedOn("2025-12-18").setReceivedAtMs(at(9, 50)).setExcerpt(SUMMARY),
        ).build()
    }

    /** 鬧鐘接收器做的那一件事。 */
    private fun wake(account: AccountData) = runBlocking {
        retryBusy { account.reschedule() }
        account.awaitReminder()
    }

    private fun replies(): List<String> =
        posted().filter { it.channelId == "mail_reply" }.map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }

    private fun at(hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDate.parse("2025-12-18"), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()

    private fun presenter(): T1Presenter = MainActivity::class.java.getDeclaredField("presenter")
        .apply { isAccessible = true }
        .get(requireNotNull(activity).get()) as T1Presenter

    private fun onScreen(block: T1Presenter.() -> Unit) {
        presenter().block()
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    private fun waitTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
    }

    private fun waitUntil(condition: () -> Boolean) = compose.waitUntil(10_000) {
        shadowOf(Looper.getMainLooper()).idle()
        condition()
    }

    private companion object {
        const val SUMMARY = "問報價單何時寄出"
    }
}
