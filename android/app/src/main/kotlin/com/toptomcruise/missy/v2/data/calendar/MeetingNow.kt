package com.toptomcruise.missy.v2.data.calendar

/**
 * 現在正在開的會到幾點（票 #432：開會中不打擾）。全天、取消、婉拒的不算；重疊的取最晚結束。
 * 行事曆讀不到回 null：當成沒在開會。
 */
fun meetingEndsAt(source: CalendarSource, calendarIds: Set<String>, nowMs: Long): Long? = runCatching {
    source.events(calendarIds, nowMs, nowMs + 1)
        .filter { !it.allDay && !it.cancelled && !it.declined && it.startMs <= nowMs && it.endMs > nowMs }
        .maxOfOrNull { it.endMs }
}.getOrNull()
