package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.brief.HomeBriefUi
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Chase
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.domain.DueReminderKey
import com.toptomcruise.missy.v2.data.domain.DueReminderPlan
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 通知器只負責貼與收。同一天的早上那一則只有一個位置：重貼只換內容，不再響。 */
interface DueReminderNotifier {
    fun notify(notice: MorningNotice)

    /** 那一天的那一則是否還在通知列。 */
    fun showing(day: String): Boolean

    fun dismiss(day: String)
}

/** 只排「下一個要做事的時刻」一個鬧鐘；不是精確鬧鐘（沒有申請 SCHEDULE_EXACT_ALARM，這是取捨）。 */
interface DueReminderAlarms {
    fun scheduleAt(epochMs: Long)
    fun cancel()
}

/** 「今天先追」這一側；沒有接就只有到期待辦。 */
interface MorningBriefSource {
    /** 這個帳號有沒有早報可拿；有才每天 07:30 叫醒。 */
    fun available(): Boolean

    /** [atMs] 之後有沒有跟雲端對成功過。 */
    fun fetchedSince(atMs: Long): Boolean

    /** 首頁現在畫的那一份。 */
    fun snapshot(): HomeBriefUi
}

/** 現在手上有沒有事：錄音中，或行事曆上開著的會到幾點（讀不到就當沒有）。 */
data class Busy(val recording: Boolean = false, val meetingEndsAtMs: Long? = null)

/**
 * 把純規則算出的計畫落到 Vault、通知列與鬧鐘。早上只有一則（票 #432）：今天到期的待辦與「今天先追」併在一起。
 * 先發通知再記帳：中途當掉重跑時，同一天的通知只會換掉原本那一則，不會第二次響。
 */
