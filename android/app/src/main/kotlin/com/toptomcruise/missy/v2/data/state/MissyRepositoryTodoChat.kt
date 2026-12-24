package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.net.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** 票 #375：對話裡的待辦讀寫。卡片讀的就是商機頁那一份。 */
fun MissyRepository.localTodo(todoId: String): TodoCard? = vault.todo(todoId) ?: vault.snapshotTodo(todoId)

/** 查詢拿出的聯絡人記的是雲端 id；手機上那一筆有自己的 id（票 #419）。 */
fun MissyRepository.localContactId(cloudId: String): String? = vault.contactByCloudId(cloudId)?.id

/** 對話裡的待辦卡要跟著重畫的訊號：卡片寫回、4 秒復原窗開始與結束。 */
fun MissyRepository.todoChanges(): Flow<Unit> = merge(vault.allTodosFlow().map { }, editor.onlineRevision.map { })

/** 商機頁上的那一列；完成、稍後中、移除的不在裡面。 */
fun MissyRepository.dealTodoRow(brandId: String, dealId: String, todoId: String, nowMs: Long): DealTodoUi? =
    DealProjection.summaries(
        vault,
        brandId,
        nowMs,
        displayTodo = editor::displayTodo,
        todoActions = ::todoActions,
        todoSync = { id -> todoSync(id).takeIf { it != MutationSyncUi.Synced } },
    ).firstOrNull { it.dealId == dealId }?.todos?.firstOrNull { it.todoId == todoId }

/** 畫面上這張現在的樣子（含 4 秒復原窗裡還沒送出的動作）。 */
fun MissyRepository.shownTodo(todoId: String): TodoCard? = localTodo(todoId)?.let(editor::displayTodo)

/** 票 #419：查到的待辦掛的案子手機沒有（或沒掛案子）時的那一列；稍後中的回 null。 */
fun MissyRepository.looseTodoRow(todoId: String, nowMs: Long): DealTodoUi? {
    val shown = shownTodo(todoId) ?: return null
    val visible = TodoSnooze.visible(listOf(shown), nowMs).firstOrNull() ?: return null
    return DealProjection.todoRow(visible, ::todoActions) { id -> todoSync(id).takeIf { it != MutationSyncUi.Synced } }
}

/** 票 #419：查詢拿出的待辦或商機手機沒有時跟雲端讀回來。 */
suspend fun MissyRepository.readChatTodo(dealId: String, draftId: String): CloudRead = cloudRead {
    if (dealId.isEmpty()) {
        refreshDraft(draftId)
        true
    } else {
        checkNotNull(deals).refreshDeal(dealId)
    }
}

suspend fun MissyRepository.readChatDeal(dealId: String): CloudRead = cloudRead { checkNotNull(deals).refreshDeal(dealId) }

/** [block] 回 false＝還在送出；404 也算讀到了（就是沒有了）。 */
private inline fun cloudRead(block: () -> Boolean): CloudRead = try {
    if (block()) CloudRead.DONE else CloudRead.SENDING
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: ApiException) {
    if (error.status == 404) CloudRead.DONE else CloudRead.FAILED
} catch (_: Exception) {
    CloudRead.FAILED
}

suspend fun MissyRepository.createDealTodo(dealId: String, text: String, dueDate: String, mutationId: String): TodoCard {
    val coordinator = deals?.takeIf { connectivity.isOnlineNow() } ?: throw ApiException("network_unavailable", 0, "沒有網路")
    return coordinator.createTodo(workspaceId, dealId, text, dueDate, mutationId)
}

suspend fun MissyRepository.undoCreateTodo(todoId: String, removeDeal: Boolean) {
    val coordinator = deals?.takeIf { connectivity.isOnlineNow() } ?: throw ApiException("network_unavailable", 0, "沒有網路")
    coordinator.undoCreateTodo(todoId, removeDeal)
}
