package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.ChatSource
import com.toptomcruise.missy.v2.ChatSourceKind
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.Mutations
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.timeline.hiddenRecordings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.withContext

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

/** 票 #421：手機上標成私人或略過的錄音；那幾場的內容不再拿出來。 */
fun MissyRepository.chatHiddenRecordings(): Set<String> = hiddenRecordings(vault)

/** 票 #540：查 MEDDIC 出處對應的 `(facetKey, 自訂欄位名)`；同一份草稿／快照只讀一次，本機還沒有的不回傳。 */
fun MissyRepository.chatMeddicFacets(sources: List<ChatSource>): Map<String, Pair<String, String?>> {
    val meddic = sources.filter { it.kind == ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC }
    if (meddic.isEmpty()) return emptyMap()
    val drafts = mutableMapOf<String, Draft?>()
    val snapshots = mutableMapOf<String, DealSnapshot?>()
    val found = mutableMapOf<String, Pair<String, String?>>()
    for (source in meddic) {
        if (source.id in found) continue
        val draft = if (source.draftId.isNotEmpty()) {
            drafts.getOrPut(source.draftId) { runCatching { vault.draft(source.draftId) }.getOrNull() }
        } else {
            null
        }
        val fromDraft = draft?.evidenceList?.firstOrNull { it.evidenceId == source.id }?.facetKey
        val facetKey = fromDraft ?: if (source.dealId.isNotEmpty()) {
            snapshots.getOrPut(source.dealId) { runCatching { vault.dealSnapshot(source.dealId) }.getOrNull() }
                ?.meddicList?.firstOrNull { it.evidence.evidenceId == source.id }?.evidence?.facetKey
        } else {
            null
        }
        if (facetKey.isNullOrBlank()) continue
        val customLabel = draft?.framework?.facetsList?.firstOrNull { it.key == facetKey }?.label?.takeIf { it.isNotBlank() }
        found[source.id] = facetKey to customLabel
    }
    return found
}

private val FROM_MEETING = setOf(
    ChatSourceKind.CHAT_SOURCE_KIND_MEETING,
    ChatSourceKind.CHAT_SOURCE_KIND_PENDING,
    ChatSourceKind.CHAT_SOURCE_KIND_MEDDIC,
)

/**
 * 票 #421：出處那一筆還在不在。連得上就先跟雲端讀一次；讀不到就看手機上那一份，手機上也沒有就下不了結論（null）。
 */
suspend fun MissyRepository.chatSourceThere(source: ChatSource): Boolean? {
    val fromDeal = source.dealId.isNotEmpty() && source.kind !in FROM_MEETING
    var fresh = false
    if (connectivity.isOnlineNow()) {
        try {
            fresh = if (fromDeal) {
                checkNotNull(deals).refreshDeal(source.dealId)
            } else {
                refreshDraft(source.draftId)
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.status == 404) return false
        } catch (_: Exception) {
            // 讀不到就看手機上那一份。
        }
    }
    val here = withContext(Dispatchers.IO) { holds(source) }
    return if (here) true else if (fresh) false else null
}

private fun MissyRepository.holds(source: ChatSource): Boolean {
    fun snapshot() = vault.dealSnapshot(source.dealId)
    return when (source.kind) {
        ChatSourceKind.CHAT_SOURCE_KIND_NOTE -> snapshot()?.notesList?.any { it.noteId == source.id } == true
        ChatSourceKind.CHAT_SOURCE_KIND_UPDATE -> snapshot()?.appliedUpdatesList?.any { it.suggestionId == source.id } == true
        ChatSourceKind.CHAT_SOURCE_KIND_FACT ->
            if (source.dealId.isEmpty()) canOpenDraft(source.draftId) else snapshot()?.factsList?.any { it.brandFactId == source.id } == true
        ChatSourceKind.CHAT_SOURCE_KIND_DEAL -> snapshot() != null
        ChatSourceKind.CHAT_SOURCE_KIND_TODO -> shownTodo(source.id)?.let { it.state != TodoState.TODO_STATE_DISMISSED } == true
        else -> source.kind in FROM_MEETING && canOpenDraft(source.draftId)
    }
}

suspend fun MissyRepository.createDealTodo(dealId: String, text: String, dueDate: String, mutationId: String): TodoCard {
    val coordinator = deals?.takeIf { connectivity.isOnlineNow() } ?: throw ApiException("network_unavailable", 0, "沒有網路")
    return coordinator.createTodo(workspaceId, dealId, text, dueDate, mutationId)
}

