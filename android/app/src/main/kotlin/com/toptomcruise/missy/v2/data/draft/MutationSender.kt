package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.appliedAtOrNull
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock

data class FlushResult(
    val sent: Int,
    val pending: Int,
    val earliestDueInMs: Long?,
    /**
     * 上游暫時失敗（失聯、5xx）：同一個 client_mutation_id 可重送，交給 WorkManager 指數退避，
     * 不要用 0 延遲立刻重排自己。
     */
    val retryWithBackoff: Boolean = false,
)

/**
 * 待決 mutation 的送出端：4 秒窗內不送（UndoWindow），送出時帶 client_mutation_id，
 * 回執存本機後才刪佇列；同一個 id 重放時雲端回同一張回執，這裡再存一次也不會讓版本前進兩次。
 *
 * 被拒絕（4xx 或版本衝突回執）的變更不刪：使用者的字與 preimage 留著、標成 REJECTED，
 * 由使用者決定「用新內容再送一次」或「放棄，回到雲端版本」；這裡不自動重送。
 */
class MutationSender(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock = Clock.System,
    private val onReceipt: suspend (PendingMutation, Receipt) -> Unit = { _, _ -> },
    /** 被拒絕：參數是那一筆與伺服器知道的版本（衝突回執的 revision，不然就是送出的 base）。 */
    private val onRejected: suspend (PendingMutation, Long) -> Unit = { _, _ -> },
) {
    suspend fun flush(): FlushResult {
        val now = clock.nowMs()
        var sent = 0
        var retryWithBackoff = false
        // 5xx 只停同一個實體後面的變更（同一實體的版本是串聯的），其他實體照送；斷網才整批停。
        val stoppedEntities = mutableSetOf<String>()
        for (queued in vault.mutations()) {
            if (queued.status != MutationStatus.PENDING) continue
            if (queued.entityId in stoppedEntities) continue
            // 前一筆的結果可能剛把這一筆重新排過版本；送之前重讀，不用佇列開始時的舊基底。
            val mutation = vault.mutation(queued.clientMutationId) ?: continue
            if (mutation.status != MutationStatus.PENDING) continue
            if (mutation.notBefore > now) continue
            val older = vault.mutationsForEntity(mutation.entityId).takeWhile { it.clientMutationId != mutation.clientMutationId }
            val receipt = try {
                api.sendMutation(mutation)
            } catch (error: ApiException) {
                if (error.isUnauthorized) throw error
                vault.noteMutationAttempt(mutation.clientMutationId, mutation.attempts + 1, error.code)
                if (error.retryable) {
                    // 失聯或 5xx：同一個 id 原封不動留著重送，最後只會落一筆（伺服器冪等）。
                    retryWithBackoff = true
                    if (error.code == ApiException.CODE_NETWORK) break
                    stoppedEntities += mutation.entityId
                    continue
                }
                // 4xx：伺服器明確拒絕，重送同一個內容不會成功。保留使用者的輸入，標成被拒絕。
                // 先落地待補拉記號，onRejected 的 GET 取消或失敗後還能由 Worker／開 App 補完。
                vault.rejectMutation(mutation.clientMutationId, error.code)
                vault.markDraftNeedsRefresh(mutation)
                onRejected(mutation, mutation.baseRevision)
                continue
            }
            vault.insertReceipt(
                id = mutation.clientMutationId,
                receiptJson = ProtoJson.write(receipt),
                status = receipt.status.name,
                revision = receipt.revision,
                appliedAt = receipt.appliedAtOrNull?.let { it.seconds * 1000 } ?: clock.nowMs(),
            )
            if (receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
                // 版本衝突也是拒絕：留著等使用者決定，不自動用新版本重送。
                vault.rejectMutation(mutation.clientMutationId, MutationRejection.CODE_CONFLICT)
                vault.markDraftNeedsRefresh(mutation)
                onRejected(mutation, receipt.revision)
                continue
            }
            vault.deleteSupersededRejections(older, mutation.kind, mutation.field)
            vault.deleteMutation(mutation.clientMutationId)
            sent++
            onReceipt(mutation, receipt)
        }
        return FlushResult(sent, pendingCount(), earliestDueInMs(), retryWithBackoff)
    }

    /** 只算還要送的；被拒絕的等使用者決定，不算 pending（不該讓 worker 一直退避）。 */
    fun pendingCount(): Int = vault.mutations().count { it.status == MutationStatus.PENDING }

    fun earliestDueInMs(): Long? {
        val now = clock.nowMs()
        return vault.mutations().filter { it.status == MutationStatus.PENDING }.minOfOrNull { it.notBefore }
            ?.let { (it - now).coerceAtLeast(0) }
    }
}
