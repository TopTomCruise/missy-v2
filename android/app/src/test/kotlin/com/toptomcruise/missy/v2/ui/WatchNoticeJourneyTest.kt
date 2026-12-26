package com.toptomcruise.missy.v2.ui

import android.app.Notification
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchListResponse
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.domain.MailNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.reminder.ToldNotices
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** 票 #434：雲端判成立 → 手機放口袋、只靠系統排著的鬧鐘醒來 → 使用者當天真的看得到。只換雲端與時鐘。 */
@Config(sdk = [35], application = LeaveTestApp::class)
class WatchNoticeJourneyTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")
    override val appClock get() = clock
    override val appZone: ZoneId get() = taipei

    @After
    fun stopCapturing() {
        RecorderState.capturing = false
    }

    /** 對照組：白天成立、手機剛好醒來就會響。 */
    @Test
    fun 對方回信_白天成立_手機醒來就響() {
        val account = startApp(at(8, 0))
        cloudHas { watch(WatchKind.WATCH_KIND_MAIL_REPLY, at(10, 5), "山霧美業回信了", "預算沒問題") }
        clock.now = at(10, 10)
        wake(account)
        assertEquals(listOf("山霧美業回信了"), titles())
    }

    @Test
    fun 三天沒動靜_雲端清晨整理早報時判成立_當天要提醒() {
        val account = startApp(at(6, 0))
        cloudHas { watch(WatchKind.WATCH_KIND_QUIET_DAYS, at(6, 30), "山霧美業 3 天沒有新往來", "上次是 12/15") }
        liveThroughDay(account)
        assertTrue("整天的通知：${texts()}", texts().any { "3 天沒有新往來" in it })
    }

    @Test
    fun 只說日期_那天早上那一則要講到這件事() {
        val account = startApp(at(6, 0))
        cloudHas {
            val base = watch(WatchKind.WATCH_KIND_AT_TIME, at(7, 30), "晴禾選品", "問預算").toBuilder()
                .setTargetDate("2025-12-18")
            if (clock.now >= at(7, 30)) base.build() else base.setState(WatchState.WATCH_STATE_ACTIVE).setTriggeredAtMs(0).build()
        }
        liveThroughDay(account)
        assertTrue("整天的通知：${texts()}", texts().any { "問預算" in it })
    }

    @Test
    fun 指定下午三點_手機放口袋_三點左右要響() {
        val account = startApp(at(8, 0))
        cloudHas {
            val base = watch(WatchKind.WATCH_KIND_AT_TIME, at(15, 0), "晴禾選品", "問預算").toBuilder()
                .setTargetDate("2025-12-18").setTimeOfDay("15:00")
            if (clock.now >= at(15, 0)) base.build() else base.setState(WatchState.WATCH_STATE_ACTIVE).setTriggeredAtMs(0).build()
        }
        liveThroughDay(account)
        assertTrue("整天的通知：${texts()}", texts().any { "問預算" in it })
    }

    @Test
    fun 錄音中_盯的事成立_先不響() {
        val account = startApp(at(8, 0))
        cloudHas { watch(WatchKind.WATCH_KIND_MAIL_REPLY, at(10, 5), "山霧美業回信了", "預算沒問題") }
        clock.now = at(10, 10)
        RecorderState.capturing = true
        wake(account)
        assertEquals(emptyList<String>(), titles())
    }

    @Test
    fun 同一封信已用客戶回信通知過_幫我盯著不再響第二次() {
        val account = startApp(at(8, 0))
        ToldNotices(account.vault).mark(MailNotice.keyOf("mail_same"), NoticeRule.Kind.DAYTIME, at(10, 5))
        cloudHas {
            watch(WatchKind.WATCH_KIND_MAIL_REPLY, at(10, 5), "山霧美業回信了", "預算沒問題")
                .toBuilder().setTriggerMailId("mail_same").build()
        }
        clock.now = at(10, 10)
        wake(account)
        assertEquals(emptyList<String>(), titles())
    }

    private fun startApp(now: Long): AccountData {
        clock.now = now
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn("ws_jia")
        return app.currentAccount()
    }

    private fun cloudHas(rule: () -> WatchRule?) {
        cloud("ws_jia").reference.fallback.watchList = {
            WatchListResponse.newBuilder().apply { rule()?.let(::addWatches) }.build()
        }
    }

    private fun watch(kind: WatchKind, atMs: Long, title: String, body: String): WatchRule = WatchRule.newBuilder()
        .setWatchId("w_1").setBrandId("brand_a").setBrandName(title.take(4)).setKind(kind)
        .setState(WatchState.WATCH_STATE_TRIGGERED).setTriggeredAtMs(atMs).setTriggerTitle(title).setTriggerBody(body)
        .setReminderText(body).build()

    /** 不開 App：只有系統排著的鬧鐘叫醒手機，走到晚上 21:00。 */
    private fun liveThroughDay(account: AccountData) {
        wake(account)
        repeat(60) {
            val next = alarms().minOfOrNull { it.triggerAtTime } ?: return
            if (next >= at(21, 0)) return
            clock.now = maxOf(next, clock.now + 60_000)
            wake(account)
        }
    }

    private fun wake(account: AccountData) = runBlocking {
        retryBusy { account.reschedule() }
        account.awaitReminder()
    }

    private fun titles() = posted().filter { it.channelId == "watch_for_me" }.map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }

    private fun texts() = posted().map {
        listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).joinToString("|") { key -> it.extras.getCharSequence(key)?.toString().orEmpty() }
    }

    private fun at(hour: Int, minute: Int): Long =
        ZonedDateTime.of(LocalDate.parse("2025-12-18"), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()
}
