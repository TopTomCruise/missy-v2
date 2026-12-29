package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.state.DEAL_UNDO_OFFLINE
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.data.state.createDealTodo
import com.toptomcruise.missy.v2.data.state.dealTodoRow
import com.toptomcruise.missy.v2.data.state.localDeal
import com.toptomcruise.missy.v2.data.state.localDeals
import com.toptomcruise.missy.v2.data.state.looseTodoRow
import com.toptomcruise.missy.v2.data.state.readChatTodo
import com.toptomcruise.missy.v2.data.state.refreshBrandDeals
import com.toptomcruise.missy.v2.data.state.TodoDueWriteResult
import com.toptomcruise.missy.v2.data.state.changeTodoDue
import com.toptomcruise.missy.v2.data.state.shownTodo
import com.toptomcruise.missy.v2.data.state.undoCreateTodo
import kotlinx.coroutines.CancellationException

/** 可以掛待辦的一案；[open]＝還沒成交、也沒丟掉。 */
internal data class TodoDealView(val dealId: String, val name: String, val open: Boolean)

/** 對話卡片看到的一件待辦現在的樣子（含 4 秒復原窗裡還沒送出的動作）。 */
internal data class SeenTodo(
    val text: String,
    val dueDate: String,
    val dealId: String,
    val dealName: String,
    val brandId: String,
    val done: Boolean,
    val dismissed: Boolean,
    /** 建立之後沒有人動過。 */
    val untouched: Boolean,
    /** 商機頁上那一列；完成、稍後中、移除的是 null。 */
    val row: DealTodoView?,
)

internal sealed interface TodoAddResult {
    data class Added(val todoId: String) : TodoAddResult
    data class Failed(val message: String) : TodoAddResult
}

internal sealed interface TodoUndoResult {
    data object Undone : TodoUndoResult
    /** 雲端說動過了。 */
    data object Touched : TodoUndoResult
    data class Failed(val message: String) : TodoUndoResult
}

/** 票 #375：商機待辦的新增與收回。 */
internal class DealTodoController(
    private val repository: () -> MissyRepository?,
    private val toSync: (MutationSyncUi) -> MutationSyncView,
) {
    /** 掛之前先重讀一次（別處剛開、剛成交的也算）。null＝沒讀到、手機上也沒有：不能當成一個都沒有。 */
    suspend fun dealsOf(brandId: String): List<TodoDealView>? {
        val data = repository() ?: return null
        val read = data.refreshBrandDeals(brandId)
        val local = data.localDeals(brandId)
        if (!read && local.isEmpty()) return null
        return local.map {
            val open = it.stage != DealStage.DEAL_STAGE_WON && it.stage != DealStage.DEAL_STAGE_LOST
            TodoDealView(it.dealId, it.shortName, open)
        }
    }

    fun dealName(dealId: String): String? = repository()?.localDeal(dealId)?.shortName

    /** [mutationId] 由那一句話算出，重送不會多建。 */
    suspend fun add(dealId: String, text: String, dueDate: String, mutationId: String): TodoAddResult {
        val data = repository() ?: return TodoAddResult.Failed(ADD_FAILED)
        return try {
            TodoAddResult.Added(data.createDealTodo(dealId, text, dueDate, mutationId).todoId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            TodoAddResult.Failed(error.message.ifBlank { ADD_FAILED })
        } catch (_: Exception) {
            TodoAddResult.Failed(ADD_FAILED)
        }
    }

    /** 票 #521：對話改期限；跟手動改期限走同一條端點，等雲端回執才改本機。 */
    suspend fun changeDue(
        todoId: String,
        dueDate: String,
        dueAtMs: Long?,
        clearDue: Boolean,
        baseRevision: Long,
        mutationId: String,
        dealId: String,
        draftId: String,
    ): TodoDueWriteResult {
        val data = repository() ?: return TodoDueWriteResult.Failed("現在不能改期限")
        return try {
            data.changeTodoDue(todoId, dueDate, dueAtMs, clearDue, baseRevision, mutationId, dealId, draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            TodoDueWriteResult.Failed(error.message.ifBlank { "沒有改成，請稍後再試" })
        } catch (_: Exception) {
            TodoDueWriteResult.Failed("沒有改成，請稍後再試")
        }
    }

    /** 票 #419：查詢拿出的那一筆手機沒有時跟雲端讀回來。 */
    suspend fun fetch(data: MissyRepository, dealId: String, draftId: String): CloudRead = data.readChatTodo(dealId, draftId)

    fun seen(todoId: String, nowMs: Long): SeenTodo? {
        val data = repository() ?: return null
        val todo: TodoCard = data.shownTodo(todoId) ?: return null
        val deal = data.localDeal(todo.dealId)
        val brandId = deal?.brandId.orEmpty()
        // 沒掛案子、或案子手機沒有（票 #419 查到的）：直接照這張卡畫。
        val row = if (deal == null) data.looseTodoRow(todoId, nowMs) else data.dealTodoRow(brandId, todo.dealId, todoId, nowMs)
        return SeenTodo(
            text = todo.text,
            dueDate = todo.due.dueDate,
            dealId = todo.dealId,
            dealName = deal?.shortName.orEmpty(),
            brandId = brandId,
            done = todo.state == TodoState.TODO_STATE_DONE,
            dismissed = todo.state == TodoState.TODO_STATE_DISMISSED,
            untouched = todo.state == TodoState.TODO_STATE_ADDED && todo.revision == 1L &&
                !todo.hasSnoozedUntil() && !data.hasPendingOnlineTodo(todoId),
            row = row?.takeUnless { it.done }?.let { dealTodoView(it, toSync) },
        )
    }

    suspend fun undo(todoId: String, removeDeal: Boolean): TodoUndoResult {
        val data = repository() ?: return TodoUndoResult.Failed(UNDO_FAILED)
        return try {
            data.undoCreateTodo(todoId, removeDeal)
            TodoUndoResult.Undone
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            when {
                error.status == 409 -> TodoUndoResult.Touched
                error.code == ApiException.CODE_NETWORK -> TodoUndoResult.Failed(DEAL_UNDO_OFFLINE)
                else -> TodoUndoResult.Failed(error.message.ifBlank { UNDO_FAILED })
            }
        } catch (_: Exception) {
            TodoUndoResult.Failed(UNDO_FAILED)
        }
    }

    private companion object {
        const val ADD_FAILED = "現在加不了，請稍後再試"
        const val UNDO_FAILED = "沒有復原，請稍後再按一次。"
    }
}
