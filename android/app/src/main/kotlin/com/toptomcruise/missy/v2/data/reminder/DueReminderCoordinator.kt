package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.domain.DueReminderPlan
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.ZoneId

/** 通知器只負責貼與收；tag 由實作固定（todo_id＋日期），同一件不會出現兩則。 */
interface DueReminderNotifier {
    fun notify(item: DueReminderItem)
    fun cancel(todoId: String, dueDate: String)
}

/** 只排「下一個要響的時刻」一個鬧鐘；不是精確鬧鐘（沒有申請 SCHEDULE_EXACT_ALARM，這是取捨）。 */
interface DueReminderAlarms {
    fun scheduleAt(epochMs: Long)
    fun cancel()
}

/**
 * 把純規則算出的計畫落到 Vault、通知列與鬧鐘。
 * 先發通知再標 SHOWN：中途當掉重跑時，同一組 tag 只會換掉原本那一則，不會第二次響。
 */
class DueReminderCoordinator(
    private val vault: Vault,
    private val notifier: DueReminderNotifier,
    private val alarms: DueReminderAlarms,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val notificationsAllowed: () -> Boolean,
) {
    data class Outcome(
        val started: Int,
        val fired: Int,
        val skipped: Int,
        val nextAtMs: Long?,
    )

    @Synchronized
    fun run(): Outcome {
        val now = clock.nowMs()
        // 回覆已送出、新期限還沒補拉回來：舊日期的待辦先隔離，不讓它照舊響。
        val unconfirmed = vault.unconfirmedDueTodos()
        val plan = DueReminder.plan(
            vault.reminderTodos().filter { it.todoId !in unconfirmed },
            vault.dueReminders(),
            now,
            zone(),
        )
        for (item in plan.start) vault.putDueReminder(item.todoId, item.dueDate, DueReminderState.PENDING)
        for (item in plan.skip) vault.putDueReminder(item.todoId, item.dueDate, DueReminderState.SKIPPED)
        val fired = executeFires(plan)
        for (key in plan.cancel) notifier.cancel(key.todoId, key.dueDate)
        // 直接更新同一個 PendingIntent：先 cancel 再排，中途被殺會兩頭空。
        val next = plan.nextAtMs
        if (next != null) alarms.scheduleAt(next) else alarms.cancel()
        return Outcome(
            started = plan.start.size,
            fired = fired,
            skipped = plan.skip.size,
            nextAtMs = plan.nextAtMs,
        )
    }

    private fun executeFires(plan: DueReminderPlan): Int {
        var fired = 0
        for (item in plan.fire) {
            // 響之前再核對一次 Vault 當下的待辦：仍是 ADDED 且期限仍是這一天才響。
            if (!stillDue(item)) continue
            if (!notificationsAllowed()) {
                // 沒有通知權限：這一對標 SKIPPED，之後才給權限也不補響。
                vault.setDueReminderState(item.todoId, item.dueDate, DueReminderState.SKIPPED)
                continue
            }
            notifier.notify(item)
            vault.setDueReminderState(item.todoId, item.dueDate, DueReminderState.SHOWN)
            fired++
        }
        return fired
    }

    private fun stillDue(item: DueReminderItem): Boolean {
        // 看權威快照＋等待中操作，不看畫面上被拒絕操作留下的樂觀狀態。
        val todo = vault.reminderTodo(item.todoId) ?: return false
        return todo.state == TodoState.TODO_STATE_ADDED &&
            DueReminder.dueDateOf(todo, zone())?.toString() == item.dueDate
    }
}