class DueReminderCoordinator(
    private val vault: Vault,
    private val notifier: DueReminderNotifier,
    private val alarms: DueReminderAlarms,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val notificationsAllowed: () -> Boolean,
    private val brief: MorningBriefSource? = null,
    private val busy: (nowMs: Long) -> Busy = { Busy() },
    private val cancelledMeetings: () -> List<String> = { emptyList() },
    private val onCancelledShown: () -> Unit = {},
    private val cancelledMeetingsForDay: ((LocalDate) -> List<String>)? = null,
    private val hasPendingCancelled: (() -> Boolean)? = null,
) {
    data class Outcome(
        val started: Int,
        val fired: Int,
        val skipped: Int,
        val nextAtMs: Long?,
    )

    private val posted = PostedNotice(vault)
    private val toldNotices = ToldNotices(vault)

    /** 手機剛換成這個帳號的時刻；還沒寫進 Vault。 */
    @Volatile
    private var ownerSinceMs: Long? = null

    /** 手機換成這個帳號的那一刻起算：今天早上已經過了，就不為它補早報。 */
    fun ownerChanged() {
        ownerSinceMs = clock.nowMs()
    }

    /** 早報那一側今天還要不要去雲端拿：要就回「從何時起拿到的才算數」。 */
    fun briefNeededSince(): Long? {
        val now = clock.nowMs()
        val source = brief ?: return null
        val morning = morningOf(dayOf(now))
        return morning.takeIf { briefOpen(now) && !source.fetchedSince(morning) }
    }

    @Synchronized
    fun run(
        watchItems: List<com.toptomcruise.missy.v2.WatchRule> = emptyList(),
        onWatchesShown: (List<com.toptomcruise.missy.v2.WatchRule>) -> Unit = {},
    ): Outcome {
        val now = clock.nowMs()
        // 沒有早報可拿的帳號用不到起算時刻，不寫。
        if (brief?.available() == true && (ownerSinceMs != null || vault.setting(KEY_SINCE) == null)) {
            vault.setSetting(KEY_SINCE, since(now).toString())
            ownerSinceMs = null
        }
        val plan = DueReminder.plan(vault.allTodos(), vault.dueReminders(), now, zone())
        for (item in plan.start) vault.putDueReminder(item.todoId, item.dueDate, DueReminderState.PENDING)
        for (item in plan.skip) vault.putDueReminder(item.todoId, item.dueDate, DueReminderState.SKIPPED)
        refreshPosted(now)
        val morning = ring(plan, now, watchItems, onWatchesShown)
        // 直接更新同一個 PendingIntent：先 cancel 再排，中途被殺會兩頭空。
        val next = listOfNotNull(plan.nextAtMs, morning.retryAtMs, nextMorning(now)).minOrNull()
        if (next != null) alarms.scheduleAt(next) else alarms.cancel()
        return Outcome(started = plan.start.size, fired = morning.fired, skipped = plan.skip.size, nextAtMs = next)
    }

    private class Ring(val fired: Int = 0, val retryAtMs: Long? = null)

    /** 排一個更早的單一鬧鐘（例如回信通知還在等會議結束）。 */
    fun ensureAlarmAt(epochMs: Long) {
        alarms.scheduleAt(epochMs)
    }

    private fun ring(
        plan: DueReminderPlan,
        now: Long,
        watchItems: List<com.toptomcruise.missy.v2.WatchRule> = emptyList(),
        onWatchesShown: (List<com.toptomcruise.missy.v2.WatchRule>) -> Unit = {},
    ): Ring {
        val today = dayOf(now)
        val rang = toldNotices.has(morningKey(today))
        val open = briefOpen(now)
        val snapshot = brief?.snapshot() ?: HomeBriefUi()
        val chase = if (open) chaseOf(snapshot) else null
        // 按過「明天再提」的那一件今天不提。
        val snoozed = snapshot.hiddenTodoIds - snapshot.cards.mapNotNull { it.todo?.todoId }.toSet()
        // 響之前再核對一次 Vault 當下的待辦：仍是 ADDED 且期限仍是這一天才算。
        val (later, due) = plan.fire.filter(::stillDue).partition { it.todoId in snoozed }
        skip(later)

        if (!notificationsAllowed()) {
            // 沒有通知權限：標 SKIPPED，今天的早報也算過了，之後才給權限也不補響。
            skip(due)
            if (open) settle(today)
            return Ring()
        }
        if (rang) {
            // 今天已經響過：晚到的併進還貼著的那一則（不出聲）；滑掉了就不再打擾。
            if (due.isEmpty() && watchItems.isEmpty()) return Ring()
            val current = posted.read()?.takeIf { it.day == today.toString() && notifier.showing(it.day) }
            if (current == null) {
                skip(due)
                return Ring()
            }
            val kept = current.due.mapNotNull(::itemOf)
            val notice = MorningNotice(
                day = current.day,
                due = (kept + due).distinctBy { it.key },
                chase = if (current.chase.isEmpty()) null else chaseOf(snapshot),
                watchItems = watchItems,
                cancelledMeetings = current.cancelledMeetings,
            )
            notifier.notify(notice)
            vault.atomically {
                posted.write(notice)
                due.forEach(::shown)
            }
            if (watchItems.isNotEmpty()) onWatchesShown(watchItems)
            return Ring(fired = due.size)
        }
        val cancelled = cancelledMeetingsForDay?.invoke(today) ?: cancelledMeetings()
        val pending = open && brief?.fetchedSince(morningOf(today)) == false
        if (due.isEmpty() && chase == null && watchItems.isEmpty() && cancelled.isEmpty() && !pending) {
            // 沒有要追的、沒有到期的、沒有盯著提醒，也沒有取消的會議：今天早上的早報到此為止。
            if (open) settle(today)
            return Ring()
        }
        val state = busy(now)
        val verdict = NoticeRule.decide(
            NoticeRule.Notice(morningKey(today), NoticeRule.Kind.MORNING),
            toldNotices.all(),
            NoticeRule.Moment(now, zone(), state.recording, state.meetingEndsAtMs),
        )
        if (verdict is NoticeRule.Verdict.Wait) return Ring(retryAtMs = verdict.atMs)
        if (verdict != NoticeRule.Verdict.Ring) return Ring()
        // 沒拿到早報又沒有到期、盯著提醒或取消的會議：晚一點再拿。
        if (due.isEmpty() && chase == null && watchItems.isEmpty() && cancelled.isEmpty()) return Ring(retryAtMs = now + FETCH_RETRY_MS)

        val notice = MorningNotice(
            day = today.toString(),
            due = due,
            chase = chase,
            watchItems = watchItems,
            cancelledMeetings = cancelled,
        )
        posted.read()?.takeIf { it.day != notice.day }?.let { notifier.dismiss(it.day) }
        notifier.notify(notice)
        vault.atomically {
            toldNotices.mark(morningKey(today), NoticeRule.Kind.MORNING, now)
            settle(today)
            posted.write(notice)
            due.forEach(::shown)
            if (cancelled.isNotEmpty()) onCancelledShown()
        }
        if (watchItems.isNotEmpty()) onWatchesShown(watchItems)
        return Ring(fired = due.size)
    }

    /** 貼著的那一則跟現在的資料對一次：做完、移除、改期的拿掉（不出聲）；什麼都不剩就收掉。 */
    private fun refreshPosted(now: Long) {
        val current = posted.read() ?: return
        if (!notifier.showing(current.day)) return
        val due = current.due.mapNotNull(::itemOf)
        // 隔天以後那一則裡沒有到期件變動就不碰它；「今天先追」只有當天能重取。
        val today = current.day == dayOf(now).toString()
        if (!today && due.size == current.due.size) return
        val chase = if (today && current.chase.isNotEmpty()) brief?.snapshot()?.let(::chaseOf) else null
        val notice = MorningNotice(current.day, due, chase, cancelledMeetings = current.cancelledMeetings)
        if (due.size == current.due.size && posted.fingerprint(notice) == current.chase) return
        if (due.isEmpty() && chase == null && current.cancelledMeetings.isEmpty()) {
            notifier.dismiss(current.day)
            posted.clear()
            return
        }
        notifier.notify(notice)
        posted.write(notice)
    }

    /** 通知裡記的那一件現在還成立的話，照 Vault 目前的內容組回來。 */
    private fun itemOf(key: DueReminderKey): DueReminderItem? {
        val todo = vault.todo(key.todoId) ?: return null
        val item = DueReminderItem(
            todoId = key.todoId,
            draftId = todo.draftId,
            dueDate = key.dueDate,
            reminderAtMs = morningOf(LocalDate.parse(key.dueDate)),
            title = DueReminder.titleOf(todo),
        )
        return item.takeIf(::stillDue)
    }

    private fun chaseOf(snapshot: HomeBriefUi): Chase? = snapshot.cards.firstOrNull()?.let { first ->
        Chase(snapshot.cards.size, first.brandName, first.reason, first.nextStep, first.todo?.todoId)
    }

    private fun skip(items: List<DueReminderItem>) {
        for (item in items) vault.setDueReminderState(item.todoId, item.dueDate, DueReminderState.SKIPPED)
    }

    private fun shown(item: DueReminderItem) = vault.setDueReminderState(item.todoId, item.dueDate, DueReminderState.SHOWN)

    private fun stillDue(item: DueReminderItem): Boolean {
        // 畫面與提醒同一個來源：就是這張卡。
        val todo = vault.todo(item.todoId) ?: return false
        return todo.state == TodoState.TODO_STATE_ADDED &&
            DueReminder.dueDateOf(todo, zone())?.toString() == item.dueDate
    }

    /** 今天早上的早報還有沒有機會響。 */
    private fun briefOpen(now: Long): Boolean {
        if (brief?.available() != true) return false
        val today = dayOf(now)
        val morning = morningOf(today)
        return since(now) <= morning && now >= morning &&
            vault.setting(KEY_SETTLED) != today.toString() &&
            !toldNotices.has(morningKey(today))
    }

    private fun since(now: Long): Long = ownerSinceMs ?: vault.setting(KEY_SINCE)?.toLongOrNull() ?: now

    private fun settle(day: LocalDate) = vault.setSetting(KEY_SETTLED, day.toString())

    private fun dayOf(nowMs: Long): LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone()).toLocalDate()

    private fun morningOf(day: LocalDate): Long = DueReminder.reminderAtMs(day, zone())

    /** 有早報可拿的帳號每天 07:30 都要醒一次。 */
    private fun nextMorning(now: Long): Long? {
        val today = dayOf(now)
        val hasCancelled = hasPendingCancelled?.invoke() ?: cancelledMeetings().isNotEmpty()
        if (brief?.available() != true && !hasCancelled) return null
        return morningOf(today).takeIf { it > now } ?: morningOf(today.plusDays(1))
    }

    private fun morningKey(day: LocalDate): String = "morning:$day"

    companion object {
        private const val KEY_SINCE = "morning_since"
        private const val KEY_SETTLED = "morning_brief_settled"
        const val FETCH_RETRY_MS = 30 * 60_000L
    }
}
