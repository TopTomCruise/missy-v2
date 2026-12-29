package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealUpdateItem
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.net.ProtoJson
import java.security.MessageDigest

internal const val DELETION_KIND_PRIVATE_CALL = "PRIVATE_CALL"
internal const val DELETION_KIND_DRAFT = "DRAFT"
/** 票 #535：沒有草稿、沒聽到說話的錄音；雲端沿用草稿刪除路由清暫存。 */
internal const val DELETION_KIND_SILENT = "SILENT"
/** 票 #547：65 秒以內停止的錄音；未曾上傳，只在本機清原音與資料列，不送雲端刪除。 */
internal const val DELETION_KIND_SHORT = "SHORT"

/** 一份還要叫雲端刪掉的草稿；[deletionId] 重送都一樣。 */
data class PrivateCloudDeletion(
    val draftId: String,
    val recordingId: String,
    val deletedAt: Long,
    val deletionId: String,
    /** 以前送出過、沒收到回覆。 */
    val sentBefore: Boolean,
    val deletionKind: String = DELETION_KIND_PRIVATE_CALL,
)

private const val CLOUD_DELETION_NOT_SENT = 0L
private const val CLOUD_DELETION_UNKNOWN = 1L
internal const val CLOUD_DELETION_CONFIRMED = 2L
private const val REVOKE_DELETION_PREFIX = "private_deletion_revoke:"

/** 雲端給「更新狀況」新增待辦的識別格式（`todo_<建議>_update_<序號>`）。 */
private val STATUS_UPDATE_TODO_ID = Regex("^todo_.+_update_\\d+$")

/** 「更新狀況」新增的待辦掛在最新那份草稿底下，但不是從那通電話整理出來的。 */
internal fun addedByStatusUpdate(todoId: String): Boolean = STATUS_UPDATE_TODO_ID.matches(todoId)

