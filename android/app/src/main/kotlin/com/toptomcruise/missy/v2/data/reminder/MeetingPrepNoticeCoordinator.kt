package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.prep.MeetingMappingStore
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.designsystem.metaLine
import java.time.ZoneId

/** 貼會前提醒通知：同一個 occurrenceKey 用固定 tag，重貼不重響。 */
fun interface MeetingPrepNotifier {
    fun notifyMeetingPrep(candidate: MeetingPrepNotice.Candidate)
}

/**
 * 票 #435：會前準備通知排程器。共用 [ToldNotices] 與 [NoticeRule]，不碰早報或客戶回信的規則。
 * - 先比對先前追蹤的未來會議：消失的（取消）記進隔天早報佇列，絕不響。
 * - 改時間的會議沿用同一個 occurrenceKey，鬧鐘跟著新時間重排。
 * - 只有已確認商機、且至少有 1 件答應過還沒做的待辦（TODO_STATE_ADDED）才響。
 */
class MeetingPrepNoticeCoordinator(
    private val vault: Vault,
    private val notifier: MeetingPrepNotifier,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val notificationsAllowed: () -> Boolean,
    private val calendarEvents: () -> List<CalendarEvent>?,
    private val busy: (nowMs: Long) -> Busy = { Busy() },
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

    fun consumeCancelled() = settings.clearCancelled()

    /** 是否已有接近要響（或已到期）的已確認會議，決定鬧鐘醒來時要不要先重讀行事曆。 */
    fun needsFreshCalendar(nowMs: Long = clock.nowMs()): Boolean {
        val events = calendarEvents() ?: return false
        val lead = settings.leadMinutes()
        val tracked = settings.knownMeetings().any { it.startMs > nowMs && MeetingPrepNotice.fireAtMs(it.startMs, lead) <= nowMs + PRECHECK_WINDOW_MS }
        if (tracked) return true
        return events.any { event ->
            val confirmed = mappings.resolve(event) ?: return@any false
            event.startMs > nowMs &&
                MeetingPrepNotice.fireAtMs(event.startMs, lead) <= nowMs + PRECHECK_WINDOW_MS &&
                openPromisedTodoCount(confirmed.brandId, confirmed.dealId, confirmed.dealName, nowMs) > 0
        }
    }

    @Synchronized
    fun process(): Outcome {
        val events = calendarEvents() ?: return Outcome(fired = 0, cancelled = 0, nextAtMs = null)
        val now = clock.nowMs()
        val currentKeys = events.filter { !it.cancelled && !it.declined }.map { it.storageString() }.toSet()
        val cancelled = MeetingPrepNotice.detectCancelled(settings.knownMeetings(), currentKeys, now)
        if (cancelled.isNotEmpty()) settings.recordCancelled(cancelled)

        val candidates = mutableListOf<MeetingPrepNotice.Candidate>()
        val nextKnown = mutableListOf<MeetingPrepNotice.KnownMeeting>()
        for (event in events) {
            if (event.cancelled || event.declined || event.startMs <= now) continue
            val confirmed = mappings.resolve(event) ?: continue
            val key = event.storageString()
            nextKnown += MeetingPrepNotice.KnownMeeting(key, event.title, event.startMs, confirmed.dealId)
            val todoCount = openPromisedTodoCount(confirmed.brandId, confirmed.dealId, confirmed.dealName, now)
            if (todoCount > 0) {
                candidates += MeetingPrepNotice.Candidate(
                    occurrenceKey = key,
                    title = event.title,
                    startMs = event.startMs,
                    dealLabel = metaLine(listOf(confirmed.brandName, confirmed.dealName)),
                    openTodoCount = todoCount,
                )
            }
        }
        settings.saveKnownMeetings(nextKnown)

        if (!notificationsAllowed()) return Outcome(fired = 0, cancelled = cancelled.size, nextAtMs = null)
        val state = busy(now)
        val plan = MeetingPrepNotice.plan(
            candidates = candidates,
            told = toldNotices.all(),
            moment = NoticeRule.Moment(now, zone(), state.recording, state.meetingEndsAtMs),
            leadMinutes = settings.leadMinutes(),
        )
        for (candidate in plan.ring) {
            notifier.notifyMeetingPrep(candidate)
            toldNotices.mark(MeetingPrepNotice.keyOf(candidate.occurrenceKey), NoticeRule.Kind.DAYTIME, now)
        }
        return Outcome(fired = plan.ring.size, cancelled = cancelled.size, nextAtMs = plan.nextAtMs)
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
            dataState = { DealDataState.READY },
        ).todos
        return projected.count { row ->
            if (row.done) return@count false
            val raw = vault.todo(row.todoId) ?: snapshotById[row.todoId] ?: return@count false
            raw.state == TodoState.TODO_STATE_ADDED
        }
    }

    companion object {
        private const val PRECHECK_WINDOW_MS = 5 * 60_000L
    }
}
