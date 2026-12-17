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

/**
 * 一輪 drain 的結果（票 #112）。[sent] 是這一輪真的送達的列數；
 * [retryWithBackoff] 代表上游暫時失敗（失聯、5xx），同一個 client_mutation_id 可以再送，
 * 交給 WorkManager 指數退避，不要用 0 延遲立刻重排自己。
 */
data class DrainResult(
    val sent: Int,
    val retryWithBackoff: Boolean = false,
)

/**
 * 升級前留在離線佇列的舊列，只能走這一條路（票 #112）：照連網方式送一次、同一個 client_mutation_id，
 * 成功就刪列；被拒絕的列不刪，使用者的字留著，由使用者決定重試或放棄。
 *
 * 佇列已刪：這裡沒有任何新增或排隊入口，只有讀、送、刪。舊列的 4 秒復原窗早就過了，
 * 所以不再等窗、也不替它們排下一輪；上游暫時失敗就讓 Worker 退避重試。
 */
class LegacyWriteDrain(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock = Clock.System,
    private val onReceipt: suspend (LegacyWrite, Receipt) -> Unit = { _, _ -> },
    /** 被拒絕：參數是那一筆與伺服器知道的版本（衝突回執的 revision，不然就是送出的 base）。 */
    private val onRejected: suspend (LegacyWrite, Long) -> Unit = { _, _ -> },
    /** 回應在網路途中遺失：雲端可能已套用，留下待補拉記號；同一 id 重送會拿回同一張回執。 */
    private val onUnknown: suspend (LegacyWrite) -> Unit = {},
    /** 歸案成功：回執帶著這次用到或新開的案子，交給案子協調器一起落地。 */
    private val onDealReceipt: suspend (LegacyWrite, com.toptomcruise.missy.v2.DealMutationResult) -> Unit = { _, _ -> },
    /** 歸案版號衝突：以雲端為準補拉，並告訴業務；由協調器在同一個交易刪掉這一列。 */
    private val onDealConflict: suspend (LegacyWrite, com.toptomcruise.missy.v2.DealMutationResult) -> Unit = { _, _ -> },
    private val onDealRejected: suspend (LegacyWrite, Long) -> Unit = { _, _ -> },
) {
    suspend fun drain(): DrainResult {
        var sent = 0
        var retryWithBackoff = false
        val rows = vault.legacyWrites()
        // 衝突已經寫進 DB 才算停住；重開也從 DB 推導，不另外存狀態。
        val blocked = rows
            .filter { it.status == LegacyWriteStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT }
            .map { vault.syncEntityId(it) }
            .toMutableSet()
        val skipped = blocked.toMutableSet()
        for (queued in rows) {
            if (queued.status != LegacyWriteStatus.PENDING) continue
            val entity = vault.syncEntityId(queued)
            if (entity in skipped) continue
            // 前一筆的結果可能剛把這一筆的 preimage 換過；送之前重讀，不用這一輪開始時的舊資料。
            val row = vault.legacyWrite(queued.clientMutationId) ?: continue
            if (row.status != LegacyWriteStatus.PENDING) continue
            val base = revisionOf(row) ?: continue
            val outbound = PendingMutation(
                clientMutationId = row.clientMutationId,
                entityId = row.entityId,
                route = row.route,
                bodyJson = Mutations.withRef(row, base),
                baseRevision = base,
            )
            var dealResult: com.toptomcruise.missy.v2.DealMutationResult? = null
            val receipt = try {
                if (row.route == MutationRoute.DRAFT_ASSIGN) {
                    api.assignDraft(row.entityId, outbound.bodyJson).also { dealResult = it }.receipt
                } else {
                    api.sendMutation(outbound)
                }
            } catch (error: ApiException) {
                if (error.isUnauthorized) throw error
                vault.noteLegacyWriteAttempt(row.clientMutationId, row.attempts + 1, error.code)
                if (error.retryable) {
                    // 失聯或 5xx：同一個 id 原封不動留著重送，最後只會落一筆（伺服器冪等）。
                    retryWithBackoff = true
                    if (error.code == ApiException.CODE_NETWORK) {
                        // 回應可能在路上掉了：雲端可能已套用，先記下待補拉，不要假裝沒發生。
                        onUnknown(row)
                        break
                    }
                    skipped += entity
                    continue
                }
                if (row.route == MutationRoute.DRAFT_ASSIGN) {
                    // 歸案被明確拒絕：由協調器補拉或回滾到 preimage 並清掉這批列，不留在 REJECTED 卡住草稿。
                    onDealRejected(row, base)
                    if (vault.legacyWrite(row.clientMutationId) != null) {
                        retryWithBackoff = true
                        skipped += entity
                    }
                    continue
                }
                // 4xx：伺服器明確拒絕內容，但沒有新版本；同一實體後面的修改照順序送。
                vault.rejectLegacyWrite(row.clientMutationId, error.code)
                onRejected(row, base)
                continue
            }
            vault.insertReceipt(
                id = row.clientMutationId,
                receiptJson = ProtoJson.write(receipt),
                status = receipt.status.name,
                revision = receipt.revision,
                appliedAt = receipt.appliedAtOrNull?.let { it.seconds * 1000 } ?: clock.nowMs(),
            )
            if (receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
                if (dealResult != null) {
                    // 歸案衝突：協調器補拉成功或永久失敗都會清掉舊列；補拉暫時失敗則維持 PENDING 退避重試。
                    onDealConflict(row, dealResult!!)
                    if (vault.legacyWrite(row.clientMutationId) != null) {
                        vault.noteLegacyWriteAttempt(row.clientMutationId, row.attempts + 1, MutationRejection.CODE_CONFLICT)
                        retryWithBackoff = true
                        skipped += entity
                    }
                    continue
                }
                // 只有使用者按重試才會重送；在那之前同一實體全部停在原地。
                vault.rejectLegacyWrite(row.clientMutationId, MutationRejection.CODE_CONFLICT)
                onRejected(row, receipt.revision)
                blocked += entity
                skipped += entity
                continue
            }
            sent++
            // 同欄位後面這一筆已經成功，前面被 4xx 拒絕的舊意圖就被取代。
            // 必須在換上回執內容前刪掉：回執的畫面重算會把還留著的舊拒絕列一起疊上去，
            // 讓新套用的內容又被舊字蓋回來。
            val older = vault.legacyWritesForSyncEntity(entity)
                .takeWhile { it.clientMutationId != row.clientMutationId }
            if (row.route == MutationRoute.LETTER_ATTACHMENT) {
                // 同一個附件的下一個動作取代舊的拒絕；不同附件（att_a／att_b）要各自留著。
                val attachmentId = attachmentIdOf(row.bodyJson)
                if (attachmentId != null) {
                    for (other in older) {
                        if (other.route == MutationRoute.LETTER_ATTACHMENT && other.status == LegacyWriteStatus.REJECTED &&
                            attachmentIdOf(other.bodyJson) == attachmentId
                        ) {
                            vault.deleteLegacyWrite(other.clientMutationId)
                        }
                    }
                }
            } else {
                vault.deleteSupersededRejections(row.entityId, older, row.route, row.field)
            }
            // 再讓已確認內容換上回執的版本與內容（必要的話先補拉），最後決定後面的舊列。
            if (dealResult != null) onDealReceipt(row, dealResult!!) else onReceipt(row, receipt)
            if (vault.legacyWrite(row.clientMutationId) != null) {
                // 回覆的補拉沒成功：那一列留著，同一個實體後面的先等，Worker 退避後同 id 重送再補拉。
                retryWithBackoff = true
                skipped += entity
                continue
            }
            if (vault.legacyWritesForSyncEntity(entity).any {
                    it.status == LegacyWriteStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT
                }
            ) {
                // 補拉時發現別處也改了：後面第一筆已標成停住，這個實體這一輪不再送。
                blocked += entity
                skipped += entity
            }
        }
        return DrainResult(sent, retryWithBackoff)
    }

    /** base 在送出那一刻才填：已確認內容的版本（這一組最舊那筆的 preimage），不預測。 */
    private fun revisionOf(row: LegacyWrite): Long? {
        val oldest = vault.legacyWritesForSyncEntity(vault.syncEntityId(row)).firstOrNull()
        val fromPreImage = oldest?.let { preImageRevision(it) }
        return fromPreImage ?: localRevisionOf(row)
    }

    private fun preImageRevision(oldest: LegacyWrite): Long? = runCatching {
        when (oldest.route) {
            MutationRoute.TODO_ACTION -> TodoCard.newBuilder()
                .also { ProtoJson.parseInto(oldest.preImageJson, it) }.build().revision
            MutationRoute.PENDING_ANSWER -> PendingCard.questionOf(oldest.preImageJson)?.revision
            MutationRoute.DRAFT_ASSIGN ->
                com.toptomcruise.missy.v2.data.deal.AssignmentState.parse(oldest.preImageJson)?.revision
            else -> Letter.newBuilder()
                .also { ProtoJson.parseInto(oldest.preImageJson, it) }.build().revision
        }
    }.getOrNull()

    /**
     * 舊列沒有可用的 preimage 快照時，用本機當下版本送一次：
     * 內容一定送得出去，版本對不上就由伺服器回衝突，使用者的字留著可以重試或放棄，不會被默默跳過。
     */
    private fun localRevisionOf(row: LegacyWrite): Long? = when (row.route) {
        MutationRoute.TODO_ACTION -> vault.todo(row.entityId)?.revision
        MutationRoute.PENDING_ANSWER -> vault.pendingCard(row.entityId)?.revision
        MutationRoute.LETTER_EDIT, MutationRoute.LETTER_ATTACHMENT -> vault.letter(row.entityId)?.revision
        else -> null
    }

    private fun attachmentIdOf(bodyJson: String): String? = runCatching {
        LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build().attachmentId
    }.getOrNull()
}
