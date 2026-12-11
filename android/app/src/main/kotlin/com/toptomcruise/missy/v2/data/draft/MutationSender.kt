package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.appliedAtOrNull
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock

data class FlushResult(val sent: Int, val pending: Int, val earliestDueInMs: Long?)

/**
 * 待決 mutation 的送出端：4 秒窗內不送（UndoWindow），送出時帶 client_mutation_id，
 * 回執存本機後才刪佇列；同一個 id 重放時雲端回同一張回執，這裡再存一次也不會讓版本前進兩次。
 */
class MutationSender(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock = Clock.System,
    private val onReceipt: suspend (PendingMutation, Receipt) -> Unit = { _, _ -> },
    private val onConflict: suspend (PendingMutation, Receipt) -> Unit = { _, _ -> },
) {
    suspend fun flush(): FlushResult {
        val now = clock.nowMs()
        var sent = 0
        for (mutation in vault.mutations()) {
            if (mutation.notBefore > now) continue
            val receipt = try {
                api.sendMutation(mutation)
            } catch (error: ApiException) {
                if (error.isUnauthorized) throw error
                vault.noteMutationAttempt(mutation.clientMutationId, mutation.attempts + 1, error.code)
                if (error.retryable) return FlushResult(sent, pendingCount(), earliestDueInMs())
                // 4xx：伺服器明確拒絕，重送不會成功；刪掉佇列，把錯誤留在最後一次嘗試。
                vault.deleteMutation(mutation.clientMutationId)
                continue
            }
            vault.insertReceipt(
                id = mutation.clientMutationId,
                receiptJson = ProtoJson.write(receipt),
                status = receipt.status.name,
                revision = receipt.revision,
                appliedAt = receipt.appliedAtOrNull?.let { it.seconds * 1000 } ?: clock.nowMs(),
            )
            vault.deleteMutation(mutation.clientMutationId)
            sent++
            onReceipt(mutation, receipt)
            if (receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) onConflict(mutation, receipt)
        }
        return FlushResult(sent, pendingCount(), earliestDueInMs())
    }

    fun pendingCount(): Int = vault.mutations().size

    fun earliestDueInMs(): Long? {
        val now = clock.nowMs()
        return vault.mutations().minOfOrNull { it.notBefore }?.let { (it - now).coerceAtLeast(0) }
    }
}
