package com.toptomcruise.missy.v2.data.timeline

import com.toptomcruise.missy.v2.BrandMutationResult
import com.toptomcruise.missy.v2.CreateDealNote
import com.toptomcruise.missy.v2.DealNote
import com.toptomcruise.missy.v2.DealNoteMutationResult
import com.toptomcruise.missy.v2.DeleteDealNote
import com.toptomcruise.missy.v2.EditDealNote
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SetBrandNote
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import kotlinx.coroutines.CancellationException
import java.time.LocalDate

/** 紀錄與品牌備註的上限；雲端也擋同一個數字。 */
const val NOTE_MAX_CHARS = 1000

/** 連網寫入的三種結果；衝突帶目前最新的內容（紀錄被刪掉時是 null）。 */
sealed interface NoteWriteResult {
    data object Saved : NoteWriteResult
    data class Conflict(val latest: String?, val revision: Long?) : NoteWriteResult
    data class Failed(val message: String) : NoteWriteResult

    companion object {
        const val OFFLINE = "沒有網路，連上後再試"
        const val SAVE_FAILED = "沒有存成，請再試一次"
        const val DELETE_FAILED = "沒有刪掉，請再試一次"
        const val TEXT_REQUIRED = "請輸入紀錄內容"
        const val TEXT_TOO_LONG = "紀錄內容太長"
        const val NOTE_TOO_LONG = "備註最多 1000 字"
        const val FUTURE_DATE = "日期不能晚於今天"
    }
}

/**
 * 往來紀錄與品牌備註（票 #396）：只走連網，雲端回了才改本機；
 * 同一個 clientMutationId 重送拿回同一張回執，不會多一筆。
 */
