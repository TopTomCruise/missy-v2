package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatTodoAdd
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.MissyRepository

/**
 * 票 #375：對話裡加待辦。待辦掛在商機上：只有一個進行中就掛那一個、多個讓他點、一個商機都沒有就先開
 * 「未命名商機」。寫入交給 [DealTodoController]，開商機走品牌頁同一個 [DealNameController]。
 */
internal class ChatTodos(
    repository: () -> MissyRepository?,
    brandNames: BrandNameController,
    private val names: DealNameController,
    private val todos: DealTodoController,
    private val clock: () -> Long,
) : ChatBrandChild<ChatTodoAdd>(repository, brandNames, clock) {
    override val states = ChatChildStates(
        card = ChatCard.TODO,
        sending = ChatState.TODO_SENDING,
        unconfirmed = ChatState.TODO_UNCONFIRMED,
        same = ChatState.TODO_DEAL_PICK,
        pick = ChatState.TODO_PICK,
        failed = ChatState.TODO_FAILED,
    )
    override val sameLabel = "開新的"
    override val pickVerb = "記在"

    override fun name(wanted: ChatTodoAdd): String = wanted.text
    override fun brandId(wanted: ChatTodoAdd): String = wanted.brandId
    override fun brandStep(wanted: ChatTodoAdd): Int? = wanted.brandActionIndex.takeIf { wanted.hasBrandActionIndex() }
    override fun withBrand(wanted: ChatTodoAdd, brandId: String): ChatTodoAdd = wanted.toBuilder().setBrandId(brandId).build()
    override fun action(wanted: ChatTodoAdd): ChatAction =
        ChatAction.newBuilder().setAction("todo.add").setTodoAdd(wanted).build()

    override fun wanted(action: ChatAction): ChatTodoAdd? = action.takeIf(ChatAction::hasTodoAdd)?.todoAdd

    override fun label(entry: ChatEntry): String? {
        if (entry.state != ChatState.TODO_DEAL_PICK) return super.label(entry)
        val wanted = pending(entry) ?: return null
        if (wanted.newDeal) return sameLabel
        return todos.dealName(wanted.dealId)?.let { "掛在「$it」" }
    }

    /** 這一件要掛的商機是同一句要開的、而那一步沒做成：回傳那一步的紀錄，讓它先重試。 */
    fun failedDealStep(data: MissyRepository, entry: ChatEntry): ChatEntry? {
        val wanted = pending(entry)?.takeIf { it.hasDealActionIndex() && it.dealId.isEmpty() } ?: return null
        val step = data.chat.log.entry("${entry.id.substringBefore(':')}:${wanted.dealActionIndex}")
        return step?.takeIf { it.state in DEAL_NOT_MADE }
    }

    override suspend fun make(data: MissyRepository, at: ChatChildAttempt, wanted: ChatTodoAdd) {
        // 送到一半被關掉：掛哪一案照上次記下的，不重新挑（順手開的那個才認得出來）。
        val before = if (at.sent) data.chat.log.entry(at.slot)?.let(::pending) else null
        var target = if (before != null && (before.dealId.isNotEmpty() || before.newDeal)) {
            wanted.toBuilder().setDealId(before.dealId).setNewDeal(before.newDeal).build()
        } else {
            wanted
        }
        if (target.dealId.isEmpty() && !target.newDeal) target = choose(data, at, target) ?: return
        // 同一句已經順手開過的（兩件各按一次再試、各按「開新的」）就掛那一個。
        if (target.dealId.isEmpty()) alreadyOpened(data, at)?.let { target = on(target, it) }
        markSending(data, at, target.text, target)
        if (target.dealId.isEmpty()) {
            val opened = names.createFromChat(at.brandId, UNNAMED_DEAL_NAME, "cm_deal_auto_${at.userId}_${at.index}")
            if (repository() !== data) return
            if (opened !is DealWriteResult.Saved) {
                val why = (opened as? DealWriteResult.Failed)?.message ?: DealWriteResult.CREATE_FAILED
                notMade(data, at, target.text, why, target)
                return
            }
            target = target.toBuilder().setDealId(opened.deal.dealId).build()
            markSending(data, at, target.text, target)
        }
        val result = todos.add(target.dealId, target.text, target.dueDate, "cm_todo_${at.userId}_${at.index}")
        if (repository() !== data) return
        when (result) {
            is TodoAddResult.Failed -> notMade(data, at, target.text, result.message, target)
            is TodoAddResult.Added -> {
                val opened = if (target.newDeal && opener(data, at.userId, target.dealId) == null) OPENED_DEAL else ""
                put(data, at.slot, ChatKind.CARD, createdText(data, at) + opened, ChatState.TODO_CREATED, result.todoId, plan(target))
                settle(data, at, target.text)
            }
        }
    }

    /** 決定掛哪一案；回 null＝這次不往下做（列出來等他點，或同一句的商機還沒開好）。 */
    private suspend fun choose(data: MissyRepository, at: ChatChildAttempt, wanted: ChatTodoAdd): ChatTodoAdd? {
        if (wanted.hasDealActionIndex()) {
            val id = "${at.userId}:${wanted.dealActionIndex}"
            val step = listOf(id, "$id:ok").mapNotNull(data.chat.log::entry)
            step.firstOrNull { it.state in DEAL_MADE }?.card?.id?.let { return on(wanted, it) }
            if (step.any { it.state in DEAL_NOT_MADE }) {
                put(data, at.slot, ChatKind.MISSY, "「${wanted.text}」還沒加：商機還沒開好。", states.failed, null, plan(wanted))
                return null
            }
        }
        val deals = todos.dealsOf(at.brandId)
        if (repository() !== data) return null
        if (deals == null) {
            notMade(data, at, wanted.text, DEALS_UNREAD, wanted)
            return null
        }
        if (wanted.dealName.isNotBlank()) {
            deals.singleOrNull { sameDealName(it.name, wanted.dealName) }?.let { return on(wanted, it.dealId) }
        }
        // 這一則前面的待辦順手開過的，接著掛同一個。
        opener(data, at.userId, deals.map { it.dealId })?.let { return on(wanted, it).toBuilder().setNewDeal(true).build() }
        if (deals.isEmpty()) return wanted.toBuilder().setNewDeal(true).build()
        val open = deals.filter { it.open }
        if (open.size == 1 && wanted.dealName.isBlank()) return on(wanted, open.single().dealId)
        ask(data, at, wanted, open.ifEmpty { deals }, offerNew = open.isEmpty())
        return null
    }

    private fun on(wanted: ChatTodoAdd, dealId: String): ChatTodoAdd = wanted.toBuilder().setDealId(dealId).build()

    /** 列出可以掛的案子；只剩成交、沒成交的舊案時，多一顆「開新的」。 */
    private fun ask(data: MissyRepository, at: ChatChildAttempt, wanted: ChatTodoAdd, choices: List<TodoDealView>, offerNew: Boolean) {
        val asked = choices.map { on(wanted, it.dealId) } +
            if (offerNew) listOf(wanted.toBuilder().setNewDeal(true).build()) else emptyList()
        asked.forEachIndexed { position, choice ->
            if (position == 0) {
                put(data, at.slot, ChatKind.MISSY, "「${wanted.text}」要掛在哪個商機？", states.same, null, plan(choice))
            } else {
                add(data, "${at.step}:deal$position", ChatKind.MISSY, "", states.same, null, plan(choice))
            }
        }
    }

    /** 這一則裡順手開了 [dealId] 的那一張待辦卡。 */
    private fun opener(data: MissyRepository, userId: String, dealId: String): ChatEntry? = made(data, userId)
        .firstOrNull { pending(it)?.let { wanted -> wanted.newDeal && wanted.dealId == dealId } == true }

    private fun opener(data: MissyRepository, userId: String, dealIds: List<String>): String? = made(data, userId)
        .mapNotNull { pending(it) }
        .firstOrNull { it.newDeal && it.dealId in dealIds }
        ?.dealId

    /** 這一則替這一家順手開、現在還在的那一案（不管那件待辦最後有沒有加成）。 */
    private fun alreadyOpened(data: MissyRepository, at: ChatChildAttempt): String? = data.chat.log.entries()
        .filter { it.id.startsWith("${at.userId}:") }
        .mapNotNull(::pending)
        .firstOrNull { it.newDeal && it.dealId.isNotEmpty() && it.brandId == at.brandId && todos.dealName(it.dealId) != null }
        ?.dealId

    private fun made(data: MissyRepository, userId: String): List<ChatEntry> = data.chat.log.entries()
        .filter { it.id.startsWith("$userId:") && it.card?.kind == ChatCard.TODO }

    fun card(data: MissyRepository, entry: ChatEntry): ChatTodoCardView? {
        val id = entry.card?.takeIf { it.kind == ChatCard.TODO }?.id ?: return null
        val wanted = pending(entry)
        val seen = todos.seen(id, clock())
        // 順手開的那一案畫在開它的那張卡上（點名稱改名）。
        val auto = wanted?.takeIf { it.newDeal && opener(data, entry.id.substringBefore(':'), it.dealId)?.id == entry.id }
        val deal = auto?.let { names.seen(it.dealId, clock()) }
        if (entry.state == ChatState.TODO_UNDONE) {
            val kept = wanted?.takeIf { it.newDeal }?.let { todos.dealName(it.dealId) }
            val note = kept?.let { "待辦收回了；「$it」還留著。" } ?: "已復原"
            return ChatTodoCardView(id, note = note)
        }
        if (seen == null) return ChatTodoCardView(id, note = "已刪除")
        return ChatTodoCardView(
            todoId = id,
            brandId = seen.brandId,
            dealName = seen.dealName,
            row = seen.row,
            deal = deal?.row?.let { ChatDealCardView(auto.dealId, deal.brandId, it) },
            note = when {
                seen.done -> "「${seen.text}」已完成。"
                seen.dismissed -> "「${seen.text}」已移除。"
                seen.row == null -> "「${seen.text}」稍後再看。"
                entry.state == ChatState.TODO_KEPT -> "你改過「${seen.text}」了，留著沒收回。"
                else -> null
            },
            canUndo = entry.state == ChatState.TODO_CREATED && seen.row != null,
        )
    }

    /** 「復原」：建立之後沒人動過才收回；順手開的商機沒人動過就一起收掉。回傳要跟使用者說的話。 */
    suspend fun undo(data: MissyRepository, entry: ChatEntry): String? {
        val id = entry.card?.id ?: return null
        val wanted = pending(entry) ?: return null
        val seen = todos.seen(id, clock())
        if (seen != null && (!seen.untouched || seen.text != wanted.text || seen.dueDate != wanted.dueDate)) {
            data.chat.log.update(entry.copy(state = ChatState.TODO_KEPT))
            return null
        }
        val result = todos.undo(id, removeDeal = wanted.newDeal)
        if (repository() !== data) return null
        when (result) {
            TodoUndoResult.Undone -> data.chat.log.update(entry.copy(state = ChatState.TODO_UNDONE))
            TodoUndoResult.Touched -> data.chat.log.update(entry.copy(state = ChatState.TODO_KEPT))
            is TodoUndoResult.Failed -> return result.message
        }
        return null
    }

    private fun sameDealName(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

    private companion object {
        const val OPENED_DEAL = "先開了一個「$UNNAMED_DEAL_NAME」。"
        const val DEALS_UNREAD = "現在讀不到這家的商機"
        val DEAL_MADE = setOf(ChatState.DEAL_CREATED, ChatState.DEAL_RENAMED_UNNAMED)
        val DEAL_NOT_MADE = setOf(ChatState.DEAL_FAILED, ChatState.DEAL_UNCONFIRMED)
    }
}

/** [row] 是 null＝只寫 [note]。[deal]＝這一則順手開的那一案。 */
data class ChatTodoCardView(
    val todoId: String,
    val brandId: String = "",
    val dealName: String = "",
    val row: DealTodoView? = null,
    val deal: ChatDealCardView? = null,
    val note: String? = null,
    val canUndo: Boolean = false,
)
