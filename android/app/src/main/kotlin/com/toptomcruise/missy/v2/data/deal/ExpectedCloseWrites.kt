package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DecideExpectedCloseSuggestion
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseMutationResult
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SetExpectedClose
import com.toptomcruise.missy.v2.UndoExpectedClose
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.db.saveExpectedClose
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import kotlin.coroutines.cancellation.CancellationException

sealed interface CloseWriteResult {
    data class Saved(val close: ExpectedClose) : CloseWriteResult
    /** 版本對不上，雲端沒改；帶現在的樣子。 */
    data class Conflict(val close: ExpectedClose) : CloseWriteResult
    data class Failed(val message: String) : CloseWriteResult
}

/** 預期成交日的寫入（票 #412）：只走連網；雲端回來的值寫進商機快照。 */
class ExpectedCloseWrites(private val vault: Vault, private val api: CloudApi, private val workspaceId: String) {
    /** [date] 是 YYYY-MM-DD；空字串＝清除。 */
    suspend fun set(dealId: String, date: String, baseRevision: Long, clientMutationId: String): CloseWriteResult {
        val body = SetExpectedClose.newBuilder().setMutation(mutation(dealId, baseRevision, clientMutationId)).setDate(date).build()
        return write(dealId, SAVE_FAILED) { api.setExpectedClose(dealId, ProtoJson.write(body)) }
    }

    /** 撤掉 [baseRevision] 那一次改動；之後別處改過就會撞版本。 */
    suspend fun undo(dealId: String, baseRevision: Long, clientMutationId: String): CloseWriteResult {
        val body = UndoExpectedClose.newBuilder().setMutation(mutation(dealId, baseRevision, clientMutationId)).build()
        return write(dealId, UNDO_FAILED) { api.undoExpectedClose(dealId, ProtoJson.write(body)) }
    }

    /** 「改用」或「略過」畫面上那個建議；[draftId] 是它的依據。 */
    suspend fun decide(
        dealId: String,
        draftId: String,
        adopt: Boolean,
        baseRevision: Long,
        clientMutationId: String,
    ): CloseWriteResult {
        val body = DecideExpectedCloseSuggestion.newBuilder()
            .setMutation(mutation(dealId, baseRevision, clientMutationId))
            .setDraftId(draftId)
            .setAdopt(adopt)
            .build()
        return write(dealId, SAVE_FAILED) { api.decideExpectedClose(dealId, ProtoJson.write(body)) }
    }

    private fun mutation(dealId: String, baseRevision: Long, clientMutationId: String): MutationRef =
        MutationRef.newBuilder()
            .setWorkspaceId(workspaceId)
            .setClientMutationId(clientMutationId)
            .setEntityId(dealId)
            .setBaseRevision(baseRevision)
            .build()

    private suspend fun write(dealId: String, failed: String, send: suspend () -> ExpectedCloseMutationResult): CloseWriteResult {
        val result = try {
            send()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ApiException) {
            // 雲端還沒部署這一版時照它的話說，不寫成「再試一次」。
            return CloseWriteResult.Failed(failure.message?.takeIf { failure.code == "unsupported_action" } ?: failed)
        } catch (_: Exception) {
            return CloseWriteResult.Failed(failed)
        }
        val status = result.receipt.status
        val applied = status == ReceiptStatus.RECEIPT_STATUS_APPLIED
        if (!result.hasExpectedClose() || !applied && status != ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            return CloseWriteResult.Failed(failed)
        }
        vault.saveExpectedClose(dealId, result.expectedClose, result.autoActionsList)
        return if (applied) CloseWriteResult.Saved(result.expectedClose) else CloseWriteResult.Conflict(result.expectedClose)
    }

    private companion object {
        const val SAVE_FAILED = "預期成交日沒有改成，再試一次"
        const val UNDO_FAILED = "沒有復原，請看目前的日期"
    }
}