class TimelineWrites(
    private val vault: Vault,
    private val api: CloudApi?,
    private val catalog: BrandCatalog,
    val workspaceId: String,
    private val online: () -> Boolean,
) {
    suspend fun addNote(dealId: String, rawText: String, date: LocalDate, today: LocalDate, clientMutationId: String): NoteWriteResult {
        val text = rawText.trim()
        problem(text, date, today)?.let { return NoteWriteResult.Failed(it) }
        val body = CreateDealNote.newBuilder()
            .setMutation(mutation(clientMutationId, dealId, 0))
            .setText(text)
            .setOccurredOn(date.toString())
            .build()
        return send(noteId = null, NoteWriteResult.SAVE_FAILED) { it.createDealNote(dealId, ProtoJson.write(body)) }
    }

    /**
     * 票 #443：匯入名單帶進來的往來；日期可以是空的（原文算不出來）。
     * 回雲端給的紀錄編號；雲端沒收下就丟例外。
     */
    suspend fun addImportedNote(dealId: String, text: String, date: String, clientMutationId: String): String {
        val client = api?.takeIf { online() } ?: throw ApiException(ApiException.CODE_NETWORK, 0, NoteWriteResult.OFFLINE)
        val body = CreateDealNote.newBuilder()
            .setMutation(mutation(clientMutationId, dealId, 0))
            .setText(text)
            .setOccurredOn(date)
            .setImported(true)
            .build()
        val result = client.createDealNote(dealId, ProtoJson.write(body))
        if (result.receipt.status != ReceiptStatus.RECEIPT_STATUS_APPLIED || result.createdNoteId.isBlank()) {
            throw ApiException("upstream_unavailable", 502, "雲端沒有收下這筆往來")
        }
        vault.saveNoteResult(workspaceId, result.deal, result.notesList)
        return result.createdNoteId
    }

    /** 收回匯入剛建的那一筆；改過了雲端回 409。 */
    suspend fun undoImportedNote(noteId: String) {
        val client = api?.takeIf { online() } ?: throw ApiException(ApiException.CODE_NETWORK, 0, NoteWriteResult.OFFLINE)
        val result = client.undoCreateDealNote(noteId)
        vault.saveNoteResult(workspaceId, result.deal, result.notesList)
    }

    suspend fun editNote(noteId: String, rawText: String, date: LocalDate?, today: LocalDate, baseRevision: Long, clientMutationId: String): NoteWriteResult {
        val text = rawText.trim()
        problem(text, date, today)?.let { return NoteWriteResult.Failed(it) }
        val body = EditDealNote.newBuilder()
            .setMutation(mutation(clientMutationId, noteId, baseRevision))
            .setText(text)
            .setOccurredOn(date?.toString().orEmpty())
            .build()
        return send(noteId, NoteWriteResult.SAVE_FAILED) { it.editDealNote(noteId, ProtoJson.write(body)) }
    }

    suspend fun deleteNote(noteId: String, baseRevision: Long, clientMutationId: String): NoteWriteResult {
        val body = DeleteDealNote.newBuilder().setMutation(mutation(clientMutationId, noteId, baseRevision)).build()
        return send(noteId, NoteWriteResult.DELETE_FAILED) { it.deleteDealNote(noteId, ProtoJson.write(body)) }
    }

    suspend fun setBrandNote(brandId: String, rawNote: String, baseRevision: Long, clientMutationId: String): NoteWriteResult {
        val note = rawNote.trim()
        if (note.codePointCount(0, note.length) > NOTE_MAX_CHARS) return NoteWriteResult.Failed(NoteWriteResult.NOTE_TOO_LONG)
        if (!online()) return NoteWriteResult.Failed(NoteWriteResult.OFFLINE)
        val body = SetBrandNote.newBuilder()
            .setMutation(mutation(clientMutationId, brandId, baseRevision))
            .setNote(note)
            .build()
        val result: BrandMutationResult = try {
            catalog.setNote(brandId, ProtoJson.write(body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return NoteWriteResult.Failed(message(failure, NoteWriteResult.SAVE_FAILED))
        }
        return when {
            result.brand.brandId != brandId -> NoteWriteResult.Failed(NoteWriteResult.SAVE_FAILED)
            result.receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED -> NoteWriteResult.Saved
            result.receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT ->
                NoteWriteResult.Conflict(result.brand.note, result.brand.revision)
            else -> NoteWriteResult.Failed(NoteWriteResult.SAVE_FAILED)
        }
    }

    private suspend fun send(noteId: String?, failed: String, call: suspend (CloudApi) -> DealNoteMutationResult): NoteWriteResult {
        val client = api?.takeIf { online() } ?: return NoteWriteResult.Failed(NoteWriteResult.OFFLINE)
        val result = try {
            call(client)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            return NoteWriteResult.Failed(message(failure, failed))
        }
        val status = result.receipt.status
        val applied = status == ReceiptStatus.RECEIPT_STATUS_APPLIED
        if (result.deal.dealId.isBlank() || !applied && status != ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            return NoteWriteResult.Failed(failed)
        }
        vault.saveNoteResult(workspaceId, result.deal, result.notesList)
        if (applied) return NoteWriteResult.Saved
        val latest: DealNote? = result.notesList.firstOrNull { it.noteId == noteId }
        return NoteWriteResult.Conflict(latest?.text, latest?.revision)
    }

    private fun problem(text: String, date: LocalDate?, today: LocalDate): String? = when {
        text.isEmpty() -> NoteWriteResult.TEXT_REQUIRED
        text.codePointCount(0, text.length) > NOTE_MAX_CHARS -> NoteWriteResult.TEXT_TOO_LONG
        date != null && date > today -> NoteWriteResult.FUTURE_DATE
        else -> null
    }

    /** 雲端還沒部署、或這一筆已經不在時照實說；其餘一律寫「請再試一次」。 */
    private fun message(failure: Exception, fallback: String): String =
        if (failure is ApiException && (failure.code == "unsupported_action" || failure.code == "not_found")) {
            failure.message.ifBlank { fallback }
        } else {
            fallback
        }

    private fun mutation(clientMutationId: String, entityId: String, baseRevision: Long): MutationRef = MutationRef.newBuilder()
        .setWorkspaceId(workspaceId)
        .setClientMutationId(clientMutationId)
        .setEntityId(entityId)
        .setBaseRevision(baseRevision)
        .build()
}
