package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.PendingQuestion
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
 * 待決 mutation 的送出端：4 秒窗內不送（UndoWindow），送出時才把當下已確認的版本填進 base；
 * 同一個 id 重放時雲端先查回執，這裡再存一次也不會讓版本前進兩次。
 *
 * 被拒絕（4xx 或版本衝突回執）的變更不刪：使用者的字與 preimage 留著、標成 REJECTED，
 * 由使用者決定「重試」或「放棄」；這裡不自動重送。版本衝突後，同一同步實體後面的變更全部跳過，
 * 直到使用者按重試或放棄；這個停住狀態就是佇列裡那一筆 REJECTED，重開 App 也不會忘。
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
        val queuedRows = vault.mutations()
        // 衝突已經寫進 DB 才回呼 onRejected：就算回呼前被中斷，重開也知道這個實體要停。
        val stoppedEntities = queuedRows
            .filter { it.status == MutationStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT }
            .map { vault.syncEntityId(it) }
            .toMutableSet()
        val waitingEntities = mutableSetOf<String>()
        for (queued in queuedRows) {
            if (queued.status != MutationStatus.PENDING) continue
            val entity = vault.syncEntityId(queued)
            if (entity in stoppedEntities || entity in waitingEntities) continue
            // 前一筆的結果可能剛把這一筆的卡片版本改過；送之前重讀，不用佇列開始時的舊資料。
            val mutation = vault.mutation(queued.clientMutationId) ?: continue
            if (mutation.status != MutationStatus.PENDING) continue
            if (mutation.notBefore > now) {
                // 同一實體前一筆還在 4 秒窗：後面照順序等，不可以超車。
                waitingEntities += entity
                continue
            }
            val base = revisionOf(mutation) ?: continue
            val outbound = mutation.copy(baseRevision = base, bodyJson = Mutations.withRef(mutation, base))
            val receipt = try {
                api.sendMutation(outbound)
            } catch (error: ApiException) {
                if (error.isUnauthorized) throw error
                vault.noteMutationAttempt(mutation.clientMutationId, mutation.attempts + 1, error.code)
                if (error.retryable) {
                    // 失聯或 5xx：同一個 id 原封不動留著重送，最後只會落一筆（伺服器冪等）。
                    retryWithBackoff = true
                    if (error.code == ApiException.CODE_NETWORK) break
                    stoppedEntities += entity
                    continue
                }
                // 4xx：伺服器明確拒絕內容，但沒有新版本；同一實體後面的修改照順序送。
                vault.rejectMutation(mutation.clientMutationId, error.code)
                onRejected(outbound, base)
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
                // 只有使用者按重試才會用這個新版本重送；在那之前同一實體全部停在原地。
                vault.rejectMutation(mutation.clientMutationId, MutationRejection.CODE_CONFLICT)
                onRejected(outbound, receipt.revision)
                stoppedEntities += entity
                continue
            }
            val older = vault.mutationsForSyncEntity(entity)
                .takeWhile { it.clientMutationId != mutation.clientMutationId }
            if (mutation.kind == MutationKind.LETTER_ATTACHMENT) {
                // 同一個附件的下一個動作取代舊的拒絕；不同附件（att_a／att_b）要各自留著。
                val attachmentId = attachmentIdOf(mutation.bodyJson)
                if (attachmentId != null) {
                    for (row in older) {
                        if (row.kind == MutationKind.LETTER_ATTACHMENT && row.status == MutationStatus.REJECTED &&
                            attachmentIdOf(row.bodyJson) == attachmentId
                        ) {
                            vault.deleteMutation(row.clientMutationId)
                        }
                    }
                }
            } else {
                vault.deleteSupersededRejections(mutation.entityId, older, mutation.kind, mutation.field)
            }
            vault.deleteMutation(mutation.clientMutationId)
            sent++
            onReceipt(outbound, receipt)
        }
        return FlushResult(sent, pendingCount(), earliestDueInMs(), retryWithBackoff)
    }

    /** base 在送出那一刻才填：卡片現在已確認的雲端版本，不預測、不用佇列裡存的舊數字。 */
    private fun revisionOf(mutation: PendingMutation): Long? = when (mutation.kind) {
        // 建議決定的 base 是建議產生時的版本（雲端 decideSuggestion 就是比這個），不是信稿現在的版本。
        MutationKind.SUGGESTION_DECISION -> vault.suggestion(mutation.entityId)?.baseRevision
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letter(mutation.entityId)?.revision
        MutationKind.TODO_ACTION -> vault.todo(mutation.entityId)?.revision
        MutationKind.PENDING_ANSWER -> vault.pendingRow(mutation.entityId)?.let { row ->
            PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build().revision
        }
    }

    private fun attachmentIdOf(bodyJson: String): String? = runCatching {
        LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().attachmentId
    }.getOrNull()

    /** 只算還要送的；被拒絕的等使用者決定，不算 pending（不該讓 worker 一直退避）。 */
    fun pendingCount(): Int = vault.mutations().count { it.status == MutationStatus.PENDING }

    fun earliestDueInMs(): Long? {
        val now = clock.nowMs()
        return vault.mutations().filter { it.status == MutationStatus.PENDING }.minOfOrNull { it.notBefore }
            ?.let { (it - now).coerceAtLeast(0) }
    }
}
