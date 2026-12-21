package com.toptomcruise.missy.v2.data.armed
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.NextEventFormat
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
enum class ArmedBlocker { MICROPHONE, NOTIFICATIONS, CALENDAR, CALENDAR_SELECTION }
enum class ArmedUnrecordedReason { READ_FAILED, LATE, RESTRICTED }
data class ArmedRowUi(val occurrenceKey: String, val title: String, val meta: String, val checked: Boolean)
data class ArmedPageUi(val enabled: Boolean = false, val blocker: ArmedBlocker? = null,
    val attention: List<ArmedRowUi> = emptyList(), val willRecord: List<ArmedRowUi> = emptyList(), val others: List<ArmedRowUi> = emptyList())
object ArmedStopRules {
    const val STOP_AFTER_END_MS = 10 * 60 * 1000L; const val MAX_ARMED_MS = 3 * 60 * 60 * 1000L
    const val MANUAL_MS = 2 * 60 * 60 * 1000L; const val EXTEND_MS = 30 * 60 * 1000L
    fun autoStopAt(meetingEndMs: Long, nowMs: Long): Long = minOf(meetingEndMs + STOP_AFTER_END_MS, nowMs + MAX_ARMED_MS)
    fun extend(current: Long, startedAtMs: Long, armedAuto: Boolean): Long =
        if (armedAuto) minOf(current + EXTEND_MS, startedAtMs + MAX_ARMED_MS) else current + EXTEND_MS
}
interface ArmedCalendar { fun allowed(): Boolean; fun selectedCount(): Int; fun events(): List<CalendarEvent>; fun calendarName(calendarId: String): String; suspend fun rereadNow(): Boolean }
interface ArmedPermissions { fun microphone(): Boolean; fun notifications(): Boolean }
interface ArmedAlarms { fun scheduleAt(epochMs: Long); fun cancel() }
interface ArmedNotifier { fun skipped(occurrenceKey: String, title: String, startClock: String); fun unrecorded(occurrenceKey: String, title: String, startClock: String, reason: ArmedUnrecordedReason) }
interface ArmedService { fun armStandby(): Boolean; fun leaveStandby(); fun capturing(): Boolean; fun standbyActive(): Boolean; fun startRecorder(meetingKey: String, autoStopAtMs: Long): Boolean }
internal class ArmedStore(private val vault: Vault) {
    fun until(): Long? = vault.setting(KEY_UNTIL)?.toLongOrNull()
    fun setUntil(value: Long?) = if (value == null) vault.clearSetting(KEY_UNTIL) else vault.putSetting(KEY_UNTIL, value.toString())
    fun choices(date: LocalDate): Map<String, Boolean> {
        val root = vault.setting(KEY_CHOICES)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        if (root.optString("date") != date.toString()) return emptyMap()
        val map = root.optJSONObject("map") ?: return emptyMap()
        return map.keys().asSequence().associateWith { map.optBoolean(it, false) }
    }
    fun saveChoices(date: LocalDate, choices: Map<String, Boolean>) {
        val map = JSONObject(); choices.forEach { (k, v) -> map.put(k, v) }
        vault.putSetting(KEY_CHOICES, JSONObject().put("date", date.toString()).put("map", map).toString())
    }
    fun series(): Map<String, Boolean> {
        val root = vault.setting(KEY_SERIES)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        return root.keys().asSequence().associateWith { root.optBoolean(it, false) }
    }
    fun setSeries(key: String, checked: Boolean) {
        val map = JSONObject(); series().forEach { (k, v) -> map.put(k, v) }; map.put(key, checked)
        vault.putSetting(KEY_SERIES, map.toString())
    }
    fun attempted(date: LocalDate): Set<String> {
        val root = vault.setting(KEY_ATTEMPTED)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptySet()
        if (root.optString("date") != date.toString()) return emptySet()
        val arr = root.optJSONArray("keys") ?: return emptySet()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
    }
    fun addAttempted(date: LocalDate, key: String) {
        val keys = attempted(date).toMutableSet(); if (!keys.add(key)) return
        val arr = JSONArray(); keys.forEach(arr::put)
        vault.putSetting(KEY_ATTEMPTED, JSONObject().put("date", date.toString()).put("keys", arr).toString())
    }
    fun addStarted(date: LocalDate, events: List<CalendarEvent>, nowMs: Long) = events.filter { it.startMs <= nowMs }.forEach { addAttempted(date, it.storageString()) }
    companion object {
        const val KEY_UNTIL = "armed_until_v1"; const val KEY_CHOICES = "armed_choices_v1"
        const val KEY_SERIES = "armed_series_v1"; const val KEY_ATTEMPTED = "armed_attempted_v1"
    }
}
/** 待錄：只到今天 24:00；未判斷的行程放「要你看一下」不勾；每次自動開錄前先成功重讀；重複行程記住上次選擇。 */
internal class ArmedRecordingCoordinator(
    private val vault: Vault, private val clock: Clock, private val zone: () -> ZoneId, private val calendar: ArmedCalendar,
    private val permissions: ArmedPermissions, private val alarms: ArmedAlarms, private val notifier: ArmedNotifier, private val service: ArmedService,
) {
    private val store = ArmedStore(vault); private val lock = Any(); private val alarmMutex = Mutex()
    private val _revision = MutableStateFlow(0L); val revision: StateFlow<Long> = _revision.asStateFlow()
    private var pendingAuto: PendingAuto? = null
    private data class PendingAuto(val key: String, val title: String, val startClock: String)
    private fun bump() = synchronized(lock) { _revision.value = _revision.value + 1 }
    fun active(nowMs: Long): Boolean = synchronized(lock) { store.until()?.let { it > nowMs } == true }
    fun needsRestore(nowMs: Long): Boolean = synchronized(lock) { active(nowMs) && !service.standbyActive() }
    fun blockerNow(): ArmedBlocker? = when {
        !permissions.microphone() -> ArmedBlocker.MICROPHONE; !permissions.notifications() -> ArmedBlocker.NOTIFICATIONS
        !calendar.allowed() -> ArmedBlocker.CALENDAR; calendar.selectedCount() == 0 -> ArmedBlocker.CALENDAR_SELECTION; else -> null
    }
    fun refresh() = bump()
    fun page(nowMs: Long): ArmedPageUi = synchronized(lock) {
        val until = store.until()
        if (until == null || nowMs >= until) ArmedPageUi(blocker = blockerNow()) else {
            val date = localDate(nowMs); val choices = store.choices(date); val series = store.series()
            val rows = todayEvents(calendar.events(), nowMs).map { event ->
                val key = event.storageString(); val choice = choices[key] ?: seriesKey(event)?.let { series[it] }
                ArmedRowUi(key, event.title, meta(event), choice == true) to choice
            }
            ArmedPageUi(true, null, rows.filter { it.second == null }.map { it.first }, rows.filter { it.second == true }.map { it.first }, rows.filter { it.second == false }.map { it.first })
        }
    }
    fun hasUnstartedToday(nowMs: Long): Boolean = synchronized(lock) { todayEvents(calendar.events(), nowMs).isNotEmpty() }
    fun enable(nowMs: Long): Boolean = synchronized(lock) {
        val current = store.until()
        if (current != null && nowMs < current) true else {
            if (current != null) store.setUntil(null)
            if (blockerNow() != null) false else {
                store.setUntil(localDate(nowMs).plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli())
                store.addStarted(localDate(nowMs), calendar.events(), nowMs)
                if (!service.armStandby()) { store.setUntil(null); alarms.cancel(); service.leaveStandby(); false } else {
                    scheduleFromCurrent(nowMs, calendar.events()); bump(); true
                }
            }
        }
    }
    fun disable(nowMs: Long) = synchronized(lock) { store.setUntil(null); alarms.cancel(); service.leaveStandby(); pendingAuto = null; bump() }
    fun clearForAccountChange() = disable(clock.nowMs())
    fun toggle(occurrenceKey: String, checked: Boolean, nowMs: Long): String? = synchronized(lock) {
        val event = if (active(nowMs)) todayEvents(calendar.events(), nowMs).firstOrNull { it.storageString() == occurrenceKey } else null
        if (event == null) null else {
            val date = localDate(nowMs); val choices = store.choices(date).toMutableMap(); choices[occurrenceKey] = checked
            store.saveChoices(date, choices); seriesKey(event)?.let { store.setSeries(it, checked) }
            scheduleFromCurrent(nowMs, calendar.events()); bump(); event.title
        }
    }
    suspend fun onAlarm(nowMs: Long) {
        alarmMutex.withLock {
            val current = synchronized(lock) { store.until() }
            if (current == null) return@withLock
            if (nowMs >= current) {
                synchronized(lock) { store.setUntil(null); alarms.cancel(); service.leaveStandby(); pendingAuto = null; bump() }
                return@withLock
            }
            val oldEvents = synchronized(lock) { calendar.events() }
            if (!calendar.rereadNow()) {
                synchronized(lock) {
                    val date = localDate(nowMs); val choices = store.choices(date); val series = store.series(); val attempted = store.attempted(date)
                    for (event in dueEvents(oldEvents, nowMs, date, choices, series, attempted)) {
                        val key = event.storageString(); val late = nowMs >= event.startMs + GRACE_MS
                        store.addAttempted(date, key)
                        notifier.unrecorded(key, event.title, NextEventFormat.startClock(event.startMs, zone()), if (late) ArmedUnrecordedReason.LATE else ArmedUnrecordedReason.READ_FAILED)
                    }
                    scheduleFromCurrent(nowMs, oldEvents); bump()
                }
                return@withLock
            }
            synchronized(lock) {
                val date = localDate(nowMs); val choices = store.choices(date); val series = store.series(); val attempted = store.attempted(date)
                val freshEvents = calendar.events(); var recording = service.capturing(); var stopArmed = false
                for (event in dueEvents(freshEvents, nowMs, date, choices, series, attempted)) {
                    val key = event.storageString(); val clockLabel = NextEventFormat.startClock(event.startMs, zone())
                    when {
                        nowMs >= event.startMs + GRACE_MS -> { store.addAttempted(date, key); notifier.unrecorded(key, event.title, clockLabel, ArmedUnrecordedReason.LATE) }
                        recording -> { store.addAttempted(date, key); notifier.skipped(key, event.title, clockLabel) }
                        !permissions.microphone() -> {
                            store.addAttempted(date, key); store.setUntil(null); alarms.cancel(); service.leaveStandby()
                            notifier.unrecorded(key, event.title, clockLabel, ArmedUnrecordedReason.RESTRICTED); stopArmed = true
                        }
                        else -> {
                            store.addAttempted(date, key)
                            pendingAuto = PendingAuto(key, event.title, clockLabel)
                            val stopAt = ArmedStopRules.autoStopAt(event.endMs, nowMs)
                            if (service.startRecorder(key, stopAt)) recording = true else {
                                store.setUntil(null); alarms.cancel(); service.leaveStandby()
                                notifier.unrecorded(key, event.title, clockLabel, ArmedUnrecordedReason.RESTRICTED); pendingAuto = null; stopArmed = true
                            }
                        }
                    }
                    if (stopArmed) break
                }
                if (stopArmed) alarms.cancel() else scheduleFromCurrent(nowMs, freshEvents)
                bump()
            }
        }
    }
    suspend fun restore(nowMs: Long, startStandby: Boolean) {
        alarmMutex.withLock {
            val current = synchronized(lock) { store.until() }
            if (current == null) return@withLock
            if (nowMs >= current) {
                synchronized(lock) { store.setUntil(null); alarms.cancel(); service.leaveStandby(); bump() }
                return@withLock
            }
            val ok = calendar.rereadNow()
            synchronized(lock) {
                if (store.until()?.let { nowMs >= it } != false || !ok) { alarms.cancel(); bump() } else {
                    store.addStarted(localDate(nowMs), calendar.events(), nowMs)
                    if (startStandby && !service.armStandby()) { store.setUntil(null); alarms.cancel(); service.leaveStandby() }
                    else scheduleFromCurrent(nowMs, calendar.events())
                    bump()
                }
            }
        }
    }
    fun onServiceStartFailed(nowMs: Long) = synchronized(lock) {
        val pending = pendingAuto; pendingAuto = null
        if (store.until() == null) return@synchronized
        store.setUntil(null); alarms.cancel(); service.leaveStandby()
        if (pending != null) notifier.unrecorded(pending.key, pending.title, pending.startClock, ArmedUnrecordedReason.RESTRICTED)
        bump()
    }
    private fun dueEvents(events: List<CalendarEvent>, nowMs: Long, date: LocalDate, choices: Map<String, Boolean>, series: Map<String, Boolean>, attempted: Set<String>) =
        todayEvents(events, nowMs, includeStarted = true).filter { it.startMs <= nowMs && it.storageString() !in attempted && checked(it, choices, series) }.sortedBy { it.startMs }
    private fun scheduleFromCurrent(nowMs: Long, events: List<CalendarEvent>) {
        val until = store.until() ?: return
        if (nowMs >= until) { alarms.cancel(); return }
        val date = localDate(nowMs); val choices = store.choices(date); val series = store.series(); val attempted = store.attempted(date)
        val next = events.filter { !it.allDay && !it.cancelled && !it.declined && it.startMs > nowMs && localDateOf(it.startMs) == date && it.storageString() !in attempted && checked(it, choices, series) }.minOfOrNull { it.startMs }
        alarms.scheduleAt(minOf(next ?: until, until))
    }
    private fun checked(event: CalendarEvent, choices: Map<String, Boolean>, series: Map<String, Boolean>): Boolean =
        (choices[event.storageString()] ?: seriesKey(event)?.let { series[it] }) == true
    private fun seriesKey(event: CalendarEvent): String? = if (event.recurring) "${event.calendarId}|${event.eventId}" else null
    private fun todayEvents(events: List<CalendarEvent>, nowMs: Long, includeStarted: Boolean = false): List<CalendarEvent> {
        val date = localDate(nowMs)
        return events.filter { !it.allDay && !it.cancelled && !it.declined && localDateOf(it.startMs) == date
            && it.startMs >= date.atStartOfDay(zone()).toInstant().toEpochMilli() && (includeStarted || it.startMs > nowMs) }
            .sortedWith(compareBy({ it.startMs }, { it.title }, { it.eventId }))
    }
    private fun meta(event: CalendarEvent): String = "${NextEventFormat.timeLabel(event.startMs, event.endMs, zone())}\u00A0·\u00A0${calendar.calendarName(event.calendarId)}"
    private fun localDate(nowMs: Long): LocalDate = localDateOf(nowMs)
    private fun localDateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate()
    companion object { const val GRACE_MS = 2 * 60 * 1000L }
}
