package com.toptomcruise.missy.v2.data.calendar

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.io.IOException

/** 票 #432：開會中不打擾；行事曆讀不到當成沒在開會。 */
class MeetingNowTest {
    private val now = 1_000_000L

    private fun event(id: String, start: Long, end: Long, allDay: Boolean = false, cancelled: Boolean = false, declined: Boolean = false) =
        CalendarEvent("cal", id, 0, id, start, end, allDay, cancelled = cancelled, declined = declined)

    private class Source(private val events: () -> List<CalendarEvent>) : CalendarSource {
        override fun calendars(): List<DeviceCalendar> = emptyList()

        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> = events()
    }

    private fun endsAt(vararg events: CalendarEvent) = meetingEndsAt(Source { events.toList() }, setOf("cal"), now)

    @Test
    fun `正在開的會回它結束的時刻，重疊的取最晚`() {
        assertEquals(now + 50, endsAt(event("a", now - 10, now + 10), event("b", now, now + 50)))
    }

    @Test
    fun `還沒開始、剛結束、全天、取消、婉拒的不算`() {
        assertNull(
            endsAt(
                event("later", now + 1, now + 100),
                event("over", now - 100, now),
                event("allDay", now - 100, now + 100, allDay = true),
                event("cancelled", now - 100, now + 100, cancelled = true),
                event("declined", now - 100, now + 100, declined = true),
            ),
        )
    }

    @Test
    fun `行事曆讀不到當成沒在開會`() {
        assertNull(meetingEndsAt(Source { throw IOException("讀不到") }, setOf("cal"), now))
        assertNull(meetingEndsAt(Source { throw SecurityException("沒權限") }, setOf("cal"), now))
    }
}
