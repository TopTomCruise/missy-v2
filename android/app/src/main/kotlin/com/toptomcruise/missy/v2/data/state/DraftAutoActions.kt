package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.AssignDraftTodoDeal
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.UndoDraftAutoActions
import com.toptomcruise.missy.v2.data.db.applyDraftAutoUndoResult
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import kotlinx.coroutines.CancellationException

/** 票 #508：復原 Missy 直接做的歸案或自動加入的待辦，只走連網、等雲端回覆才改本機。 */
sealed interface DraftAutoUndoOutcome {
    data class Applied(
        val draft: Draft,
        val keptTodoCount: Int,
        val keptCount: Int = keptTodoCount,
        val removedBrandId: String = "",
        val removedDealId: String = "",
    ) : DraftAutoUndoOutcome
    data class Conflict(val draft: Draft?) : DraftAutoUndoOutcome
    data class Failed(val message: String) : DraftAutoUndoOutcome
}

fun MissyRepository.draftAutoRevision(draftId: String): Long? =
    runCatching { vault.draft(draftId).revision }.getOrNull()

fun MissyRepository.draftAutoDealId(draftId: String): String? =
    runCatching { vault.draft(draftId).dealId }.getOrNull()?.takeIf { it.isNotBlank() }

suspend fun MissyRepository.refreshDealSnapshot(dealId: String): Boolean =
    deals?.refreshDeal(dealId) == true

/** 票 #510：改名成功後重新拉回草稿，讓標題與新建項目清單同時顯示新名稱。 */
suspend fun MissyRepository.refreshDraftAfterRename(draftId: String): Boolean =
    runCatching {
        val api = cloudApi ?: return@runCatching false
        val latest = api.getDraft(draftId)
        if (latest.draftId.isNotBlank()) {
            vault.transaction { vault.saveDraft(latest) }
            true
        } else {
            false
        }
    }.getOrDefault(false)

/** 票 #510：在相近候選卡直接點選既有品牌（沿用跨品牌搬移交易，不另建第二條路徑）。 */
fun MissyRepository.assignDraftToBrandOnline(draftId: String, brandId: String): String? =
    if (brandId.isBlank() || !connectivity.isOnlineNow()) null
    else deals?.startCrossBrand(draftId, brandId, "", allowSameBrand = true)

/**
 * 送出一次復原。[clientMutationId] 由呼叫端保留到有結果：回應遺失後同一個 id 重送回同一份結果。
 * 成功（或衝突拿到最新版）才把雲端回的完整草稿寫進本機；失敗一個字都不動。
 */
suspend fun MissyRepository.undoDraftAutoAction(
    draftId: String,
    scope: DraftAutoUndoScope,
    todoId: String,
    clientMutationId: String,
    itemId: String = "",
): DraftAutoUndoOutcome {
    if (!connectivity.isOnlineNow()) return DraftAutoUndoOutcome.Failed("沒有網路，連上後才能復原")
    val api = cloudApi ?: return DraftAutoUndoOutcome.Failed("這個版本的雲端還不能復原")
    val current = runCatching { vault.draft(draftId) }.getOrNull()
        ?: return DraftAutoUndoOutcome.Failed("這份草稿暫時打不開")
    val body = UndoDraftAutoActions.newBuilder()
        .setMutation(
            MutationRef.newBuilder()
                .setWorkspaceId(current.workspaceId.ifBlank { workspaceId })
                .setClientMutationId(clientMutationId)
                .setEntityId(draftId)
                .setBaseRevision(current.revision)
                .build(),
        )
        .setScope(scope)
        .apply {
            if (todoId.isNotBlank()) setTodoId(todoId)
            if (itemId.isNotBlank()) setItemId(itemId)
        }
        .build()
    return try {
        val result = api.undoDraftAutoActions(draftId, ProtoJson.write(body))
        val returned = result.draft
        when (result.receipt.status) {
            ReceiptStatus.RECEIPT_STATUS_APPLIED -> {
                vault.applyDraftAutoUndoResult(result, current.workspaceId.ifBlank { workspaceId }, current.revision)
                val kept = if (result.keptCount > 0) result.keptCount else result.keptTodoCount
                DraftAutoUndoOutcome.Applied(returned, result.keptTodoCount, kept, result.removedBrandId, result.removedDealId)
            }
            ReceiptStatus.RECEIPT_STATUS_CONFLICT -> {
                vault.applyDraftAutoUndoResult(result, current.workspaceId.ifBlank { workspaceId }, current.revision)
                DraftAutoUndoOutcome.Conflict(returned.takeIf { result.hasDraft() && it.draftId.isNotBlank() })
            }
            else -> DraftAutoUndoOutcome.Failed("沒有復原，再試一次")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        DraftAutoUndoOutcome.Failed(
            if (error.code == ApiException.CODE_NETWORK) "沒有網路，連上後才能復原"
            else error.message?.takeIf { it.isNotBlank() } ?: "沒有復原，再試一次",
        )
    } catch (_: Exception) {
        DraftAutoUndoOutcome.Failed("沒有復原，再試一次")
    }
}

/** 使用者回答「這件是哪個商機」：連網送出，成功才寫回雲端回來的完整草稿；失敗不動本機。 */
suspend fun MissyRepository.assignDraftTodoDeal(
    draftId: String,
    todoId: String,
    dealId: String,
    clientMutationId: String,
): DraftAutoUndoOutcome {
    if (!connectivity.isOnlineNow()) return DraftAutoUndoOutcome.Failed("沒有網路，連上後才能加入")
    val api = cloudApi ?: return DraftAutoUndoOutcome.Failed("這個版本的雲端還不能加入待辦")
    val current = runCatching { vault.draft(draftId) }.getOrNull()
        ?: return DraftAutoUndoOutcome.Failed("這份草稿暫時打不開")
    val body = AssignDraftTodoDeal.newBuilder()
        .setMutation(
            MutationRef.newBuilder()
                .setWorkspaceId(current.workspaceId.ifBlank { workspaceId })
                .setClientMutationId(clientMutationId)
                .setEntityId(draftId)
                .setBaseRevision(current.revision)
                .build(),
        )
        .setTodoId(todoId)
        .setDealId(dealId)
        .build()
    return try {
        val result = api.assignDraftTodoDeal(draftId, ProtoJson.write(body))
        val returned = result.draft
        when (result.receipt.status) {
            ReceiptStatus.RECEIPT_STATUS_APPLIED -> {
                if (result.hasDraft() && returned.draftId.isNotBlank() && returned.revision >= current.revision) {
                    vault.transaction { vault.saveDraft(returned) }
                }
                DraftAutoUndoOutcome.Applied(returned, 0)
            }
            ReceiptStatus.RECEIPT_STATUS_CONFLICT -> {
                if (result.hasDraft() && returned.draftId.isNotBlank() && returned.revision >= current.revision) {
                    vault.transaction { vault.saveDraft(returned) }
                }
                DraftAutoUndoOutcome.Conflict(returned.takeIf { result.hasDraft() && it.draftId.isNotBlank() })
            }
            else -> DraftAutoUndoOutcome.Failed("沒有加入，再試一次")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        DraftAutoUndoOutcome.Failed(
            if (error.code == ApiException.CODE_NETWORK) "沒有網路，連上後才能加入"
            else error.message?.takeIf { it.isNotBlank() } ?: "沒有加入，再試一次",
        )
    } catch (_: Exception) {
        DraftAutoUndoOutcome.Failed("沒有加入，再試一次")
    }
}
