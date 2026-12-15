package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoCard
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
 * 待決 mutation 的送出端：4 秒窗內不送（UndoWindow），送出時才把已確認內容的版本填進 base；
 * 同一個 id 重放時雲端先查回執，這裡再存一次也不會讓版本前進兩次。
 *
 * 被拒絕（4xx 或版本衝突回執）的變更不刪：使用者的字與 preimage 留著、標成 REJECTED，
 * 由使用者決定「重試」或「放棄」；這裡不自動重送。版本衝突後，同一同步實體後面的變更全部跳過，
 * 直到使用者按重試或放棄；這個停住狀態就是佇列裡那一筆 REJECTED，重開 App 也不會忘。
 * 停住的實體不算 pending，worker 不該因為它一直用 0 延遲重排自己。
 */
class MutationSender(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock = Clock.System,
    private val onReceipt: suspend (PendingMutation, Receipt) -> Unit = { _, _ -> },
    /** 被拒絕：參數是那一筆與伺服器知道的版本（衝突回執的 revision，不然就是送出的 base）。 */
    private val onRejected: suspend (PendingMutation, Long) -> Unit = { _, _ -> },
    /** 回應在網路途中遺失：雲端可能已套用，留下待補拉記號；同一 id 重送會拿回同一張回執。 */
    private val onUnknown: suspend (PendingMutation) -> Unit = {},
    /** 歸案成功：回執帶著這次用到或新開的案子，交給案子協調器一起落地。 */
    private val onDealReceipt: suspend (PendingMutation, com.toptomcruise.missy.v2.DealMutationResult) -> Unit = { _, _ -> },
    /** 歸案版號衝突：以雲端為準補拉，並告訴業務；由協調器在同一個交易刪掉這一列。 */
    private val onDealConflict: suspend (PendingMutation, com.toptomcruise.missy.v2.DealMutationResult) -> Unit = { _, _ -> },
    private val onDealRejected: suspend (PendingMutation, Long) -> Unit = { _, _ -> },
) {
    suspend fun flush(): FlushResult {
        val now = clock.nowMs()
        var sent = 0
        var retryWithBackoff = false
        val queuedRows = vault.mutations()
        // 衝突已經寫進 DB 才算停住；重開也從 DB 推導，不另外存狀態。
        val blocked = queuedRows
            .filter { it.status == MutationStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT }
            .map { vault.syncEntityId(it) }
            .toMutableSet()
        val skipped = blocked.toMutableSet()
        for (queued in queuedRows) {
            if (queued.status != MutationStatus.PENDING) continue
            val entity = vault.syncEntityId(queued)
            if (entity in skipped) continue
            // 前一筆的結果可能剛把這一筆的 preimage 換過；送之前重讀，不用佇列開始時的舊資料。
            val mutation = vault.mutation(queued.clientMutationId) ?: continue
            if (mutation.status != MutationStatus.PENDING) continue
            if (mutation.notBefore > now) {
                // 同一實體前一筆還在 4 秒窗：後面照順序等，不可以超車。
                skipped += entity
                continue
            }
            val base = revisionOf(mutation) ?: continue
            val outbound = mutation.copy(baseRevision = base, bodyJson = Mutations.withRef(mutation, base))
            var dealResult: com.toptomcruise.missy.v2.DealMutationResult? = null
            val receipt = try {
                if (mutation.kind == MutationKind.DRAFT_ASSIGN) {
                    api.assignDraft(mutation.entityId, outbound.bodyJson).also { dealResult = it }.receipt
                } else {
                    api.sendMutation(outbound)
                }
            } catch (error: ApiException) {
                if (error.isUnauthorized) throw error
                vault.noteMutationAttempt(mutation.clientMutationId, mutation.attempts + 1, error.code)
                if (error.retryable) {
                    // 失聯或 5xx：同一個 id 原封不動留著重送，最後只會落一筆（伺服器冪等）。
                    retryWithBackoff = true
                    if (error.code == ApiException.CODE_NETWORK) {
                        // 回應可能在路上掉了：雲端可能已套用，先記下待補拉，不要假裝沒發生。
                        onUnknown(outbound)
                        break
                    }
                    skipped += entity
                    continue
                }
                if (mutation.kind == MutationKind.DRAFT_ASSIGN) {
                    // 歸案被明確拒絕：由協調器補拉或回滾到 preimage 並清掉這批列，不留在 REJECTED 卡住草稿。
                    onDealRejected(outbound, base)
                    if (vault.mutation(mutation.clientMutationId) != null) {
                        retryWithBackoff = true
                        skipped += entity
                    }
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
                if (dealResult != null) {
                    // 歸案衝突：協調器補拉成功或永久失敗都會清掉 pending 列；補拉暫時失敗則維持 PENDING 退避重試。
                    onDealConflict(outbound, dealResult!!)
                    if (vault.mutation(mutation.clientMutationId) != null) {
                        vault.noteMutationAttempt(mutation.clientMutationId, mutation.attempts + 1, MutationRejection.CODE_CONFLICT)
                        retryWithBackoff = true
                        skipped += entity
                    }
                    continue
                }
                // 只有使用者按重試才會用這個新版本重送；在那之前同一實體全部停在原地。
                vault.rejectMutation(mutation.clientMutationId, MutationRejection.CODE_CONFLICT)
                onRejected(outbound, receipt.revision)
                blocked += entity
                skipped += entity
                continue
            }
            sent++
            // 同欄位後面這一筆已經成功，前面被 4xx 拒絕的舊意圖就被取代。
            // 必須在換上回執內容前刪掉：回執的畫面重算會把還留著的舊拒絕列一起疊上去，
            // 讓新套用的內容又被舊字蓋回來。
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
            // 再讓已確認內容換上回執的版本與內容（必要的話先補拉），最後決定後面的佇列。
            if (dealResult != null) onDealReceipt(outbound, dealResult!!) else onReceipt(outbound, receipt)
            if (vault.mutation(mutation.clientMutationId) != null) {
                // 回覆的補拉沒成功：那一列留著，同一個實體後面的先等，worker 退避後同 id 重送再補拉。
                retryWithBackoff = true
                skipped += entity
                continue
            }
            if (vault.mutationsForSyncEntity(entity).any {
                    it.status == MutationStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT
                }
            ) {
                // 補拉時發現別處也改了：後面第一筆已標成停住，這個實體這一輪不再送。
                blocked += entity
                skipped += entity
            }
        }
        return FlushResult(sent, pendingCount(blocked), earliestDueInMs(blocked), retryWithBackoff)
    }

    /** base 在送出那一刻才填：已確認內容的版本（佇列最舊那筆的 preimage），不預測、不用卡片上的舊數字。 */
    private fun revisionOf(mutation: PendingMutation): Long? = runCatching {
        val oldest = vault.mutationsForSyncEntity(vault.syncEntityId(mutation)).firstOrNull() ?: return null
        when (oldest.kind) {
            MutationKind.TODO_ACTION -> TodoCard.newBuilder()
                .also { ProtoJson.parseInto(oldest.preImageJson, it) }.build().revision
            MutationKind.PENDING_ANSWER -> PendingCard.questionOf(oldest.preImageJson)?.revision ?: return null
            MutationKind.DRAFT_ASSIGN ->
                com.toptomcruise.missy.v2.data.deal.AssignmentState.parse(oldest.preImageJson)?.revision ?: return null
            else -> Letter.newBuilder()
                .also { ProtoJson.parseInto(oldest.preImageJson, it) }.build().revision
        }
    }.getOrNull()

    private fun attachmentIdOf(bodyJson: String): String? = runCatching {
        LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().attachmentId
    }.getOrNull()

    /** 只算還要送的；停住的實體整組不算 pending（不該讓 worker 一直退避或 0 延遲重排）。 */
    fun pendingCount(blocked: Set<String> = emptySet()): Int =
        vault.mutations().count { it.status == MutationStatus.PENDING && vault.syncEntityId(it) !in blocked }

    fun earliestDueInMs(blocked: Set<String> = emptySet()): Long? {
        val now = clock.nowMs()
        return vault.mutations()
            .filter { it.status == MutationStatus.PENDING && vault.syncEntityId(it) !in blocked }
            .minOfOrNull { it.notBefore }
            ?.let { (it - now).coerceAtLeast(0) }
    }
}