suspend fun MissyRepository.undoCreateTodo(todoId: String, removeDeal: Boolean) {
    val coordinator = deals?.takeIf { connectivity.isOnlineNow() } ?: throw ApiException("network_unavailable", 0, "沒有網路")
    coordinator.undoCreateTodo(todoId, removeDeal)
}


/** 票 #521：對話改待辦期限的結果；只走連網、等雲端回執才改本機。 */
sealed interface TodoDueWriteResult {
    data class Changed(val revision: Long) : TodoDueWriteResult
    /** 雲端說版號對不上或已完成／移除：本機不蓋掉，補讀最新。 */
    data object Conflict : TodoDueWriteResult
    data object Gone : TodoDueWriteResult
    data class Failed(val message: String) : TodoDueWriteResult
}

/**
 * 票 #521：跟手動改期限同一條端點（POST /v1/todos/:todoId/actions 的 REPLY，帶已讀懂的 due_date／due_at／clear_due）。
 * 同一個 clientMutationId 重送只生效一次；雲端回版本衝突就不寫本機，先補讀最新。
 */
suspend fun MissyRepository.changeTodoDue(
    todoId: String,
    dueDate: String,
    dueAtMs: Long?,
    clearDue: Boolean,
    baseRevision: Long,
    clientMutationId: String,
    dealId: String,
    draftId: String,
): TodoDueWriteResult {
    if (!connectivity.isOnlineNow()) return TodoDueWriteResult.Failed("沒有網路，沒有改期限")
    if (hasPendingOnlineTodo(todoId) || hasUnsyncedTodoMutation(todoId)) {
        return TodoDueWriteResult.Failed("這件待辦還有修改在送出，先等它完成再改。")
    }
    val api = cloudApi ?: return TodoDueWriteResult.Failed("現在不能改期限")
    val action = TodoAction.newBuilder()
        .setMutation(Mutations.ref(workspaceId, clientMutationId, todoId, baseRevision))
        .setKind(TodoActionKind.TODO_ACTION_KIND_REPLY)
    if (clearDue) {
        action.setClearDue(true)
    } else if (dueAtMs != null) {
        action.setDueAt(timestampFromEpochMillis(dueAtMs))
    } else {
        action.setDueDate(dueDate)
        action.setReplyText("改到 $dueDate")
    }
    val outbound = PendingMutation(
        clientMutationId = clientMutationId,
        entityId = todoId,
        route = MutationRoute.TODO_ACTION,
        bodyJson = ProtoJson.write(action.build()),
        baseRevision = baseRevision,
    )
    val receipt = try {
        api.sendMutation(outbound)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        if (error.status == 404 || error.code == "not_found") return TodoDueWriteResult.Gone
        return TodoDueWriteResult.Failed(error.message.ifBlank { "沒有改成，請稍後再試" })
    } catch (_: Exception) {
        return TodoDueWriteResult.Failed("沒有改成，請稍後再試")
    }
    return when (receipt.status) {
        ReceiptStatus.RECEIPT_STATUS_APPLIED -> {
            applyChatTodoDue(todoId, dueDate, dueAtMs, clearDue, receipt.revision)
            if (localTodo(todoId) == null) refreshChatTodoSource(dealId, draftId)
            TodoDueWriteResult.Changed(receipt.revision)
        }
        ReceiptStatus.RECEIPT_STATUS_CONFLICT -> {
            refreshChatTodoSource(dealId, draftId)
            TodoDueWriteResult.Conflict
        }
        else -> TodoDueWriteResult.Failed("沒有改成，請稍後再試")
    }
}

private fun MissyRepository.applyChatTodoDue(todoId: String, dueDate: String, dueAtMs: Long?, clearDue: Boolean, revision: Long) {
    val current = localTodo(todoId) ?: return
    // 補拉或別台已經先寫到更新的版號：不拿舊回執蓋掉。
    if (revision < current.revision) return
    val due = TodoDue.newBuilder()
        .setState(if (clearDue) TodoDueState.TODO_DUE_STATE_PENDING else TodoDueState.TODO_DUE_STATE_FIXED)
        .setSource(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
    if (!clearDue) {
        if (dueAtMs != null) due.setDueAt(timestampFromEpochMillis(dueAtMs))
        else if (dueDate.isNotBlank()) due.setDueDate(dueDate)
    }
    val updated = current.toBuilder().setDue(due).setRevision(revision).build()
    vault.saveTodo(updated)
    vault.saveSnapshotTodo(updated)
}

private suspend fun MissyRepository.refreshChatTodoSource(dealId: String, draftId: String) {
    runCatching {
        if (dealId.isNotBlank()) deals?.refreshDeal(dealId)
        else if (draftId.isNotBlank()) refreshDraft(draftId)
    }
}
