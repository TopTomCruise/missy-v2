package com.toptomcruise.missy.v2.data.armed
import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.NextEventFormat
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import kotlinx.coroutines.withTimeoutOrNull
import org.json.*
enum class ArmedBlocker { MICROPHONE, NOTIFICATIONS, CALENDAR, CALENDAR_SELECTION }; enum class ArmedUnrecordedReason { READ_FAILED, LATE, RESTRICTED }
enum class ArmedEventVerdict { BUSINESS, NOT_BUSINESS, UNCERTAIN }
data class ArmedJudgeEvent(val occurrenceKey: String, val title: String, val startMs: Long, val endMs: Long)
data class ArmedJudgeExample(val title: String, val record: Boolean)
data class ArmedJudgeResult(val occurrenceKey: String, val verdict: ArmedEventVerdict)
interface ArmedEventJudge { suspend fun judge(events: List<ArmedJudgeEvent>, examples: List<ArmedJudgeExample>): List<ArmedJudgeResult>? }
data class ArmedRowUi(val occurrenceKey: String, val title: String, val meta: String, val checked: Boolean)
data class ArmedWarningUi(val startClock: String, val reason: ArmedUnrecordedReason)
data class ArmedPageUi(val enabled: Boolean = false, val blocker: ArmedBlocker? = null, val attention: List<ArmedRowUi> = emptyList(), val willRecord: List<ArmedRowUi> = emptyList(), val others: List<ArmedRowUi> = emptyList(), val warning: ArmedWarningUi? = null, val judging: Boolean = false, val modelOffline: Boolean = false)
object ArmedStopRules {
    const val STOP_AFTER_END_MS = 10 * 60 * 1000L; const val MAX_ARMED_MS = 3 * 60 * 60 * 1000L; const val MANUAL_MS = 2 * 60 * 60 * 1000L; const val EXTEND_MS = 30 * 60 * 1000L
    fun autoStopAt(meetingEndMs: Long, nowMs: Long): Long = minOf(meetingEndMs + STOP_AFTER_END_MS, nowMs + MAX_ARMED_MS); fun extend(current: Long, startedAtMs: Long, armedAuto: Boolean): Long = if (armedAuto) minOf(current + EXTEND_MS, startedAtMs + MAX_ARMED_MS) else current + EXTEND_MS
}
interface ArmedCalendar { fun allowed(): Boolean; fun selectedCount(): Int; fun events(): List<CalendarEvent>; fun calendarName(calendarId: String): String; suspend fun rereadNow(): Boolean }
interface ArmedPermissions { fun microphone(): Boolean; fun notifications(): Boolean }
interface ArmedAlarms { fun scheduleAt(epochMs: Long); fun cancel() }
interface ArmedNotifier { fun skipped(occurrenceKey: String, title: String, startClock: String); fun unrecorded(occurrenceKey: String, title: String, startClock: String, reason: ArmedUnrecordedReason) }
interface ArmedService { fun armStandby(): Boolean; fun leaveStandby(); fun capturing(): Boolean; fun standbyActive(): Boolean; fun startRecorder(meetingKey: String, autoStopAtMs: Long): Boolean }
internal class ArmedStore(private val vault: Vault) {
    fun until(): Long? = vault.setting(KEY_UNTIL)?.toLongOrNull()
    fun setUntil(value: Long?) = if (value == null) vault.clearSetting(KEY_UNTIL) else vault.putSetting(KEY_UNTIL, value.toString())
    fun day(): String? = vault.setting(KEY_DAY)
    fun setDay(value: String?) = if (value == null) vault.clearSetting(KEY_DAY) else vault.putSetting(KEY_DAY, value)
    fun clearActive() { vault.clearSetting(KEY_UNTIL); vault.clearSetting(KEY_DAY) }
    fun judgedDay(): String? = vault.setting(KEY_JUDGED_DAY)
    fun setJudgedDay(date: LocalDate) = vault.putSetting(KEY_JUDGED_DAY, date.toString())
    fun choices(date: LocalDate): Map<String, Boolean> {
        val root = vault.setting(KEY_CHOICES)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        val map = if (root.optString("date") == date.toString()) root.optJSONObject("map") else null
        return map?.keys()?.asSequence()?.associateWith { map.optBoolean(it, false) } ?: emptyMap()
    }
    fun saveChoices(date: LocalDate, choices: Map<String, Boolean>) {
        val map = JSONObject(); choices.forEach { (k, v) -> map.put(k, v) }; vault.putSetting(KEY_CHOICES, JSONObject().put("date", date.toString()).put("map", map).toString())
    }
    fun series(): Map<String, Boolean> { val root = vault.setting(KEY_SERIES)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap(); return root.keys().asSequence().associateWith { root.optBoolean(it, false) } }
    fun setSeries(key: String, checked: Boolean) { val map = series() + (key to checked); saveSeries(map) }
    fun saveSeries(values: Map<String, Boolean>) { val map = JSONObject(); values.forEach { (k, v) -> map.put(k, v) }; vault.putSetting(KEY_SERIES, map.toString()) }
    /** 只存使用者自己最近改過的選擇：標題、錄或不錄、時間；最新的在前，最多 20 筆。 */
    fun examples(): List<ArmedJudgeExample> = exampleRecords().map { ArmedJudgeExample(it.title, it.record) }
    data class ExampleRecord(val title: String, val record: Boolean, val atMs: Long)
    fun exampleRecords(): List<ExampleRecord> {
        val arr = vault.setting(KEY_EXAMPLES)?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val item = arr.optJSONObject(i) ?: return@mapNotNull null
            if (!item.has("title") || !item.has("record") || !item.has("atMs")) return@mapNotNull null
            ExampleRecord(item.optString("title"), item.optBoolean("record", false), item.optLong("atMs", 0L))
        }.take(MAX_EXAMPLES)
    }
    fun addExample(title: String, record: Boolean, atMs: Long) {
        val arr = JSONArray(); arr.put(JSONObject().put("title", title).put("record", record).put("atMs", atMs))
        exampleRecords().take(MAX_EXAMPLES - 1).forEach { old ->
            arr.put(JSONObject().put("title", old.title).put("record", old.record).put("atMs", old.atMs))
        }
        vault.putSetting(KEY_EXAMPLES, arr.toString())
    }
    fun attempted(date: LocalDate): Set<String> {
        val root = vault.setting(KEY_ATTEMPTED)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptySet()
        val arr = if (root.optString("date") == date.toString()) root.optJSONArray("keys") else null
        return arr?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet() } ?: emptySet()
    }
    fun addAttempted(date: LocalDate, key: String) {
        val keys = attempted(date).toMutableSet(); if (!keys.add(key)) return; val arr = JSONArray(); keys.forEach(arr::put)
        vault.putSetting(KEY_ATTEMPTED, JSONObject().put("date", date.toString()).put("keys", arr).toString())
    }
    fun addStarted(date: LocalDate, events: List<CalendarEvent>, nowMs: Long) = events.filter { it.startMs <= nowMs }.forEach { addAttempted(date, it.storageString()) }
    fun warning(): ArmedWarningUi? {
        val root = vault.setting(KEY_WARNING)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val clock = root.optString("clock").takeIf(String::isNotBlank) ?: return null; val reason = runCatching { ArmedUnrecordedReason.valueOf(root.optString("reason")) }.getOrNull() ?: return null
        return ArmedWarningUi(clock, reason)
    }
    fun setWarning(w: ArmedWarningUi) = vault.putSetting(KEY_WARNING, JSONObject().put("clock", w.startClock).put("reason", w.reason.name).toString())
    fun clearWarning() = vault.clearSetting(KEY_WARNING)
    companion object {
        const val KEY_UNTIL = "armed_until_v1"; const val KEY_DAY = "armed_day_v1"; const val KEY_CHOICES = "armed_choices_v1"; const val KEY_SERIES = "armed_series_v1"; const val KEY_ATTEMPTED = "armed_attempted_v1"; const val KEY_WARNING = "armed_warning_v1"
        const val KEY_EXAMPLES = "armed_examples_v1"; const val KEY_JUDGED_DAY = "armed_judged_day_v1"; const val MAX_EXAMPLES = 20; const val MAX_EVENTS = 30
    }
}
/**
 * 待錄：只到今天 24:00；重複行程照上次；單次行程與重複行程的選擇存本帳號 Vault。
 * 啟用時（權限齊、今天尚未判斷過）先把要判斷的行程送雲端模型，判斷中不先顯示結果；
 * 模型回業務打勾、不是收其他、不確定放要你看一下；連不上時重複行程照上次，其他全不勾。
 * 判斷結果只套用到送出時的那批，行程期間被改或刪就跳過；使用者改的選擇永遠優先。
 */
