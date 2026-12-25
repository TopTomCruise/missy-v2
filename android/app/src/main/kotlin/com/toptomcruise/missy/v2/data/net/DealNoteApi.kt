package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.DealNoteMutationResult
import com.toptomcruise.missy.v2.UndoCreateDealNoteResult

internal const val OLD_CLOUD_DEAL_NOTE = "這個版本的雲端還不能記往來"

/** 票 #396：往來紀錄。 */
interface DealNoteApi {
    suspend fun createDealNote(dealId: String, bodyJson: String): DealNoteMutationResult =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_DEAL_NOTE)

    /** `POST /v1/notes/:noteId/undo-create`：收回匯入剛建的那一筆（票 #443）；改過回 409。 */
    suspend fun undoCreateDealNote(noteId: String): UndoCreateDealNoteResult =
        throw ApiException("unsupported_action", 400, "這個版本還不能復原")

    suspend fun editDealNote(noteId: String, bodyJson: String): DealNoteMutationResult =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_DEAL_NOTE)

    suspend fun deleteDealNote(noteId: String, bodyJson: String): DealNoteMutationResult =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_DEAL_NOTE)
}
