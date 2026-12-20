package com.toptomcruise.missy.v2.data.calendar

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 票 #186 第一半：「下一場」選取純函式。
 * 只從 CalendarEvent 的現有欄位判斷，不碰 Android、資料庫或 UI。
 */
class NextEventRulesTest {
    private val taipei = ZoneId.of("Asia/Taipei")

    private fun at(local: String): Long = Instant.parse(local).toEpochMilli()

    private fun event(
        id: String,
        title: String,
        start: Long,
        end: Long,
        calendarId: String = "work",
        instanceStartMs: Long = 0,
        allDay: Boolean = false,
        cancelled: Boolean = false,
        declined: Boolean = false,
    ) = CalendarEvent(
        calendarId = calendarId,
        eventId = id,
        instanceStartMs = instanceStartMs,
        title = title,
        startMs = start,
        endMs = end,
        allDay = allDay,
        cancelled = cancelled,
        declined = declined,
    )

    @Test
    fun picksEarliestUpcomingTimedEventToday() {
        // 2026-12-18 13:35 Asia/Taipei
        val now = at("2026-12-18T05:35:00Z")
        val result = NextEventRules.select(
            listOf(
                event("later", "泓宇科技・季度回顧", at("2026-12-18T08:30:00Z"), at("2026-12-18T09:30:00Z")),
                event("next", "晴禾選品・五店擴點討論", at("2026-12-18T06:00:00Z"), at("2026-12-18T07:00:00Z")),
                event("tomorrow", "明天的會", at("2026-12-19T02:00:00Z"), at("2026-12-19T03:00:00Z")),
            ),
            now,
            taipei,
        )
        assertEquals("next", result?.eventId)
    }

    @Test
    fun inProgressCountsAndEndingNowDoesNot() {
        // 14:30：14:00–15:00 進行中；14:00–14:30 剛好結束不算。
        val now = at("2026-12-18T06:30:00Z")
        val inProgress = event("ongoing", "進行中", at("2026-12-18T06:00:00Z"), at("2026-12-18T07:00:00Z"))
        val ended = event("ended", "剛結束", at("2026-12-18T05:00:00Z"), now)
        assertEquals("ongoing", NextEventRules.select(listOf(ended, inProgress), now, taipei)?.eventId)

        // 到點那一刻：現在開始的算「現在」，不是已結束。
        val startingNow = event("now", "現在開始", now, at("2026-12-18T07:00:00Z"))
        assertEquals("now", NextEventRules.select(listOf(startingNow), now, taipei)?.eventId)
    }

    @Test
    fun allDayEventsAreExcludedEvenWhenEarlier() {
        val now = at("2026-12-18T05:35:00Z")
        val allDay = event(
            "all_day",
            "全天活動",
            at("2026-12-17T16:00:00Z"), // 台北 12/18 00:00
            at("2026-12-18T16:00:00Z"),
            allDay = true,
        )
        val timed = event("timed", "定時行程", at("2026-12-18T06:00:00Z"), at("2026-12-18T07:00:00Z"))
        assertEquals("timed", NextEventRules.select(listOf(allDay, timed), now, taipei)?.eventId)
        assertEquals(null, NextEventRules.select(listOf(allDay), now, taipei))
    }

    @Test
    fun sameStartUsesFixedOrderRegardlessOfInputOrder() {
        val now = at("2026-12-18T05:35:00Z")
        val start = at("2026-12-18T06:00:00Z")
        val end = at("2026-12-18T07:00:00Z")
        val b = event("ev_b", "B 會議", start, end)
        val a = event("ev_a", "A 會議", start, end)
        val c = event("ev_c", "A 會議", start, end, calendarId = "personal")
        val expected = "ev_c" // 先同標題，再按 calendarId（personal < work）、eventId 固定排序
        assertEquals(expected, NextEventRules.select(listOf(b, c, a), now, taipei)?.eventId)
        assertEquals(expected, NextEventRules.select(listOf(a, b, c), now, taipei)?.eventId)
        assertEquals(expected, NextEventRules.select(listOf(c, b, a), now, taipei)?.eventId)
    }

