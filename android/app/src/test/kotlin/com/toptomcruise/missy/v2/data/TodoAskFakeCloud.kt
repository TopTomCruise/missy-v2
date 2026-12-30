package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.ChangeDealStage
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoAskList
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.draft.PendingMutation

/**
 * 票 #543：提問就是待辦。待辦動作照 [FakeCloudApi] 套進假草稿，這一層只補雲端另外算的 `ask` 欄位
 * （結果文字、是否主動拿出來），規則本身由雲端測試把關。
 */
class TodoAskFakeCloud(val base: DealFakeCloud = DealFakeCloud()) : CloudApi by base {
    private val cloud get() = base.base
    var listCalls = 0
    /** 舊版雲端沒有這個端點。 */
    var oldCloud = false
    /** 雲端把階段推了之後寫進結果的那句話。 */
    var completeResult = "已記下完成，階段從「提案／報價」改為「議價」。"
    var completeNeedsWon = false
    private val before = mutableMapOf<String, TodoCard>()
    /** 沒有草稿的那件（只在商機快照裡）按復原時，雲端放回去的稍後時間。 */
    var restoredSnooze: com.google.protobuf.Timestamp? = null

    fun todo(todoId: String): TodoCard = cloud.draft!!.todosList.first { it.todoId == todoId }

    fun put(todo: TodoCard) {
        val draft = cloud.draft!!
        val index = draft.todosList.indexOfFirst { it.todoId == todo.todoId }
        cloud.draft = draft.toBuilder().apply { if (index < 0) addTodos(todo) else setTodos(index, todo) }.build()
    }

    override suspend fun changeDealStage(dealId: String, bodyJson: String): DealMutationResult {
        val request = ChangeDealStage.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val deal = base.deals.getValue(dealId)
        val updated = deal.toBuilder().setStage(request.stage).setRevision(deal.revision + 1).build()
        base.deals[dealId] = updated
        return DealMutationResult.newBuilder()
            .setReceipt(Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).setRevision(updated.revision))
            .setDeal(updated)
            .build()
    }

    override suspend fun listTodoAsks(): TodoAskList {
        listCalls++
        if (oldCloud) return TodoAskList.getDefaultInstance()
        val listed = cloud.draft?.todosList.orEmpty()
            .filter { it.hasAsk() || (it.state == TodoState.TODO_STATE_DONE && it.closeSource.suggestionId.startsWith("missy:")) }
        return TodoAskList.newBuilder().addAllTodos(listed).build()
    }

    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        if (mutation.route != MutationRoute.TODO_ACTION) return base.sendMutation(mutation)
        restoredSnooze?.let { until ->
            val todo = base.todos.getValue(mutation.entityId)
            base.todos[todo.todoId] = todo.toBuilder().setState(TodoState.TODO_STATE_ADDED).clearCloseSource()
                .setSnoozedUntil(until).setRevision(todo.revision + 1).build()
            return Receipt.newBuilder().setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).setRevision(todo.revision + 1).build()
        }
        val previous = todo(mutation.entityId)
        val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val receipt = base.sendMutation(mutation)
        if (receipt.status != ReceiptStatus.RECEIPT_STATUS_APPLIED) return receipt
        val now = todo(mutation.entityId)
        if (action.kind == TodoActionKind.TODO_ACTION_KIND_ADD) {
            val saved = before.remove(mutation.entityId)
            val restored = now.toBuilder().clearSnoozedUntil().clearCloseSource().setState(TodoState.TODO_STATE_ADDED)
            if (saved != null) {
                if (saved.hasDue()) restored.setDue(saved.due) else restored.clearDue()
                if (saved.hasAsk()) restored.setAsk(saved.ask.toBuilder().setResultText("已復原。"))
            }
            put(restored.build())
            return receipt
        }
        before[mutation.entityId] = previous
        val ask = now.ask.toBuilder()
        val next = now.toBuilder()
        when (action.kind) {
            TodoActionKind.TODO_ACTION_KIND_COMPLETE -> ask.setResultText(completeResult).setNeedsWonConfirm(completeNeedsWon)
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> ask.setResultText("好，以後不再拿出這件事。")
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> ask.setSurfacedDate("").setAwaitingTurn(true)
            TodoActionKind.TODO_ACTION_KIND_REPLY -> {
                ask.setResultText("好，改天再拿出來。").setSurfacedDate("")
                next.setDue(now.due.toBuilder().setDueDate(action.dueDate))
            }
            else -> Unit
        }
        if (now.hasAsk()) next.setAsk(ask)
        put(next.build())
        return receipt
    }
}