/** 票 #415：「已標成私人並刪除」記號同時是雲端的待刪清單。 */
class PrivateCloudDeletions internal constructor(
    private val q: VaultQueries,
    /** 還在 4 秒復原窗裡的那幾份。 */
    private val undoableDraftIds: () -> Set<String>,
) {
    /**
     * 「復原」與「送出雲端刪除」互斥：送出前先在這把鎖裡把記號改成結果不明，復原就不會和在途的刪除交錯。
     * 鎖的順序固定是這把鎖 → 資料庫交易。
     */
    internal val lock = Any()

    fun hasUndoable(): Boolean = undoableDraftIds().isNotEmpty()

    /** 雲端還沒回覆刪好的那幾份；4 秒復原窗裡的不算。 */
    fun pending(): List<PrivateCloudDeletion> {
        val undoable = undoableDraftIds()
        return q.selectUnconfirmedDeletedDrafts().executeAsList()
            .filter { it.draft_id !in undoable && it.deletion_kind != DELETION_KIND_SHORT }
            .map {
                PrivateCloudDeletion(
                    draftId = it.draft_id,
                    recordingId = it.recording_id,
                    deletedAt = it.deleted_at,
                    deletionId = deletionId(it.recording_id, it.deleted_at),
                    sentBefore = it.cloud_state != CLOUD_DELETION_NOT_SENT,
                    deletionKind = it.deletion_kind,
                )
            }
    }

    /** 要送出了；記號已經被救回拿掉就回 false，不送。 */
    fun markSending(deletion: PrivateCloudDeletion): Boolean = synchronized(lock) {
        val marker = q.selectDeletedDraft(deletion.draftId).executeAsOneOrNull()
        if (marker?.deleted_at != deletion.deletedAt) return@synchronized false
        setState(deletion, CLOUD_DELETION_UNKNOWN)
        true
    }

    fun markConfirmed(deletion: PrivateCloudDeletion) = setState(deletion, CLOUD_DELETION_CONFIRMED)

    /** 確定沒有送到（雲端還沒有這個功能）：救回時不必撤銷，雲端那份原草稿還在。 */
    fun markNotSent(deletion: PrivateCloudDeletion) = setState(deletion, CLOUD_DELETION_NOT_SENT)

    private fun setState(deletion: PrivateCloudDeletion, state: Long) {
        q.setDeletedDraftCloudState(cloud_state = state, draft_id = deletion.draftId, deleted_at = deletion.deletedAt)
    }

    /** 救回後重新整理時要撤銷的那一次刪除；空字串＝沒有刪除送出過。 */
    fun revocation(recordingId: String): String =
        q.selectSetting(REVOKE_DELETION_PREFIX + recordingId).executeAsOneOrNull().orEmpty()

    /** 刪除已送出（不論有沒有回覆）就記住它的編號；還沒送出的直接不送，雲端沿用原草稿。 */
    internal fun rememberRevoked(recordingId: String) {
        val marker = q.selectDeletedDraftByRecordingId(recordingId).executeAsOneOrNull() ?: return
        if (marker.cloud_state == CLOUD_DELETION_NOT_SENT) return
        q.putSetting(REVOKE_DELETION_PREFIX + recordingId, deletionId(marker.recording_id, marker.deleted_at))
    }

    /** 同一次標記永遠算出同一個編號，重送才會被雲端認成同一次。 */
    private fun deletionId(recordingId: String, deletedAt: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$recordingId:$deletedAt".toByteArray())
        return "privdel_" + digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** 刪草稿前把「更新狀況」新增的待辦從草稿上拿下來，跟雲端刪除同一個結果。 */
    internal fun keepStatusUpdateTodos(draftId: String) {
        q.selectTodoCardsForDraft(draftId).executeAsList()
            .filter { addedByStatusUpdate(it.todo_id) }
            .forEach { row ->
                val payload = runCatching {
                    val todo = TodoCard.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }
                    ProtoJson.write(todo.clearDraftId().build())
                }.getOrDefault(row.payload_json)
                q.insertTodoCard(row.todo_id, "", row.state, row.snoozed_until, row.revision, payload)
            }
    }

    /**
     * 手機快取的商機快照可能是刪除前抓的：雲端刪完、重抓之前（含離線）也不能讀出那一場的內容。
     * 只濾讀出來的那一份，4 秒復原後原樣看得到。
     */
    internal fun withoutPrivateCalls(snapshot: DealSnapshot): DealSnapshot {
        val markers = q.selectAllDeletedDrafts().executeAsList()
        if (markers.isEmpty()) return snapshot
        val draftIds = markers.mapTo(HashSet()) { it.draft_id }
        val draftOnlyIds = markers
            .filter {
                it.deletion_kind == DELETION_KIND_DRAFT ||
                    it.deletion_kind == DELETION_KIND_SILENT ||
                    it.deletion_kind == DELETION_KIND_SHORT
            }
            .mapTo(HashSet()) { it.draft_id }
        val legacyDraftIds = draftIds - draftOnlyIds
        val ids = markers.flatMapTo(HashSet()) { it.identifiers.split('\n') }.apply { remove("") }
        val facts = snapshot.factsList
            .filterNot {
                it.brandFactId in ids || it.pendingId in ids || it.source.draftId in legacyDraftIds
            }
            .map { fact ->
                if (fact.brandFactId !in ids && fact.source.draftId in draftOnlyIds) {
                    fact.toBuilder().clearPendingId().clearSource().build()
                } else {
                    fact
                }
            }
        val todos = snapshot.todosList
            .filterNot {
                it.todoId in ids ||
                    (it.draftId in legacyDraftIds && !addedByStatusUpdate(it.todoId))
            }
            .map { if (it.draftId in draftIds) it.toBuilder().clearDraftId().build() else it }
        val applied = snapshot.appliedUpdatesList.map { suggestion ->
            suggestion.toBuilder()
                .clearItems()
                .addAllItems(suggestion.itemsList.filterNot { targetOf(it) in ids })
                .build()
        }
        val builder = snapshot.toBuilder()
        if (snapshot.hasExpectedClose()) builder.expectedClose = withoutPrivateClose(snapshot.expectedClose, draftIds)
        if (snapshot.hasProgress()) {
            val kept = snapshot.progress.candidatesList.filterNot { it.draftId in draftIds }
            builder.progress = snapshot.progress.toBuilder().clearCandidates().addAllCandidates(kept).build()
        }
        return builder
            .clearFacts().addAllFacts(facts)
            .clearTodos().addAllTodos(todos)
            .clearDraftIds().addAllDraftIds(snapshot.draftIdsList.filterNot { it in draftIds })
            .clearAppliedUpdates().addAllAppliedUpdates(applied)
            .clearMeddic().addAllMeddic(snapshot.meddicList.filterNot { it.evidence.draftId in draftIds })
            .build()
    }

    /** 成交日：那一場估的日期與建議整個收掉；你定過的日期留著，只清掉那句話（和雲端刪完一樣）。 */
    private fun withoutPrivateClose(close: ExpectedClose, draftIds: Set<String>): ExpectedClose {
        val builder = close.toBuilder()
        if (close.hasSuggestion() && close.suggestion.basis.draftId in draftIds) builder.clearSuggestion()
        if (close.basis.draftId in draftIds) {
            if (close.origin == ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY) {
                builder.clearDate().clearOrigin().clearBasis()
            } else {
                builder.setBasis(close.basis.toBuilder().clearQuote())
            }
        }
        return builder.build()
    }

    /** 「更新狀況」的一項改的是哪一筆；新增類沒有目標。 */
    private fun targetOf(item: DealUpdateItem): String = when {
        item.hasReplaceFact() -> item.replaceFact.factId
        item.hasCloseTodo() -> item.closeTodo.todoId
        item.hasUpdateTodo() -> item.updateTodo.todoId
        item.hasAnswerPending() -> item.answerPending.pendingId
        item.hasReviseLetter() -> item.reviseLetter.letterId
        else -> ""
    }
}
