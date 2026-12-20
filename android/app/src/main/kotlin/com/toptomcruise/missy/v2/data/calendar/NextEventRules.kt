package com.toptomcruise.missy.v2.data.calendar

import java.time.Instant
import java.time.ZoneId

/** 跨重讀穩定的行程識別：(行事曆, 事件, 實例起點)。改時間但還是同一場時不變。 */
data class OccurrenceKey(
    val calendarId: String,
    val eventId: String,
    val instanceStartMs: Long,
)

fun CalendarEvent.occurrenceKey(): OccurrenceKey = OccurrenceKey(calendarId, eventId, instanceStartMs)

/** 固定字串存進 recording_session.meeting_id：同一場改時間或改名都還是同一個識別。 */
fun OccurrenceKey.storageString(): String = "$calendarId|$eventId|$instanceStartMs"

fun CalendarEvent.storageString(): String = occurrenceKey().storageString()

/**
 * 票 #186：「今天下一場」的唯一定義（純函式）。
 * - 今天＝手機時區的當地日期；行程的開始時間必須落在今天（昨天跨午夜的續段不算）。
 * - 非全天、未取消、未婉拒、尚未結束（end > now）；進行中的算。
 * - 開始時間最早的一個；同時開始用固定順序決定，不依 provider 回傳順序跳動。
 */
object NextEventRules {
    private val order = compareBy<CalendarEvent>(
        { it.startMs },
        { it.title },
        { it.calendarId },
        { it.eventId },
        { it.instanceStartMs },
        { it.endMs },
    )

    fun select(events: List<CalendarEvent>, nowMs: Long, zone: ZoneId): CalendarEvent? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val dayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val nextDayStart = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return events.asSequence()
            .filter { !it.allDay && !it.cancelled && !it.declined }
            .filter { it.startMs >= dayStart && it.startMs < nextDayStart }
            .filter { it.endMs > nowMs }
            .minWithOrNull(order)
    }

    /** 同一場（同識別）的下一場改了時間才算「已更新」；換成另一場或只是改名不算。 */
    fun isUpdated(previousNext: CalendarEvent?, currentNext: CalendarEvent?): Boolean {
        if (previousNext == null || currentNext == null) return false
        if (previousNext.occurrenceKey() != currentNext.occurrenceKey()) return false
        return previousNext.startMs != currentNext.startMs || previousNext.endMs != currentNext.endMs
    }
}
