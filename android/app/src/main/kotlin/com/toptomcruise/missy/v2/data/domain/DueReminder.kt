package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 期限提醒的三態：已排、已響、已跳過（時間已過、太晚設定或沒有通知權限）。 */
enum class DueReminderState { PENDING, SHOWN, SKIPPED }

/** 一列提醒紀錄；主鍵是（待辦, 期限日），所以同一天最多響一次。 */
data class DueReminderRecord(
    val todoId: String,
    val dueDate: String,
    val state: DueReminderState,
)

data class DueReminderKey(val todoId: String, val dueDate: String)

data class DueReminderItem(
    val todoId: String,
    val draftId: String,
    val dueDate: String,
    val reminderAtMs: Long,
    val title: String,
) {
    val key: DueReminderKey get() = DueReminderKey(todoId, dueDate)
}

/** 早上那一則裡「今天先追」的部分：幾家、第一家的重點。[todoId] 是第一家那張卡本身的待辦。 */
data class Chase(
    val count: Int,
    val brandName: String,
    val reason: String,
    val nextStep: String,
    val todoId: String?,
)

/** 早上那一則（票 #432）：同一天只有一則，今天到期的待辦、「今天先追」、幫我盯著（票 #434）與取消的已確認會議（票 #435）併在一起。 */
data class MorningNotice(
    /** YYYY-MM-DD（手機時區）。 */
    val day: String,
    val due: List<DueReminderItem>,
    val chase: Chase?,
    val watchItems: List<com.toptomcruise.missy.v2.WatchRule> = emptyList(),
    val cancelledMeetings: List<String> = emptyList(),
)

/**
 * 排程器一次要執行的全部動作。純函式算出來的結果，Android 元件只照著做：
 * [start] 是新排的（先寫 PENDING）、[fire] 是現在要響、[skip] 是直接標 SKIPPED、
 * [cancel] 是已經不在清單上的提醒列、[nextAtMs] 是下一個鬧鐘時刻。
 */
data class DueReminderPlan(
    val start: List<DueReminderItem>,
    val fire: List<DueReminderItem>,
    val skip: List<DueReminderItem>,
    val cancel: List<DueReminderKey>,
    val nextAtMs: Long?,
)

/**
 * 期限提醒的純規則（不碰 Android、不碰資料庫）：
 * 已加入（ADDED）的待辦，在期限當天 07:30（手機時區）提醒一次；要不要現在響由 [NoticeRule] 決定。
 * - 期限設定／改變時已經過 07:30，就標 SKIPPED（下午改到今天不立刻響）。
 * - 07:30 手機關機、同一天稍後才排程：原本就是 PENDING 的會補響；過了那天就不補。
 * - 只有 due_at 的待辦先換成手機時區的日期，再套同一條規則。
 * - 響之前執行端會拿 Vault 當下的待辦再核對一次（狀態仍 ADDED、期限仍是這天）。
 */
object DueReminder {
    const val HOUR = 7
    const val MINUTE = 30
    const val FALLBACK_TITLE = "有一件待辦今天到期"

    fun dueDateOf(todo: TodoCard, zone: ZoneId): LocalDate? {
        val raw = todo.due.dueDate
        if (raw.isNotBlank()) return runCatching { LocalDate.parse(raw) }.getOrNull()
        if (!todo.due.hasDueAt()) return null
        return Instant.ofEpochSecond(todo.due.dueAt.seconds, todo.due.dueAt.nanos.toLong()).atZone(zone).toLocalDate()
    }

    fun reminderAtMs(date: LocalDate, zone: ZoneId): Long =
        date.atTime(HOUR, MINUTE).atZone(zone).toInstant().toEpochMilli()

    /**
     * 短主題由模型負責；程式只 trim，不保證沒有人名／金額。模型沒給就顯示通用句。
     * 手機設定隱藏敏感通知時，[com.toptomcruise.missy.v2.data.platform.ReminderNotifier] 的鎖定畫面只放通用句。
     */
    fun titleOf(todo: TodoCard): String = todo.reminderTitle.trim().ifEmpty { FALLBACK_TITLE }

    fun plan(
        todos: List<TodoCard>,
        records: List<DueReminderRecord>,
        nowMs: Long,
        zone: ZoneId,
    ): DueReminderPlan {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val known = records.associateBy { DueReminderKey(it.todoId, it.dueDate) }
        // 只有已加入的待辦會提醒；同一天多件各自一列。
        val live = LinkedHashMap<DueReminderKey, TodoCard>()
        for (todo in todos) {
            if (todo.state != TodoState.TODO_STATE_ADDED) continue
            val date = dueDateOf(todo, zone) ?: continue
            live[DueReminderKey(todo.todoId, date.toString())] = todo
        }

        val start = mutableListOf<DueReminderItem>()
        val fire = mutableListOf<DueReminderItem>()
        val skip = mutableListOf<DueReminderItem>()

        for ((key, todo) in live) {
            val date = LocalDate.parse(key.dueDate)
            val item = DueReminderItem(
                todoId = todo.todoId,
                draftId = todo.draftId,
                dueDate = key.dueDate,
                reminderAtMs = reminderAtMs(date, zone),
                title = titleOf(todo),
            )
            val record = known[key]
            if (record === null) {
                // 第一次看到這一對（期限剛設定／剛改）。已過當天 07:30、或已經過了那天，都不補響。
                when {
                    now.toLocalDate().isAfter(date) -> skip += item
                    nowMs >= item.reminderAtMs -> skip += item
                    else -> start += item
                }
                continue
            }
            if (record.state != DueReminderState.PENDING) continue
            when {
                now.toLocalDate().isAfter(date) -> skip += item
                nowMs >= item.reminderAtMs -> fire += item
                else -> Unit // 未來的事，等下一次排程
            }
        }

        val nextAtMs = live.keys
            .filter { key ->
                val record = known[key]
                record == null || record.state == DueReminderState.PENDING
            }
            .map { key -> reminderAtMs(LocalDate.parse(key.dueDate), zone) }
            .filter { at -> at > nowMs }
            .minOrNull()

        return DueReminderPlan(
            start = start,
            fire = fire,
            skip = skip,
            cancel = known.keys.filter { it !in live.keys },
            nextAtMs = nextAtMs,
        )
    }

    /**
     * 改了期限之後，那天的 07:30 還會不會再響一次：直接把這一件交給同一份 [plan]，
     * 看它有沒有排在下一次。已響過、已跳過、已完成、今天已過 07:30、改成過去都不會排。
     */
    fun willRemindAgain(
        todo: TodoCard,
        records: List<DueReminderRecord>,
        nowMs: Long,
        zone: ZoneId,
    ): Boolean = plan(listOf(todo), records, nowMs, zone).nextAtMs != null
}