internal class ArmedRecordingCoordinator(
    private val vault: Vault, private val clock: Clock, private val zone: () -> ZoneId, private val calendar: ArmedCalendar,
    private val permissions: ArmedPermissions, private val alarms: ArmedAlarms, private val notifier: ArmedNotifier, private val service: ArmedService,
    private val judge: ArmedEventJudge? = null, private val judgementTimeoutMs: Long = JUDGEMENT_TIMEOUT_MS,
) {
    private val store = ArmedStore(vault); private val lock = Any(); private val alarmMutex = Mutex(); private val judgementMutex = Mutex()
    private val _revision = MutableStateFlow(0L); val revision: StateFlow<Long> = _revision.asStateFlow()
    private var pendingAuto: PendingAuto? = null; private var planned: List<CalendarEvent> = emptyList()
    private var judging = false; private var modelOffline = false
    private var pendingEvents: List<ArmedJudgeEvent> = emptyList(); private var pendingExamples: List<ArmedJudgeExample> = emptyList()
    private var pendingDate: LocalDate? = null; private var judgementToken = 0L
    private data class PendingAuto(val key: String, val title: String, val startClock: String); private fun bump() = synchronized(lock) { _revision.bumpRevision() }
    private fun activeLocked(nowMs: Long): Boolean = store.until()?.let { it > nowMs && store.day() == localDate(nowMs).toString() } == true
    fun active(nowMs: Long): Boolean = synchronized(lock) { activeLocked(nowMs) }; fun needsRestore(nowMs: Long): Boolean = synchronized(lock) { activeLocked(nowMs) && !service.standbyActive() }
    fun judgingNow(): Boolean = synchronized(lock) { judging && judge != null }
    fun blockerNow(): ArmedBlocker? = when {
        !permissions.microphone() -> ArmedBlocker.MICROPHONE; !permissions.notifications() -> ArmedBlocker.NOTIFICATIONS
        !calendar.allowed() -> ArmedBlocker.CALENDAR; calendar.selectedCount() == 0 -> ArmedBlocker.CALENDAR_SELECTION; else -> null
    }
    fun refresh() = bump()
    fun page(nowMs: Long): ArmedPageUi = synchronized(lock) {
        val enabled = activeLocked(nowMs); val blocker = blockerNow(); val warning = store.warning()
        if (!enabled || blocker != null) ArmedPageUi(enabled = false, blocker = blocker, warning = warning) else if (judging) {
            ArmedPageUi(enabled = true, warning = warning, judging = true)
        } else {
            val date = localDate(nowMs); val choices = store.choices(date); val series = store.series()
            val rows = todayEvents(calendar.events(), nowMs).map { event ->
                val key = event.storageString(); val choice = choices[key] ?: seriesKey(event)?.let { series[it] }; ArmedRowUi(key, event.title, meta(event), choice == true) to choice
            }
            ArmedPageUi(enabled = true, attention = rows.filter { it.second == null }.map { it.first }, willRecord = rows.filter { it.second == true }.map { it.first }, others = rows.filter { it.second == false }.map { it.first }, warning = warning, modelOffline = modelOffline)
        }
    }
    fun hasUnstartedToday(nowMs: Long): Boolean = synchronized(lock) { todayEvents(calendar.events(), nowMs).isNotEmpty() }
    fun enable(nowMs: Long): Boolean = synchronized(lock) {
        if (activeLocked(nowMs)) blockerNow() == null else {
            if (store.until() != null) store.clearActive()
            if (blockerNow() != null) false else {
                val date = localDate(nowMs); store.setUntil(date.plusDays(1).atStartOfDay(zone()).toInstant().toEpochMilli()); store.setDay(date.toString()); store.clearWarning(); store.addStarted(date, calendar.events(), nowMs)
                modelOffline = false
                if (!service.armStandby()) { clearLocked(); alarms.cancel(); service.leaveStandby(); false } else { beginJudgementLocked(nowMs, date); scheduleFromCurrent(nowMs, calendar.events()); bump(); true }
            }
        }
    }
    /** 只送今天尚未開始、未排除、且沒有選擇的行程（已有選擇的重複行程直接照上次）；上限 30。 */
    private fun beginJudgementLocked(nowMs: Long, date: LocalDate) {
        invalidateJudgementLocked()
        if (judge == null || store.judgedDay() == date.toString()) return
        val choices = store.choices(date); val series = store.series()
        val events = todayEvents(calendar.events(), nowMs).filter { event ->
            val key = event.storageString(); event.title.isNotBlank() && !choices.containsKey(key) && seriesKey(event)?.let { series.containsKey(it) } != true
        }.take(ArmedStore.MAX_EVENTS)
        if (events.isEmpty()) return
        pendingEvents = events.map { ArmedJudgeEvent(it.storageString(), it.title, it.startMs, it.endMs) }
        pendingExamples = store.examples().filter { it.title.isNotBlank() }.take(ArmedStore.MAX_EXAMPLES)
        pendingDate = date; judging = true; modelOffline = false; judgementToken++
    }
    private fun invalidateJudgementLocked() { judging = false; pendingEvents = emptyList(); pendingExamples = emptyList(); pendingDate = null; judgementToken++ }
    /**
     * 執行目前批次的一次判斷。Mutex 保證同一時間只有一個模型請求在途；回來時 token 或帳號狀態
     * 已變（停用、換帳號、跨午夜、重新啟用）就丟掉結果。成功結果先重讀行事曆再套用，
     * 只寫回仍在且與送出時相同的行程；已有使用者選擇的一律不覆蓋。
     */
    suspend fun runJudgement() {
        val client = judge ?: return
        judgementMutex.withLock {
            val now = clock.nowMs()
            val request = synchronized(lock) {
                if (!judging || pendingEvents.isEmpty() || pendingDate == null) return
                if (!activeLocked(now) || blockerNow() != null || localDate(now) != pendingDate) { invalidateJudgementLocked(); bump(); return }
                val choices = store.choices(pendingDate!!); val series = store.series()
                val current = todayEvents(calendar.events(), now).associateBy { it.storageString() }
                val valid = pendingEvents.filter { sent ->
                    val event = current[sent.occurrenceKey] ?: return@filter false
                    event.title == sent.title && event.startMs == sent.startMs && event.endMs == sent.endMs &&
                        !choices.containsKey(sent.occurrenceKey) && seriesKey(event)?.let { series.containsKey(it) } != true
                }
                if (valid.isEmpty()) { judging = false; pendingEvents = emptyList(); pendingExamples = emptyList(); pendingDate = null; bump(); return }
                pendingEvents = valid
                JudgementRequest(judgementToken, pendingDate!!, valid, pendingExamples)
            }
            val outcome = try { withTimeoutOrNull(judgementTimeoutMs) { client.judge(request.events, request.examples) } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            val stillCurrent = synchronized(lock) { judging && judgementToken == request.token }
            if (!stillCurrent) return
            if (outcome == null) {
                synchronized(lock) {
                    if (judging && judgementToken == request.token) {
                        judging = false; modelOffline = true; pendingEvents = emptyList(); pendingExamples = emptyList(); pendingDate = null
                        val now = clock.nowMs(); if (activeLocked(now)) scheduleFromCurrent(now, calendar.events())
                        bump()
                    }
                }
                return
            }
            val freshOk = calendar.rereadNow()
            val freshNow = clock.nowMs()
            synchronized(lock) {
                if (!judging || judgementToken != request.token) return
                if (!activeLocked(freshNow)) { if (store.until() != null) clearLocked(); bump(); return }
                if (localDate(freshNow) != request.date) { invalidateJudgementLocked(); bump(); return }
                if (!freshOk) {
                    judging = false; modelOffline = true; pendingEvents = emptyList(); pendingExamples = emptyList(); pendingDate = null
                    scheduleFromCurrent(freshNow, calendar.events()); bump(); return
                }
                val results = outcome.associate { it.occurrenceKey to it.verdict }
                val freshEvents = todayEvents(calendar.events(), freshNow).associateBy { it.storageString() }
                try {
                    vault.transactionResult {
                        val choices = store.choices(request.date).toMutableMap(); val series = store.series(); var changed = false
                        for (sent in request.events) {
                            val current = freshEvents[sent.occurrenceKey] ?: continue
                            if (current.title != sent.title || current.startMs != sent.startMs || current.endMs != sent.endMs) continue
                            val key = current.storageString(); val sKey = seriesKey(current)
                            if (choices.containsKey(key) || (sKey != null && series.containsKey(sKey))) continue
                            when (results[sent.occurrenceKey] ?: ArmedEventVerdict.UNCERTAIN) {
                                ArmedEventVerdict.BUSINESS -> { choices[key] = true; changed = true }
                                ArmedEventVerdict.NOT_BUSINESS -> { choices[key] = false; changed = true }
                                ArmedEventVerdict.UNCERTAIN -> Unit
                            }
                        }
                        if (changed) store.saveChoices(request.date, choices)
                        store.setJudgedDay(request.date)
                    }
                } catch (_: Exception) {
                    judging = false; pendingEvents = emptyList(); pendingExamples = emptyList(); pendingDate = null
                    scheduleFromCurrent(freshNow, calendar.events()); bump(); return
                }
                judging = false; modelOffline = false; pendingEvents = emptyList(); pendingExamples = emptyList(); pendingDate = null
                scheduleFromCurrent(freshNow, calendar.events()); bump()
            }
        }
    }
    private data class JudgementRequest(val token: Long, val date: LocalDate, val events: List<ArmedJudgeEvent>, val examples: List<ArmedJudgeExample>)
    fun disable(nowMs: Long) = synchronized(lock) { store.clearActive(); store.clearWarning(); alarms.cancel(); service.leaveStandby(); pendingAuto = null; invalidateJudgementLocked(); modelOffline = false; bump() }; fun clearForAccountChange() = disable(clock.nowMs())
    fun toggle(occurrenceKey: String, checked: Boolean, nowMs: Long): String? = synchronized(lock) {
        val event = if (activeLocked(nowMs)) todayEvents(calendar.events(), nowMs).firstOrNull { it.storageString() == occurrenceKey } else null
        if (event == null) null else {
            vault.transaction {
                val date = localDate(nowMs); val choices = store.choices(date).toMutableMap(); choices[occurrenceKey] = checked
                store.saveChoices(date, choices); seriesKey(event)?.let { store.setSeries(it, checked) }
                if (event.title.isNotBlank()) store.addExample(event.title, checked, nowMs)
            }
            scheduleFromCurrent(nowMs, calendar.events()); bump(); event.title
        }
    }
    fun reschedule(nowMs: Long) = synchronized(lock) {
        if (activeLocked(nowMs) && blockerNow() == null) { scheduleFromCurrent(nowMs, calendar.events()); bump() }
        else { if (store.until() != null) alarms.cancel(); if (judging) { invalidateJudgementLocked(); bump() } }
    }
    fun canAutoStart(meetingKey: String, nowMs: Long): Boolean = synchronized(lock) {
        if (meetingKey.isBlank() || !activeLocked(nowMs) || blockerNow() != null) return@synchronized false
        val event = calendar.events().firstOrNull { it.storageString() == meetingKey } ?: planned.firstOrNull { it.storageString() == meetingKey } ?: return@synchronized false
        val date = localDate(nowMs); val choices = store.choices(date); val series = store.series(); !event.allDay && !event.cancelled && !event.declined && checked(event, choices, series) && nowMs >= event.startMs && nowMs < event.startMs + GRACE_MS
    }
    fun onAutoRejected(meetingKey: String, nowMs: Long) = synchronized(lock) {
        val pending = pendingAuto?.takeIf { it.key == meetingKey }; pendingAuto = null; val event = calendar.events().firstOrNull { it.storageString() == meetingKey } ?: planned.firstOrNull { it.storageString() == meetingKey }
        val title = pending?.title ?: event?.title.orEmpty(); val label = pending?.startClock ?: event?.let { NextEventFormat.startClock(it.startMs, zone()) }.orEmpty(); if (store.until() != null) clearLocked(); unrecorded(meetingKey, title, label, ArmedUnrecordedReason.RESTRICTED); bump()
    }
    private fun clearLocked() { store.clearActive(); alarms.cancel(); service.leaveStandby(); pendingAuto = null; invalidateJudgementLocked(); modelOffline = false }
    private fun unrecorded(key: String, title: String, label: String, reason: ArmedUnrecordedReason) { notifier.unrecorded(key, title, label, reason); store.setWarning(ArmedWarningUi(label, reason)) }
    suspend fun onAlarm(nowMs: Long) {
        alarmMutex.withLock {
            val proceed = synchronized(lock) {
                val current = store.until(); if (current != null && nowMs < current && activeLocked(nowMs)) true else { if (current != null) { clearLocked(); bump() }; false }
            }
            if (!proceed) return@withLock
            val known = synchronized(lock) { calendar.events().ifEmpty { planned } }
            val ok = calendar.rereadNow(); val freshNow = clock.nowMs()
            synchronized(lock) {
                if (!activeLocked(freshNow)) { clearLocked(); bump(); return@synchronized }
                val date = localDate(freshNow); val choices = store.choices(date); val series = store.series(); val attempted = store.attempted(date)
                if (!ok) {
                    for (event in dueEvents(known, freshNow, date, choices, series, attempted)) {
                        val key = event.storageString(); val late = freshNow >= event.startMs + GRACE_MS
                        store.addAttempted(date, key); unrecorded(key, event.title, NextEventFormat.startClock(event.startMs, zone()), if (late) ArmedUnrecordedReason.LATE else ArmedUnrecordedReason.READ_FAILED)
                    }
                    scheduleFromCurrent(freshNow, known); bump(); return@synchronized
                }
                val freshEvents = calendar.events(); var recording = service.capturing(); var stopArmed = false
                for (event in dueEvents(freshEvents, freshNow, date, choices, series, attempted)) {
                    val key = event.storageString(); val label = NextEventFormat.startClock(event.startMs, zone())
                    when {
                        freshNow >= event.startMs + GRACE_MS -> { store.addAttempted(date, key); unrecorded(key, event.title, label, ArmedUnrecordedReason.LATE) }
                        recording -> { store.addAttempted(date, key); notifier.skipped(key, event.title, label) }
                        blockerNow() != null -> { store.addAttempted(date, key); clearLocked(); unrecorded(key, event.title, label, ArmedUnrecordedReason.RESTRICTED); stopArmed = true }
                        else -> { store.addAttempted(date, key); pendingAuto = PendingAuto(key, event.title, label)
                            if (service.startRecorder(key, ArmedStopRules.autoStopAt(event.endMs, freshNow))) recording = true else { clearLocked(); unrecorded(key, event.title, label, ArmedUnrecordedReason.RESTRICTED); stopArmed = true } }
                    }
                    if (stopArmed) break
                }
                if (stopArmed) alarms.cancel() else scheduleFromCurrent(freshNow, freshEvents); bump()
            }
        }
    }
    suspend fun restore(nowMs: Long, startStandby: Boolean) {
        alarmMutex.withLock {
            val proceed = synchronized(lock) {
                if (store.until() == null) return@synchronized false
                if (!activeLocked(nowMs) || blockerNow() != null) { clearLocked(); bump(); false } else true
            }
            if (!proceed) return@withLock
            val ok = calendar.rereadNow(); val freshNow = clock.nowMs()
            synchronized(lock) {
                if (!activeLocked(freshNow) || blockerNow() != null) { clearLocked(); bump() }
                else if (!ok) { alarms.cancel(); bump() }
                else { store.addStarted(localDate(freshNow), calendar.events(), freshNow); if (startStandby && !service.armStandby()) clearLocked() else scheduleFromCurrent(freshNow, calendar.events()); bump() }
            }
        }
    }
    fun onServiceStartFailed(nowMs: Long) = synchronized(lock) {
        val pending = pendingAuto; pendingAuto = null; if (store.until() == null) return@synchronized
        clearLocked(); if (pending != null) unrecorded(pending.key, pending.title, pending.startClock, ArmedUnrecordedReason.RESTRICTED); bump()
    }
    private fun dueEvents(events: List<CalendarEvent>, nowMs: Long, date: LocalDate, choices: Map<String, Boolean>, series: Map<String, Boolean>, attempted: Set<String>) =
        todayEvents(events, nowMs, includeStarted = true).filter { it.startMs <= nowMs && it.storageString() !in attempted && checked(it, choices, series) }.sortedBy { it.startMs }
    private fun scheduleFromCurrent(nowMs: Long, events: List<CalendarEvent>) {
        val until = store.until() ?: return; if (nowMs >= until || store.day() != localDate(nowMs).toString() || blockerNow() != null) { alarms.cancel(); return }
        val date = localDate(nowMs); val choices = store.choices(date); val series = store.series(); val attempted = store.attempted(date)
        val nextEvents = events.filter { !it.allDay && !it.cancelled && !it.declined && it.startMs > nowMs && localDateOf(it.startMs) == date && it.storageString() !in attempted && checked(it, choices, series) }
        planned = nextEvents; alarms.scheduleAt(minOf(nextEvents.minOfOrNull { it.startMs } ?: until, until))
    }
    private fun checked(event: CalendarEvent, choices: Map<String, Boolean>, series: Map<String, Boolean>): Boolean = (choices[event.storageString()] ?: seriesKey(event)?.let { series[it] }) == true
    private fun seriesKey(event: CalendarEvent): String? = if (event.recurring) "${event.calendarId}|${event.eventId}" else null
    private fun todayEvents(events: List<CalendarEvent>, nowMs: Long, includeStarted: Boolean = false): List<CalendarEvent> {
        val date = localDate(nowMs); return events.filter { !it.allDay && !it.cancelled && !it.declined && localDateOf(it.startMs) == date && it.startMs >= date.atStartOfDay(zone()).toInstant().toEpochMilli() && (includeStarted || it.startMs > nowMs) }.sortedWith(compareBy({ it.startMs }, { it.title }, { it.eventId }))
    }
    private fun meta(event: CalendarEvent): String = "${NextEventFormat.timeLabel(event.startMs, event.endMs, zone())}\u00A0·\u00A0${calendar.calendarName(event.calendarId)}"
    private fun localDate(nowMs: Long): LocalDate = localDateOf(nowMs); private fun localDateOf(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate()
    companion object { const val GRACE_MS = 2 * 60 * 1000L; const val JUDGEMENT_TIMEOUT_MS = 20_000L }
}
