package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import com.toptomcruise.missy.v2.data.calendar.CalendarAttendee
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.watch.CalendarWatchDiff
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #434：幫我盯著通知規則（沿用 NoticeRule）與行事曆差異隱私檢查。 */
class WatchNoticeTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 12, 28)

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date, LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

    private fun watch(
        id: String,
        kind: WatchKind,
        timeOfDay: String = "",
        triggeredAtMs: Long = at(10, 0),
        brandName: String = "山霧美業",
        dealName: String = "會員系統",
        state: WatchState = WatchState.WATCH_STATE_TRIGGERED,
    ): WatchRule = WatchRule.newBuilder()
        .setWatchId(id)
        .setKind(kind)
        .setState(state)
        .setBrandName(brandName)
        .setDealName(dealName)
        .setTimeOfDay(timeOfDay)
        .setTriggeredAtMs(triggeredAtMs)
        .build()

    @Test
    fun `條件類遵守安靜時段、錄音延後、每天 2 次上限與只響一次`() {
        val mail = watch("w1", WatchKind.WATCH_KIND_MAIL_REPLY, triggeredAtMs = at(10, 0))
        val quiet = watch("w2", WatchKind.WATCH_KIND_QUIET_DAYS, triggeredAtMs = at(10, 5))

        // 白天沒事 → 響
        val ok = WatchNotice.plan(listOf(mail), emptyList(), emptySet(), NoticeRule.Moment(at(10, 10), zone))
        assertEquals(listOf("w1"), ok.ring.map { it.watch.watchId })
        assertFalse(ok.ring.single().scheduled)

        // 已經響過 2 次 DAYTIME → 留給早報，不再響
        val twoTold = listOf(
            NoticeRule.Told("mail:a", NoticeRule.Kind.DAYTIME, at(9, 0)),
            NoticeRule.Told("mail:b", NoticeRule.Kind.DAYTIME, at(9, 30)),
        )
        val capped = WatchNotice.plan(listOf(quiet), twoTold, emptySet(), NoticeRule.Moment(at(10, 10), zone))
        assertTrue(capped.ring.isEmpty())

        // 錄音中 → 延後重試
        val rec = WatchNotice.plan(listOf(mail), emptyList(), emptySet(), NoticeRule.Moment(at(10, 10), zone, recording = true))
        assertTrue(rec.ring.isEmpty())
        assertEquals(at(10, 25), rec.retryAtMs)

        // 同一筆已響過 → 不再響
        val told = listOf(NoticeRule.Told(WatchNotice.keyOf(mail), NoticeRule.Kind.DAYTIME, at(10, 10)))
        val again = WatchNotice.plan(listOf(mail), told, emptySet(), NoticeRule.Moment(at(11, 0), zone))
        assertTrue(again.ring.isEmpty())
    }

    @Test
    fun `清晨安靜時段等當天早上7_30_白天已滿2次則延到隔天早報且不重響`() {
        val quiet = watch("w_early", WatchKind.WATCH_KIND_QUIET_DAYS, triggeredAtMs = at(6, 30))
        val early = WatchNotice.plan(listOf(quiet), emptyList(), emptySet(), NoticeRule.Moment(at(6, 0), zone))
        assertTrue(early.ring.isEmpty())
        assertTrue(early.morningItems.isEmpty())
        assertTrue(early.deferToBrief.isEmpty())
        assertEquals(at(7, 30, day), early.retryAtMs)

        val twoTold = listOf(
            NoticeRule.Told("mail:a", NoticeRule.Kind.DAYTIME, at(9, 0)),
            NoticeRule.Told("mail:b", NoticeRule.Kind.DAYTIME, at(11, 0)),
        )
        val reply = watch("w_cap", WatchKind.WATCH_KIND_MAIL_REPLY, triggeredAtMs = at(15, 0))
        val capped = WatchNotice.plan(listOf(reply), twoTold, emptySet(), NoticeRule.Moment(at(15, 5), zone))
        assertTrue(capped.ring.isEmpty())
        assertTrue(capped.morningItems.isEmpty())
        assertEquals(listOf(WatchNotice.DeferredBrief(WatchNotice.scheduledKeyOf(reply), day.plusDays(1).toString())), capped.deferToBrief)
        assertEquals(at(7, 30, day.plusDays(1)), capped.retryAtMs)

        val deferredMap = mapOf(WatchNotice.scheduledKeyOf(reply) to day.plusDays(1).toString())
        val stillToday = WatchNotice.plan(listOf(reply), twoTold, emptySet(), NoticeRule.Moment(at(18, 0), zone), deferredMap)
        assertTrue(stillToday.ring.isEmpty())
        assertTrue(stillToday.morningItems.isEmpty())

        val nextMorning = WatchNotice.plan(listOf(reply), emptyList(), emptySet(), NoticeRule.Moment(at(7, 30, day.plusDays(1)), zone), deferredMap)
        assertTrue(nextMorning.ring.isEmpty())
        assertEquals(listOf("w_cap"), nextMorning.morningItems.map { it.watchId })

        val afterShown = WatchNotice.plan(
            listOf(reply),
            emptyList(),
            setOf(WatchNotice.scheduledKeyOf(reply)),
            NoticeRule.Moment(at(8, 0, day.plusDays(1)), zone),
            deferredMap,
        )
        assertTrue(afterShown.ring.isEmpty())
        assertTrue(afterShown.morningItems.isEmpty())
    }

    @Test
    fun `指定明確時間的提醒在白天準時響且不算進 2 次上限，安靜時段改到隔天早上 7_30`() {
        val scheduled = watch("ws", WatchKind.WATCH_KIND_AT_TIME, timeOfDay = "14:00", triggeredAtMs = at(14, 0))
        val twoTold = listOf(
            NoticeRule.Told("mail:a", NoticeRule.Kind.DAYTIME, at(9, 0)),
            NoticeRule.Told("mail:b", NoticeRule.Kind.DAYTIME, at(11, 0)),
        )

        // 就算白天已響 2 次，使用者指定的時間照樣準時響，且標記為 scheduled（不吃白天額度）
        val daytime = WatchNotice.plan(listOf(scheduled), twoTold, emptySet(), NoticeRule.Moment(at(14, 0), zone))
        assertEquals(listOf("ws"), daytime.ring.map { it.watch.watchId })
        assertTrue(daytime.ring.single().scheduled)

        // 已響過一次（在 scheduled 帳本）→ 不再響
        val dedup = WatchNotice.plan(
            listOf(scheduled),
            twoTold,
            setOf(WatchNotice.scheduledKeyOf(scheduled)),
            NoticeRule.Moment(at(14, 5), zone),
        )
        assertTrue(dedup.ring.isEmpty())

        // 晚上 22:00 → 延到隔天早上 07:30
        val night = WatchNotice.plan(listOf(scheduled), emptyList(), emptySet(), NoticeRule.Moment(at(22, 0), zone))
        assertTrue(night.ring.isEmpty())
        assertEquals(at(7, 30, day.plusDays(1)), night.retryAtMs)

        // 凌晨 06:00 → 延到當天早上 07:30
        val early = WatchNotice.plan(listOf(scheduled), emptyList(), emptySet(), NoticeRule.Moment(at(6, 0), zone))
        assertTrue(early.ring.isEmpty())
        assertEquals(at(7, 30, day), early.retryAtMs)
    }

    @Test
    fun `只說日期沒說幾點的提醒併入早報通知，不額外響`() {
        val dateOnly = watch("wd", WatchKind.WATCH_KIND_AT_TIME, timeOfDay = "", triggeredAtMs = at(7, 30))
        val plan = WatchNotice.plan(listOf(dateOnly), emptyList(), emptySet(), NoticeRule.Moment(at(7, 30), zone))
        assertTrue(plan.ring.isEmpty())
        assertEquals(listOf("wd"), plan.morningItems.map { it.watchId })
    }

    @Test
    fun `行事曆差異偵測改時間與取消，且地點參加者備註絕不離開手機`() {
        val meetingWatch = watch(
            "wm",
            WatchKind.WATCH_KIND_MEETING_CHANGED,
            brandName = "小島餐飲",
            dealName = "POS 導入",
            state = WatchState.WATCH_STATE_ACTIVE,
        )
        val oldEvent = CalendarEvent(
            calendarId = "cal_1",
            eventId = "ev_1",
            instanceStartMs = at(14, 0),
            title = "小島餐飲 POS 導入會議",
            startMs = at(14, 0),
            endMs = at(15, 0),
            allDay = false,
            location = "秘密會議室 888 號",
            description = "內部底價 50 萬不可外洩",
            cancelled = false,
            declined = false,
            attendees = listOf(CalendarAttendee("secret@example.com", "王秘密", false)),
            recurring = false,
        )
        val movedEvent = oldEvent.copy(startMs = at(16, 0), endMs = at(17, 0))
        val moved = CalendarWatchDiff.detect(listOf(meetingWatch), listOf(oldEvent), listOf(movedEvent), at(10, 0), zone)
        assertEquals(1, moved.size)
        assertEquals("rescheduled", moved.single().changeKind)
        assertTrue(moved.single().changeSummary.contains("16:00"))
        assertFalse(moved.single().changeSummary.contains("秘密會議室"))
        assertFalse(moved.single().changeSummary.contains("50 萬"))
        assertFalse(moved.single().changeSummary.contains("王秘密"))
        assertFalse(moved.single().changeSummary.contains("secret@example.com"))

        val cancelledEvent = oldEvent.copy(cancelled = true)
        val cancelled = CalendarWatchDiff.detect(listOf(meetingWatch), listOf(oldEvent), listOf(cancelledEvent), at(10, 0), zone)
        assertEquals(1, cancelled.size)
        assertEquals("cancelled", cancelled.single().changeKind)
        assertTrue(cancelled.single().changeSummary.contains("已取消"))
    }
}
