package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DealActionCheck
import com.toptomcruise.missy.v2.DealProgress
import com.toptomcruise.missy.v2.DealProgressDecision
import com.toptomcruise.missy.v2.DealProgressMutationResult
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DecideDealProgressCandidate
import com.toptomcruise.missy.v2.DismissDealStageSuggestion
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SetDealProgress
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.db.saveDealProgress
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import kotlin.coroutines.cancellation.CancellationException

/** 一項要改成什麼。 */
sealed interface ProgressChange {
    /** [restore]：復原剛剛的取消，完成日期沿用原本的。 */
    data class Check(val done: Boolean, val note: String, val restore: Boolean = false) : ProgressChange
    data class Term(val value: DealTermValue) : ProgressChange
    data object Clear : ProgressChange
}

sealed interface ProgressWriteResult {
    data class Saved(val progress: DealProgress) : ProgressWriteResult
    /** 版本對不上，雲端沒改；帶現在的樣子。 */
    data class Conflict(val progress: DealProgress) : ProgressWriteResult
    data class Failed(val message: String) : ProgressWriteResult
}

/** 推進清單的寫入（票 #413）：只走連網；雲端回來的值寫進商機快照。 */
class DealProgressWrites(private val vault: Vault, private val api: CloudApi, private val workspaceId: String) {
    /** [baseRevision] 是那一項的版本（沒動過是 0）。 */
    suspend fun set(dealId: String, itemId: String, change: ProgressChange, baseRevision: Long, clientMutationId: String): ProgressWriteResult {
        val body = SetDealProgress.newBuilder()
            .setMutation(mutation(dealId, baseRevision, clientMutationId))
            .setItemId(itemId)
            .apply {
                when (change) {
                    is ProgressChange.Check ->
                        setCheck(DealActionCheck.newBuilder().setDone(change.done).setNote(change.note).setRestore(change.restore))
                    is ProgressChange.Term -> setTerm(change.value)
                    ProgressChange.Clear -> setClear(true)
                }
            }
            .build()
        return write(dealId) { api.setDealProgress(dealId, ProtoJson.write(body)) }
    }

    /** 按掉階段建議；[completedIds] 是畫面上看到完成的項目。 */
    suspend fun dismiss(dealId: String, completedIds: List<String>, baseRevision: Long, clientMutationId: String): ProgressWriteResult {
        val body = DismissDealStageSuggestion.newBuilder()
            .setMutation(mutation(dealId, baseRevision, clientMutationId))
            .addAllCompletedItemIds(completedIds)
            .build()
        return write(dealId) { api.dismissDealStageSuggestion(dealId, ProtoJson.write(body)) }
    }

    /** 草稿建議的確認、不採用、留目前、復原。[baseRevision] 是那一項目前的版本。 */
    suspend fun decide(
        dealId: String,
        draftId: String,
        itemId: String,
        decision: DealProgressDecision,
        baseRevision: Long,
        clientMutationId: String,
    ): ProgressWriteResult {
        val body = DecideDealProgressCandidate.newBuilder()
            .setMutation(mutation(dealId, baseRevision, clientMutationId))
            .setDraftId(draftId)
            .setItemId(itemId)
            .setDecision(decision)
            .build()
        return write(dealId) { api.decideDealProgressCandidate(dealId, ProtoJson.write(body)) }
    }

    private fun mutation(dealId: String, baseRevision: Long, clientMutationId: String): MutationRef =
        MutationRef.newBuilder()
            .setWorkspaceId(workspaceId)
            .setClientMutationId(clientMutationId)
            .setEntityId(dealId)
            .setBaseRevision(baseRevision)
            .build()

    private suspend fun write(dealId: String, send: suspend () -> DealProgressMutationResult): ProgressWriteResult {
        val result = try {
            send()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ApiException) {
            // 雲端還沒部署這一版時照它的話說，不寫成「再試一次」。
            return ProgressWriteResult.Failed(failure.message?.takeIf { failure.code == "unsupported_action" } ?: FAILED)
        } catch (_: Exception) {
            return ProgressWriteResult.Failed(FAILED)
        }
        val status = result.receipt.status
        val applied = status == ReceiptStatus.RECEIPT_STATUS_APPLIED
        if (!result.hasProgress() || !applied && status != ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            return ProgressWriteResult.Failed(FAILED)
        }
        vault.saveDealProgress(dealId, result.progress)
        return if (applied) ProgressWriteResult.Saved(result.progress) else ProgressWriteResult.Conflict(result.progress)
    }

    private companion object {
        const val FAILED = "推進清單沒有改成，再試一次"
    }
}
