package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.TodoAskItem
import com.toptomcruise.missy.v2.data.state.TodoDueWriteResult
import com.toptomcruise.missy.v2.data.state.changeTodoDue
import com.toptomcruise.missy.v2.data.state.refreshTodoAsks
import com.toptomcruise.missy.v2.data.state.todoAskItems
import com.toptomcruise.missy.v2.data.state.todoAskQuoteSaid
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.Job

/**
 * 票 #543：對話框裡的提問待辦。只做兩件事：把待辦排成卡片，三顆鈕與復原接到既有的待辦動作。
 * 狀態都在待辦上，首頁、商機頁改的這裡看到的是同一份。
 */
internal class TodoAskController(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    /** 完成、移除、稍後、復原走畫面上那一條（快訊與 4 秒復原一起給）。 */
    private val act: (todoId: String, kind: TodoActionKind, snoozeUntilMs: Long?) -> Unit,
    /** 還沒送出的那一筆直接收掉（跟快訊上的「復原」同一條）。 */
    private val cancel: (clientMutationId: String) -> Unit,
    private val clock: () -> Long,
) {
    /** 雲端上次列出的提問待辦；卡片照它排，內容以本機那一張為準。 */
    private var listed: List<TodoCard> = emptyList()
    /** 逐字稿核對過原句的那幾件。 */
    private var said = emptySet<String>()
    /** 這次開著 App 曾經問過的：按「稍後」之後卡片要留著給人復原。 */
    private val asked = mutableSetOf<String>()
    private var busy = false
    private var notice: String? = null
    private var refreshing = false

    fun reset() {
        listed = emptyList()
        said = emptySet()
        asked.clear()
        busy = false
        notice = null
        refreshing = false
    }

    fun mergeInto(base: ChatView): ChatView =
        base.copy(todoAsks = views(), busy = base.busy || busy, notice = notice ?: base.notice)

    fun refresh() {
        val data = repository() ?: return
        notice = null
        if (!online() || refreshing) return
        refreshing = true
        launchBound {
            try {
                val todos = data.refreshTodoAsks() ?: return@launchBound
                val checked = todos.filter { data.todoAskQuoteSaid(it.ask.quoteDraftId, it.ask.quote) }.map { it.todoId }.toSet()
                if (repository() !== data) return@launchBound
                listed = todos
                said = checked
                rebuild()
            } finally {
                if (repository() === data) refreshing = false
            }
        }
    }

    private fun views(): List<TodoAskView> {
        val data = repository() ?: return emptyList()
        return data.todoAskItems(listed, clock()).mapNotNull(::view)
    }

    private fun view(item: TodoAskItem): TodoAskView? {
        val card = item.card
        val ask = card.ask
        val dueNow = item.dueDate != null && !item.dueDate.isAfter(item.today)
        val answered = when {
            card.state == TodoState.TODO_STATE_DONE -> TodoAskAnswer.DONE
            card.state == TodoState.TODO_STATE_DISMISSED -> TodoAskAnswer.SKIP
            item.snoozing && (dueNow || card.todoId in asked) -> TodoAskAnswer.NOT_YET
            item.snoozing -> return null
            // 回過「還沒」改了日期：到那天之前照回過的樣子。
            ask.resultText.isNotEmpty() && ask.surfacedDate.isEmpty() && !dueNow -> TodoAskAnswer.NOT_YET
            ask.surfacedDate.isNotEmpty() || dueNow -> null
            else -> return null
        }
        if (answered == null) asked += card.todoId
        return TodoAskView(
            todoId = card.todoId,
            dealId = card.dealId,
            brandName = item.brandName,
            dealName = item.dealName,
            text = card.text,
            reason = ask.reason,
            dueLabel = item.dueDate?.let { dueLabel(it, item.today) }.orEmpty(),
            draftId = ask.quoteDraftId,
            sourceChip = sourceChip(card, card.todoId in said),
            quote = ask.quote,
            quoteSaid = card.todoId in said && ask.quote.isNotBlank(),
            sourceDateLabel = sourceDate(card),
            doneLabel = ask.doneLabel.ifBlank { "完成" },
            notYetLabel = ask.notYetLabel.ifBlank { "還沒" },
            skipLabel = ask.skipLabel.ifBlank { "不用做" },
            answered = answered,
            resultText = resultText(card, answered),
            needsWonConfirm = ask.needsWonConfirm,
            canAct = item.actions.complete || item.actions.remove,
            canUndo = item.unsentActionId != null || item.actions.reopen || item.actions.add,
        )
    }

    private fun dueLabel(due: LocalDate, today: LocalDate): String {
        val days = ChronoUnit.DAYS.between(today, due)
        return when {
            days < 0 -> "逾期 ${-days} 天"
            days == 0L -> "今天到期"
            days == 1L -> "明天到期"
            else -> "${T1Format.date(due)}到期"
        }
    }

    private fun resultText(card: TodoCard, answered: TodoAskAnswer?): String = card.ask.resultText.ifBlank {
        when (answered) {
            TodoAskAnswer.DONE -> "已記下完成。"
            TodoAskAnswer.SKIP -> "好，以後不再拿出這件事。"
            TodoAskAnswer.NOT_YET -> if (card.hasSnoozedUntil()) {
                val wake = card.snoozedUntil.seconds * 1000
                "好，${T1Format.date(wake)} ${T1Format.clock(wake)} 再拿出來。"
            } else {
                "好，改天再拿出來。"
            }
            null -> ""
        }
    }

    private fun sourceDate(card: TodoCard): String = if (card.ask.hasQuoteOccurredAt()) {
        T1Format.date(card.ask.quoteOccurredAt.seconds * 1000)
    } else {
        ""
    }

    private fun sourceChip(card: TodoCard, quoteSaid: Boolean): String {
        val date = sourceDate(card)
        return when {
            quoteSaid && card.ask.quote.isNotBlank() -> if (date.isNotBlank()) "$date 原話" else "看原話"
            card.ask.quoteDraftId.isNotBlank() -> "看會議"
            else -> ""
        }
    }

    fun answer(todoId: String, answer: TodoAskAnswer) {
        val data = repository() ?: return
        if (busy || !online()) return
        notice = null
        val item = data.todoAskItems(listed, clock()).firstOrNull { it.card.todoId == todoId } ?: return
        asked += todoId
        when (answer) {
            TodoAskAnswer.DONE -> act(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE, null)
            TodoAskAnswer.SKIP -> act(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE, null)
            TodoAskAnswer.NOT_YET -> {
                val agreed = runCatching { LocalDate.parse(item.card.ask.notYetDueDate) }.getOrNull()
                if (agreed != null && agreed.isAfter(item.today)) {
                    changeDue(data, item.card, agreed.toString())
                } else {
                    val tomorrow = item.today.plusDays(1).atTime(LocalTime.of(9, 0)).atZone(item.zone)
                    act(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, tomorrow.toInstant().toEpochMilli())
                }
            }
        }
        rebuild()
    }

    /** 說好了改天：直接改期限（不再叫模型讀日期）。 */
    private fun changeDue(data: MissyRepository, card: TodoCard, date: String) {
        busy = true
        launchBound {
            val result = data.changeTodoDue(
                card.todoId, date, null, false, card.revision, newMutationId(), card.dealId, card.draftId,
            )
            if (result is TodoDueWriteResult.Changed) data.refreshTodoAsks()
            if (repository() !== data) return@launchBound
            busy = false
            notice = when (result) {
                is TodoDueWriteResult.Changed -> null
                TodoDueWriteResult.Conflict -> "剛在別處改過，先顯示最新的"
                TodoDueWriteResult.Gone -> "這件待辦已經不在了"
                is TodoDueWriteResult.Failed -> result.message
            }
            if (result == TodoDueWriteResult.Conflict) refresh()
            rebuild()
        }
    }

    fun undo(todoId: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        notice = null
        val unsent = data.todoAskItems(listed, clock()).firstOrNull { it.card.todoId == todoId }?.unsentActionId
        if (unsent != null) cancel(unsent) else act(todoId, TodoActionKind.TODO_ACTION_KIND_ADD, null)
        rebuild()
    }

    fun confirmWon(dealId: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        val base = data.dealRevision(dealId) ?: return
        busy = true
        notice = null
        rebuild()
        launchBound {
            val result = data.changeDealStage(dealId, DealPhase.WON, base, newMutationId())
            if (result is DealWriteResult.Saved) data.refreshTodoAsks()
            if (repository() !== data) return@launchBound
            busy = false
            notice = when (result) {
                is DealWriteResult.Saved -> "已標成成交"
                is DealWriteResult.Conflict -> "剛在別處改過，先顯示最新的"
                is DealWriteResult.Failed -> result.message
            }
            rebuild()
        }
    }

    private fun newMutationId(): String = "cm_ask_" + UUID.randomUUID().toString().replace("-", "")
}
