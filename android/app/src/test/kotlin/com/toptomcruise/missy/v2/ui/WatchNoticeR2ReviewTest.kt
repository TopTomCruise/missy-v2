package com.toptomcruise.missy.v2.ui

import android.app.Notification
import com.toptomcruise.missy.v2.CreateWatchRequest
import com.toptomcruise.missy.v2.CreateWatchResponse
import com.toptomcruise.missy.v2.UpdateWatchRequest
import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchListResponse
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.AccountSwitchTestBase
import com.toptomcruise.missy.v2.data.domain.MailNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.reminder.ToldNotices
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.annotation.Config

/** PR #468 第二輪複審重現與回歸測試（票 #434）。 */
@Config(sdk = [35], application = LeaveTestApp::class)
class WatchNoticeR2ReviewTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")
    override val appClock get() = clock
    override val appZone: ZoneId get() = taipei

    @Test
    fun 在對話建立下午三點提醒後放口袋_不重開App_三點左右要響() {
        val account = startApp(at(8, 0))
        // 08:00 開機時還沒有這筆追蹤，鬧鐘只排到隔天 07:30。
        wake(account)

        // 10:00 在 App 裡透過對話建立「下午三點提醒我問預算」
        clock.now = at(10, 0)
        val created = WatchRule.newBuilder()
            .setWatchId("w_3pm").setBrandId("brand_a").setBrandName("晴禾選品")
            .setKind(WatchKind.WATCH_KIND_AT_TIME).setState(WatchState.WATCH_STATE_ACTIVE)
            .setTargetDate("2025-12-18").setTimeOfDay("15:00").setReminderText("問預算")
            .build()
        cloud("ws_jia").reference.fallback.watchCreate = {
            CreateWatchResponse.newBuilder().setWatch(created).build()
        }
        cloud("ws_jia").reference.fallback.watchList = {
            val rule = if (clock.now >= at(15, 0)) {
                created.toBuilder()
                    .setState(WatchState.WATCH_STATE_TRIGGERED)
                    .setTriggeredAtMs(at(15, 0))
                    .setTriggerTitle("晴禾選品")
                    .setTriggerBody("問預算")
                    .build()
            } else {
                created
            }
            WatchListResponse.newBuilder().addWatches(rule).build()
        }
        runBlocking {
            val res = account.repository.watches.create(
                CreateWatchRequest.newBuilder()
                    .setClientMutationId("cm_3pm")
                    .setBrandId("brand_a")
                    .setKind(WatchKind.WATCH_KIND_AT_TIME)
                    .setTargetDate("2025-12-18")
                    .setTimeOfDay("15:00")
                    .setReminderText("問預算")
                    .build(),
            )
            assertTrue("建立追蹤應成功：${res.exceptionOrNull()}", res.isSuccess)
            account.awaitReminder()
        }

        // 建立完鎖螢幕放口袋：不再手動開 App，只靠已排好的系統鬧鐘醒來，走到 21:00
        runAlarmsUntil(account, at(21, 0))
        assertTrue("整天的通知：${texts()}", texts().any { "問預算" in it })
    }

    @Test
    fun 當天已響滿2次_下午盯著成立_不該當場破上限響第3次且隔天不重響() {
        val account = startApp(at(7, 30))
        // 07:30 沒早報也沒到期件，今天早上安靜結束
        wake(account)

        // 白天已經響滿 2 次（每天 2 次上限）
        val told = ToldNotices(account.vault)
        told.mark(MailNotice.keyOf("m_1"), NoticeRule.Kind.DAYTIME, at(9, 0))
        told.mark(MailNotice.keyOf("m_2"), NoticeRule.Kind.DAYTIME, at(11, 0))

        // 15:00 盯著的客戶回信成立
        val triggered = WatchRule.newBuilder()
            .setWatchId("w_cap").setBrandId("brand_a").setBrandName("山霧美業")
            .setKind(WatchKind.WATCH_KIND_MAIL_REPLY).setState(WatchState.WATCH_STATE_TRIGGERED)
            .setTriggeredAtMs(at(15, 0))
            .setTriggerTitle("山霧美業：林經理回信")
            .setTriggerBody("下週可以安排")
            .build()
        cloud("ws_jia").reference.fallback.watchList = {
            WatchListResponse.newBuilder().addWatches(triggered).build()
        }

        clock.now = at(15, 5)
        wake(account)
        // 已達當天 2 次上限，15:05 不應該當場再響第 3 次通知
        val afternoonHits = texts().filter { "下週可以安排" in it || "林經理回信" in it }
        assertEquals("當天已響滿 2 次，下午不應立刻再響第 3 次：$afternoonHits", emptyList<String>(), afternoonHits)

        // 隔天 07:30 早報醒來，只該看到一次
        clock.now = at(7, 30, day = "2025-12-19")
        wake(account)
        val totalHits = texts().filter { "下週可以安排" in it || "林經理回信" in it }
        assertEquals("隔天早上總共只該通知一次：$totalHits", 1, totalHits.size)
    }

    @Test
    fun 當天已響滿2次_併入早報記帳後_隔天0730不該再用watch頻道再響第二次() {
        val account = startApp(at(7, 30))
        // 07:30 有一筆只說日期的提醒，讓今天早上那一則真的貼在通知列
        val dateOnly = WatchRule.newBuilder()
            .setWatchId("w_morning").setBrandId("brand_b").setBrandName("晴禾選品")
            .setKind(WatchKind.WATCH_KIND_AT_TIME).setState(WatchState.WATCH_STATE_TRIGGERED)
            .setTargetDate("2025-12-18").setTriggeredAtMs(at(7, 30))
            .setTriggerTitle("晴禾選品").setTriggerBody("問預算").setReminderText("問預算")
            .build()
        cloud("ws_jia").reference.fallback.watchList = {
            WatchListResponse.newBuilder().addWatches(dateOnly).build()
        }
        wake(account)

        // 白天已經響滿 2 次
        val told = ToldNotices(account.vault)
        told.mark(MailNotice.keyOf("m_1"), NoticeRule.Kind.DAYTIME, at(9, 0))
        told.mark(MailNotice.keyOf("m_2"), NoticeRule.Kind.DAYTIME, at(11, 0))

        // 15:00 另一筆客戶回信成立 → 延到隔天 07:30 早報
        val replyWatch = WatchRule.newBuilder()
            .setWatchId("w_cap2").setBrandId("brand_a").setBrandName("山霧美業")
            .setKind(WatchKind.WATCH_KIND_MAIL_REPLY).setState(WatchState.WATCH_STATE_TRIGGERED)
            .setTriggeredAtMs(at(15, 0))
            .setTriggerTitle("山霧美業：林經理回信")
            .setTriggerBody("下週可以安排")
            .build()
        cloud("ws_jia").reference.fallback.watchList = {
            WatchListResponse.newBuilder().addWatches(dateOnly).addWatches(replyWatch).build()
        }
        clock.now = at(15, 5)
        wake(account)

        // 隔天 07:30 醒來（雲端 7 天內仍回傳已觸發規則）：不應該再用 watch_for_me 響第二次
        clock.now = at(7, 30, day = "2025-12-19")
        wake(account)
        val watchChannelTitles = posted()
            .filter { it.channelId == "watch_for_me" }
            .map { it.extras.getString(Notification.EXTRA_TITLE).orEmpty() }
        assertEquals("已在早報顯示過的追蹤，隔天不應再響第二次：$watchChannelTitles", emptyList<String>(), watchChannelTitles)
    }

    @Test
    fun 改時間停用復原與恢復後_舊時間不誤響_新時間只響一次() {
        val account = startApp(at(8, 0))
        wake(account)

        var current = WatchRule.newBuilder()
            .setWatchId("w_sched").setBrandId("brand_a").setBrandName("晴禾選品")
            .setKind(WatchKind.WATCH_KIND_AT_TIME).setState(WatchState.WATCH_STATE_ACTIVE)
            .setTargetDate("2025-12-18").setTimeOfDay("15:00").setReminderText("問預算")
            .build()
        val fb = cloud("ws_jia").reference.fallback
        fb.watchCreate = { CreateWatchResponse.newBuilder().setWatch(current).build() }
        fb.watchUpdate = { _, req ->
            current = current.toBuilder().setTimeOfDay(req.timeOfDay).setRevision(current.revision + 1).build()
            current
        }
        fb.watchStop = {
            current = current.toBuilder().setState(WatchState.WATCH_STATE_STOPPED).build()
            current
        }
        fb.watchResume = {
            current = current.toBuilder().setState(WatchState.WATCH_STATE_ACTIVE).build()
            current
        }
        fb.watchUndo = {
            current = current.toBuilder().setState(WatchState.WATCH_STATE_UNDONE).build()
            current
        }
        fb.watchList = {
            val active = current
            val out = if (active.state == WatchState.WATCH_STATE_ACTIVE && active.timeOfDay == "16:00" && clock.now >= at(16, 0)) {
                active.toBuilder().setState(WatchState.WATCH_STATE_TRIGGERED).setTriggeredAtMs(at(16, 0))
                    .setTriggerTitle("晴禾選品").setTriggerBody("問預算").build()
            } else {
                active
            }
            WatchListResponse.newBuilder().addWatches(out).build()
        }

        // 建立 15:00 → 改到 16:00 → 舊的 15:00 鬧鐘應被換成 16:00
        runBlocking {
            account.repository.watches.create(
                CreateWatchRequest.newBuilder().setClientMutationId("cm_c1").setBrandId("brand_a")
                    .setKind(WatchKind.WATCH_KIND_AT_TIME).setTargetDate("2025-12-18").setTimeOfDay("15:00").setReminderText("問預算").build(),
            )
            account.awaitReminder()
            account.repository.watches.update(
                "w_sched",
                UpdateWatchRequest.newBuilder().setBaseRevision(1).setKind(WatchKind.WATCH_KIND_AT_TIME)
                    .setTargetDate("2025-12-18").setTimeOfDay("16:00").build(),
            )
            account.awaitReminder()
        }
        assertTrue("鬧鐘應已改排到 16:00：${alarms().map { it.triggerAtTime }}", alarms().any { it.triggerAtTime == at(16, 0) })
        assertTrue("舊 15:00 鬧鐘不應殘留：${alarms().map { it.triggerAtTime }}", alarms().none { it.triggerAtTime == at(15, 0) })

        // 停用 → 16:00 鬧鐘收回
        runBlocking {
            account.repository.watches.stop("w_sched")
            account.awaitReminder()
        }
        assertTrue("停用後不應留 16:00 鬧鐘：${alarms().map { it.triggerAtTime }}", alarms().none { it.triggerAtTime == at(16, 0) })

        // 恢復 → 16:00 鬧鐘回來，放口袋走到 21:00 只響一次
        runBlocking {
            account.repository.watches.resume("w_sched")
            account.awaitReminder()
        }
        assertTrue("恢復後應重新排回 16:00 鬧鐘", alarms().any { it.triggerAtTime == at(16, 0) })
        runAlarmsUntil(account, at(21, 0))
        val hits = texts().filter { "問預算" in it }
        assertEquals("只該在 16:00 響一次：$hits", 1, hits.size)
    }

    @Test
    fun 復原剛建立的指定時間提醒_鬧鐘收回且不會響() {
        val account = startApp(at(8, 0))
        wake(account)

        var current = WatchRule.newBuilder()
            .setWatchId("w_undo").setBrandId("brand_a").setBrandName("晴禾選品")
            .setKind(WatchKind.WATCH_KIND_AT_TIME).setState(WatchState.WATCH_STATE_ACTIVE)
            .setTargetDate("2025-12-18").setTimeOfDay("15:00").setReminderText("問預算")
            .build()
        val fb = cloud("ws_jia").reference.fallback
        fb.watchCreate = { CreateWatchResponse.newBuilder().setWatch(current).build() }
        fb.watchUndo = {
            current = current.toBuilder().setState(WatchState.WATCH_STATE_UNDONE).build()
            current
        }
        fb.watchList = { WatchListResponse.newBuilder().addWatches(current).build() }

        runBlocking {
            account.repository.watches.create(
                CreateWatchRequest.newBuilder().setClientMutationId("cm_u1").setBrandId("brand_a")
                    .setKind(WatchKind.WATCH_KIND_AT_TIME).setTargetDate("2025-12-18").setTimeOfDay("15:00").setReminderText("問預算").build(),
            )
            account.awaitReminder()
            assertTrue("建立後應先排 15:00 鬧鐘", alarms().any { it.triggerAtTime == at(15, 0) })
            account.repository.watches.undoCreate("w_undo")
            account.awaitReminder()
        }
        assertTrue("復原後不應留 15:00 鬧鐘", alarms().none { it.triggerAtTime == at(15, 0) })
        runAlarmsUntil(account, at(21, 0))
        assertTrue("復原後整天都不該響：${texts()}", texts().none { "問預算" in it })
    }

    private fun startApp(now: Long): AccountData {
        clock.now = now
        val app = launchApp()
        (context as LeaveTestApp).container = app
        app.signIn("ws_jia")
        return app.currentAccount()
    }

    private fun runAlarmsUntil(account: AccountData, endMs: Long) {
        repeat(60) {
            val next = alarms().minOfOrNull { it.triggerAtTime } ?: return
            if (next >= endMs) return
            clock.now = maxOf(next, clock.now + 60_000)
            wake(account)
        }
    }

    private fun wake(account: AccountData) = runBlocking {
        retryBusy { account.reschedule() }
        account.awaitReminder()
    }

    private fun texts() = posted().map {
        listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)
            .joinToString("|") { key -> it.extras.getCharSequence(key)?.toString().orEmpty() }
    }

    private fun at(hour: Int, minute: Int, day: String = "2025-12-18"): Long =
        ZonedDateTime.of(LocalDate.parse(day), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()
}
