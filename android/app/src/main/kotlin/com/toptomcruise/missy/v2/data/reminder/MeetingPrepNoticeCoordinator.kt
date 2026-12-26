package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.prep.MeetingMappingStore
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.designsystem.metaLine
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 貼會前提醒通知：同一個 occurrenceKey 用固定 tag，重貼不重響。 */
fun interface MeetingPrepNotifier {
    fun notifyMeetingPrep(candidate: MeetingPrepNotice.Candidate)
}

/**
 * 票 #435：會前準備通知排程器。共用 [ToldNotices] 與 [NoticeRule]，不碰早報或客戶回信的規則。
 * - 先比對先前追蹤的未來會議：消失的（或標 cancelled/declined）記進隔天 07:30 早報佇列，絕不響。
 * - 改時間的會議沿用同一個 occurrenceKey，鬧鐘跟著新時間重排。
 * - 只有已確認商機、且至少有 1 件答應過還沒做的待辦（TODO_STATE_ADDED）才響；選「開始時」（0）含寬限視窗且不把這場自己算進「開會中」。
 */
class MeetingPrepNoticeCoordinator(
    private val vault: Vault,
    private val notifier: MeetingPrepNotifier,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val notificationsAllowed: () -> Boolean,
    private val calendarEvents: () -> List<CalendarEvent>?,
    private val busy: (nowMs: Long) -> Busy = { Busy() },
    private val selectedCalendarIds: (() -> Set<String>)? = null,
    private val displayTodo: (com.toptomcruise.missy.v2.TodoCard) -> com.toptomcruise.missy.v2.TodoCard = { it },
) {
    private val toldNotices = ToldNotices(vault)
    private val mappings = MeetingMappingStore(vault)
    private val settings = MeetingPrepSettingsStore(vault)

    data class Outcome(
        val fired: Int,
        val cancelled: Int,
        val nextAtMs: Long?,
    )

    fun pendingCancelledLines(): List<String> =
        MeetingPrepNotice.morningLines(settings.pendingCancelled(), zone())

    fun pendingCancelledLinesForDay(day: LocalDate): List<String> =
        MeetingPrepNotice.morningLines(MeetingPrepNotice.eligibleForDay(settings.pendingCancelled(), day, zone()), zone())

    fun consumeCancelled() = settings.clearCancelled()

    fun consumeCancelledForDay(day: LocalDate) {
        val eligible = MeetingPrepNotice.eligibleForDay(settings.pendingCancelled(), day, zone())
            .map { it.occurrenceKey }
            .toSet()
        if (eligible.isNotEmpty()) settings.clearCancelled(eligible)
    }

    /** 是否已有接近要響（或已到期但在寬限視窗內）的已確認會議，決定鬧鐘醒來時要不要先重讀行事曆。 */
    fun needsFreshCalendar(nowMs: Long = clock.nowMs()): Boolean {
        val events = calendarEvents() ?: return false
        val lead = settings.leadMinutes()
        val tracked = settings.knownMeetings().any {
            nowMs < MeetingPrepNotice.staleAtMs(it.startMs, lead) &&
                MeetingPrepNotice.fireAtMs(it.startMs, lead) <= nowMs + PRECHECK_WINDOW_MS
        }
        if (tracked) return true
        return events.any { event ->
            if (event.allDay || event.cancelled || event.declined) return@any false
            val confirmed = mappings.resolve(event) ?: return@any false
            nowMs < MeetingPrepNotice.staleAtMs(event.startMs, lead) &&
                MeetingPrepNotice.fireAtMs(event.startMs, lead) <= nowMs + PRECHECK_WINDOW_MS &&
                openPromisedTodoCount(confirmed.brandId, confirmed.dealId, confirmed.dealName, nowMs) > 0
        }
    }

    @Synchronized
    fun process(): Outcome {
        val events = calendarEvents() ?: return Outcome(fired = 0, cancelled = 0, nextAtMs = null)
        val now = clock.nowMs()
        val z = zone()
        val lead = settings.leadMinutes()
        val selectedIds = selectedCalendarIds?.invoke()
        val activeEvents = events.filter { !it.allDay && !it.cancelled && !it.declined }
        val currentKeys = activeEvents.map { it.storageString() }.toSet()
        // 取消勾選某本行事曆不是會議被取消，不誤記進隔天早報。
        val trackedForCancel = if (selectedIds == null) {
            settings.knownMeetings()
        } else {
            settings.knownMeetings().filter { it.calendarId.isEmpty() || it.calendarId in selectedIds }
        }
        val cancelled = MeetingPrepNotice.detectCancelled(trackedForCancel, currentKeys, now, z)
        if (cancelled.isNotEmpty()) settings.recordCancelled(cancelled)

        val candidates = mutableListOf<MeetingPrepNotice.Candidate>()
        val nextKnown = mutableListOf<MeetingPrepNotice.KnownMeeting>()
        for (event in activeEvents) {
            if (now >= MeetingPrepNotice.staleAtMs(event.startMs, lead)) continue
            val confirmed = mappings.resolve(event) ?: continue
            val key = event.storageString()
            if (event.startMs > now) {
                nextKnown += MeetingPrepNotice.KnownMeeting(key, event.title, event.startMs, confirmed.dealId, event.calendarId)
            }
            val todoCount = openPromisedTodoCount(confirmed.brandId, confirmed.dealId, confirmed.dealName, now)
            if (todoCount > 0) {
                candidates += MeetingPrepNotice.Candidate(
                    occurrenceKey = key,
                    title = event.title,
                    startMs = event.startMs,
                    dealLabel = metaLine(listOf(confirmed.brandName, confirmed.dealName)),
                    openTodoCount = todoCount,
                    endMs = event.endMs,
                )
            }
        }
        settings.saveKnownMeetings(nextKnown)

        // 若有待隔天早報告知的取消會議，確保系統至少在最近一個 07:30 喚醒一次。
        val pendingMorningAt = nextMorningForCancelled(now, z)
        if (!notificationsAllowed()) return Outcome(fired = 0, cancelled = cancelled.size, nextAtMs = pendingMorningAt)
        val state = busy(now)
        val baseMoment = NoticeRule.Moment(now, z, state.recording, state.meetingEndsAtMs)
        val plan = MeetingPrepNotice.plan(
            candidates = candidates,
            told = toldNotices.all(),
            moment = baseMoment,
            leadMinutes = lead,
            busyFor = { candidate ->
                if (lead <= 0 && now >= candidate.startMs) {
                    val otherMeetingEnd = activeEvents
                        .filter { it.storageString() != candidate.occurrenceKey && it.startMs <= now && now < it.endMs }
                        .maxOfOrNull { it.endMs }
                    NoticeRule.Moment(now, z, state.recording, otherMeetingEnd)
                } else {
                    baseMoment
                }
            },
        )
        for (candidate in plan.ring) {
            notifier.notifyMeetingPrep(candidate)
            toldNotices.mark(MeetingPrepNotice.keyOf(candidate.occurrenceKey), NoticeRule.Kind.DAYTIME, now)
        }
        val nextAt = listOfNotNull(plan.nextAtMs, pendingMorningAt).minOrNull()
        return Outcome(fired = plan.ring.size, cancelled = cancelled.size, nextAtMs = nextAt)
    }

    private fun nextMorningForCancelled(nowMs: Long, z: ZoneId): Long? {
        val pending = settings.pendingCancelled()
        if (pending.isEmpty()) return null
        val earliestDay = pending.minOf { MeetingPrepNotice.showDayOf(it, z) }
        val today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate()
        val targetDay = if (earliestDay.isBefore(today)) today else earliestDay
        val targetAt = DueReminder.reminderAtMs(targetDay, z)
        return if (targetAt > nowMs) targetAt else DueReminder.reminderAtMs(today.plusDays(1), z)
    }

    private fun openPromisedTodoCount(brandId: String, dealId: String, dealName: String, nowMs: Long): Int {
        val snapshot = vault.dealSnapshot(dealId)
        val snapshotById = snapshot?.todosList.orEmpty().associateBy { it.todoId }
        val projected = DealProjection.summaryOf(
            vault = vault,
            brandId = brandId,
            dealId = dealId,
            shortName = dealName,
            nowMs = nowMs,
            displayFact = { it },
            displayTodo = displayTodo,
            dataState = { DealDataState.READY },
        ).todos
        return projected.count { row ->
            if (row.done) return@count false
            val raw = vault.todo(row.todoId) ?: snapshotById[row.todoId] ?: return@count false
            displayTodo(raw).state == TodoState.TODO_STATE_ADDED
        }
    }

    companion object {
        private const val PRECHECK_WINDOW_MS = 5 * 60_000L
    }
}
