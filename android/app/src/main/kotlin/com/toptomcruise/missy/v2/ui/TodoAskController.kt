package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatTodoAskAnswer
import com.toptomcruise.missy.v2.ChatTodoAskAnswerKind
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.TodoAskItem
import com.toptomcruise.missy.v2.data.state.TodoDueWriteResult
import com.toptomcruise.missy.v2.data.state.changeTodoDue
import com.toptomcruise.missy.v2.data.state.refreshTodoAsks
import com.toptomcruise.missy.v2.data.state.todoAskItems
import com.toptomcruise.missy.v2.data.state.todoAskQuoteSaid
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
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

    /**
     * 把提問卡填進對話紀錄記好的位置：同一件只畫最新那一張提問卡；打字回答的結果接在他那句話下面，
     * 只認那張卡之後最新的一次。位置在本機紀錄裡，重開 App 一樣。
     */
    fun mergeInto(base: ChatView): ChatView {
        val data = repository() ?: return base
        val logged = base.items.mapNotNull { it.askTodoId }.toSet()
        asked += logged
        val views = data.todoAskItems(listed, clock(), logged).mapNotNull(::view).associateBy { it.todoId }
        val question = mutableMapOf<String, Int>()
        val receipt = mutableMapOf<String, Int>()
        base.items.forEachIndexed { index, item ->
            val id = item.askTodoId ?: return@forEachIndexed
            (if (item.askReceipt) receipt else question)[id] = index
        }
        val typed = receipt.filter { (id, index) -> index > (question[id] ?: -1) }
        val items = base.items.mapIndexedNotNull { index, item ->
            val id = item.askTodoId ?: return@mapIndexedNotNull item
            val found = views[id] ?: return@mapIndexedNotNull null
            val view = found.copy(typedAnswer = id in typed, pressed = item.askPressed == found.answered?.name)
            val drawn = if (item.askReceipt) {
                typed[id] == index && (view.answered != null || view.resultText.isNotBlank())
            } else {
                question[id] == index
            }
            item.copy(ask = view).takeIf { drawn }
        }
        return base.copy(items = items, todoAsks = views.values.toList(), busy = base.busy || busy, notice = notice ?: base.notice)
    }

    fun refresh() {
        val data = repository() ?: return
        notice = null
        if (refreshing) return
        refreshing = true
        launchBound {
            try {
                // 離線拿不到新的也要排：對話裡出現過的照本機待辦畫。
                val todos = data.refreshTodoAsks()
                if (repository() !== data) return@launchBound
                if (todos != null) listed = todos
                val logged = data.chat.log.entries().mapNotNull { it.card?.takeIf { card -> card.kind == ChatCard.TODO_ASK }?.id }.toSet()
                val items = data.todoAskItems(listed, clock(), logged)
                val checked = items.map { it.card }
                    .filter { data.todoAskQuoteSaid(it.ask.quoteDraftId, it.ask.quote) }.map { it.todoId }.toSet()
                if (repository() !== data) return@launchBound
                said = checked
                asked += logged
                place(data, items)
                rebuild()
            } finally {
                if (repository() === data) refreshing = false
            }
        }
    }

    /** 第一次出現、或回答前又被重新拿出來（換了日子）的卡，接在對話最下面。 */
    private fun place(data: MissyRepository, items: List<TodoAskItem>) {
        val entries = data.chat.log.entries()
        items.forEach { item ->
            val view = view(item) ?: return@forEach
            val card = ChatCard(ChatCard.TODO_ASK, view.todoId)
            val key = "ask:${view.todoId}:" + item.card.ask.surfacedDate.ifEmpty { item.dueDate?.toString().orEmpty() }
            val last = entries.lastOrNull { it.card == card && it.state == ChatState.TODO_ASK_SHOWN }
            if (last == null || view.answered == null && last.id != key) {
                data.chat.log.add(ChatEntry(key, ChatKind.CARD, "", ChatState.TODO_ASK_SHOWN, card, createdAtMs = clock()))
            }
        }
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
            // 稍後時間到了、雲端還沒給當天名額：問過的照舊是「還沒」，沒問過的不拿出來。
            ask.awaitingTurn -> if (card.todoId in asked) TodoAskAnswer.NOT_YET else return null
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
            resultText = resultText(card, answered, item.snoozing),
            needsWonConfirm = ask.needsWonConfirm,
            canAct = item.actions.complete || item.actions.remove,
            canUndo = item.unsentActionId != null || item.actions.reopen || item.actions.add,
        )
    }

    private fun dueLabel(due: LocalDate, today: LocalDate): String {
        val days = ChronoUnit.DAYS.between(today, due)
        return when {
            days < 0 -> "逾期 ${numberWithUnit(-days, "天")}"
            days == 0L -> "今天到期"
            days == 1L -> "明天到期"
            else -> "${T1Format.date(due)}到期"
        }
    }

    private fun resultText(card: TodoCard, answered: TodoAskAnswer?, snoozing: Boolean): String = card.ask.resultText.ifBlank {
        when (answered) {
            TodoAskAnswer.DONE -> "已記下完成。"
            TodoAskAnswer.SKIP -> "好，以後不再拿出這件事。"
            TodoAskAnswer.NOT_YET -> if (snoozing) {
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
        val item = item(data, todoId) ?: return
        asked += todoId
        press(data, todoId, answer.name)
        data.chat.log.entries()
            .filter { it.state == ChatState.TODO_ASK_ANSWERED && it.card?.id == todoId }
            .forEach { data.chat.log.remove(it.id) }
        val date = agreedDate(item, "").takeIf { answer == TodoAskAnswer.NOT_YET }
        if (date == null) {
            queue(data, item, answer)
        } else {
            busy = true
            launchBound {
                val failure = changeDue(data, item.card, date)
                if (repository() !== data) return@launchBound
                busy = false
                notice = failure
                rebuild()
            }
        }
        rebuild()
    }

    /**
     * 打字回答（雲端認出他回了什麼）。[turn]＝他那句話的那一輪；同一格只做一次，重送照舊紀錄。
     * 做成了在那一輪接一張結果卡，沒做成照實說。
     */
    suspend fun answerTyped(turn: String, index: Int, wanted: ChatTodoAskAnswer) {
        val data = repository() ?: return
        val slot = "$turn:$index"
        if (data.chat.log.entry(slot) != null) return
        val answer = when (wanted.kind) {
            ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_DONE -> TodoAskAnswer.DONE
            ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_NOT_YET -> TodoAskAnswer.NOT_YET
            ChatTodoAskAnswerKind.CHAT_TODO_ASK_ANSWER_KIND_SKIP -> TodoAskAnswer.SKIP
            else -> return
        }
        val failure = perform(data, wanted.todoId, answer, wanted.dueDate)
        if (repository() !== data) return
        if (failure == null) {
            asked += wanted.todoId
            press(data, wanted.todoId, "")
            val card = ChatCard(ChatCard.TODO_ASK, wanted.todoId)
            data.chat.log.add(ChatEntry(slot, ChatKind.CARD, "", ChatState.TODO_ASK_ANSWERED, card, createdAtMs = clock()))
        } else {
            data.chat.log.add(ChatEntry(slot, ChatKind.MISSY, failure, ChatState.DONE, createdAtMs = clock()))
        }
        rebuild()
    }

    /** 在提問卡上按了哪顆鈕，記在那張卡的位置紀錄上；只有按過的才補按鈕字的泡泡。 */
    private fun press(data: MissyRepository, todoId: String, pressed: String) {
        val card = ChatCard(ChatCard.TODO_ASK, todoId)
        val shown = data.chat.log.entries().lastOrNull { it.card == card && it.state == ChatState.TODO_ASK_SHOWN } ?: return
        data.chat.log.update(shown.copy(actions = pressed))
    }

    /** 跟三顆鈕走同一條路；回 null＝做了，否則是要照實說的那句。 */
    private suspend fun perform(data: MissyRepository, todoId: String, answer: TodoAskAnswer, dueDate: String): String? {
        if (!online()) return "沒有網路，連上後再試"
        if (item(data, todoId) == null) {
            val todos = data.refreshTodoAsks() ?: return "沒有記成，連線後再跟我說一次。"
            if (repository() !== data) return HANDLED
            listed = todos
        }
        val item = item(data, todoId)?.takeIf { it.card.state == TodoState.TODO_STATE_ADDED } ?: return HANDLED
        val date = agreedDate(item, dueDate).takeIf { answer == TodoAskAnswer.NOT_YET }
        if (date != null) return changeDue(data, item.card, date)
        return "沒有記成：這件待辦還有動作在送，等一下再跟我說。".takeUnless { queue(data, item, answer) }
    }

    private fun item(data: MissyRepository, todoId: String): TodoAskItem? =
        data.todoAskItems(listed, clock()).firstOrNull { it.card.todoId == todoId }

    /** 「還沒」要改到哪天：他這次講的，沒講就用之前說好的；不在今天之後就沒有。 */
    private fun agreedDate(item: TodoAskItem, typedDate: String): String? =
        runCatching { LocalDate.parse(typedDate.ifEmpty { item.card.ask.notYetDueDate }) }.getOrNull()
            ?.takeIf { it.isAfter(item.today) }?.toString()

    /** 排進既有的待辦動作。直接叫資料層、不出快訊：卡片上已經有「復原」，同畫面不放第二顆。 */
    private fun queue(data: MissyRepository, item: TodoAskItem, answer: TodoAskAnswer): Boolean {
        val todoId = item.card.todoId
        return when (answer) {
            TodoAskAnswer.DONE -> data.completeTodo(todoId)
            TodoAskAnswer.SKIP -> data.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
            TodoAskAnswer.NOT_YET -> {
                val tomorrow = item.today.plusDays(1).atTime(LocalTime.of(9, 0)).atZone(item.zone)
                data.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, tomorrow.toInstant().toEpochMilli())
            }
        } != null
    }

    /** 說好了改天：直接改期限（不再叫模型讀日期）。回 null＝改好了。 */
    private suspend fun changeDue(data: MissyRepository, card: TodoCard, date: String): String? {
        val result = data.changeTodoDue(card.todoId, date, null, false, card.revision, newMutationId(), card.dealId, card.draftId)
        if (result is TodoDueWriteResult.Changed) data.refreshTodoAsks()
        if (result == TodoDueWriteResult.Conflict && repository() === data) refresh()
        return when (result) {
            is TodoDueWriteResult.Changed -> null
            TodoDueWriteResult.Conflict -> "剛在別處改過，先顯示最新的"
            TodoDueWriteResult.Gone -> "這件待辦已經不在了"
            is TodoDueWriteResult.Failed -> result.message
        }
    }

    fun undo(todoId: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        notice = null
        press(data, todoId, "")
        val unsent = data.todoAskItems(listed, clock()).firstOrNull { it.card.todoId == todoId }?.unsentActionId
        if (unsent != null) data.undo(unsent) else data.todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_ADD)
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

    private companion object {
        const val HANDLED = "這件待辦已經處理過了，沒有改。"
    }
}