    @Test
    fun crossMidnightEventStartedTodayCountsButYesterdayContinuationDoesNot() {
        val lateToday = at("2026-12-18T15:30:00Z") // 台北 23:30
        val cross = event("cross", "夜間盤點", at("2026-12-18T15:00:00Z"), at("2026-12-18T17:00:00Z"))
        assertEquals("cross", NextEventRules.select(listOf(cross), lateToday, taipei)?.eventId)

        // 過了午夜：同一場是昨天開始的續段，不算今天下一場。
        val afterMidnight = at("2026-12-18T16:30:00Z") // 台北 12/19 00:30
        assertEquals(null, NextEventRules.select(listOf(cross), afterMidnight, taipei))

        // 真正的昨天延續到今天也不列入今天；今天稍後的新行程才是下一場。
        val newDay = event("new_day", "今天早上", at("2026-12-19T01:00:00Z"), at("2026-12-19T02:00:00Z"))
        assertEquals("new_day", NextEventRules.select(listOf(cross, newDay), afterMidnight, taipei)?.eventId)
    }

    @Test
    fun cancelledAndDeclinedEventsAreExcluded() {
        val now = at("2026-12-18T05:35:00Z")
        val start = at("2026-12-18T06:00:00Z")
        val end = at("2026-12-18T07:00:00Z")
        val cancelled = event("cancelled", "取消的", start, end, cancelled = true)
        val declined = event("declined", "婉拒的", start, end, declined = true)
        val ok = event("ok", "照常", start + 30 * 60_000, end + 30 * 60_000)
        assertEquals("ok", NextEventRules.select(listOf(cancelled, declined, ok), now, taipei)?.eventId)
        assertEquals(null, NextEventRules.select(listOf(cancelled, declined), now, taipei))
    }

    @Test
    fun sameOccurrenceChangedTimeIsUpdatedButAnotherEventIsNot() {
        val start = at("2026-12-18T06:00:00Z")
        val end = at("2026-12-18T07:00:00Z")
        val a = event("a", "甲", start, end)
        val movedA = event("a", "甲", start + 90 * 60_000, end + 90 * 60_000)
        val b = event("b", "乙", start + 3_600_000, end + 3_600_000)
        val c = event("c", "丙", start + 2 * 3_600_000, end + 2 * 3_600_000)
        val retitled = event("a", "甲（改名）", start, end)

        assertTrue(NextEventRules.isUpdated(a, movedA))
        assertFalse(NextEventRules.isUpdated(a, a))
        // 換成另一個行程：不算已更新，即使它也是同時間被搬過。
        assertFalse(NextEventRules.isUpdated(a, b))
        assertFalse(NextEventRules.isUpdated(a, c))
        // 只有標題變、時間沒變：不算已更新。
        assertFalse(NextEventRules.isUpdated(a, retitled))
        assertFalse(NextEventRules.isUpdated(null, a))
        assertFalse(NextEventRules.isUpdated(a, null))
    }

    @Test
    fun recurringInstanceUsesInstanceStartInIdentity() {
        val now = at("2026-12-18T05:35:00Z")
        val first = event(
            "series",
            "每週例會",
            at("2026-12-18T06:00:00Z"),
            at("2026-12-18T07:00:00Z"),
            instanceStartMs = at("2026-12-18T06:00:00Z"),
        )
        val second = event(
            "series",
            "每週例會",
            at("2026-12-18T06:30:00Z"),
            at("2026-12-18T07:30:00Z"),
            instanceStartMs = at("2026-12-18T06:00:00Z"),
        )
        val other = event(
            "series",
            "每週例會",
            at("2026-12-18T06:10:00Z"),
            at("2026-12-18T07:10:00Z"),
            instanceStartMs = at("2026-12-18T06:10:00Z"),
        )
        assertTrue("同一重複實例改時間算同一場", NextEventRules.isUpdated(first, second))
        assertFalse("不同重複實例不算同一場", NextEventRules.isUpdated(first, other))
        assertEquals(
            at("2026-12-18T06:00:00Z"),
            NextEventRules.select(listOf(other, first), now, taipei)?.instanceStartMs,
        )
    }
}
