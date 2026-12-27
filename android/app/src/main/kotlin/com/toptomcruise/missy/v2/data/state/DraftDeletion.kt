package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind

/** 票 #484：統一草稿刪除確認面板要的資料；不含電話號碼。 */
data class DraftDeletePromptUi(
    val draftId: String,
    val name: String?,
    val source: CallSourceKind,
    val startedAtMs: Long,
    val durationMs: Long,
    val isCall: Boolean,
    val savedContact: Boolean,
    val canBeRule: Boolean,
    /** 助手交來、可核實對象的非聯絡人通話才顯示「以後都略過這個對象」。 */
    val canAlwaysSkip: Boolean,
)

fun draftDeletePrompt(vault: Vault, draftId: String): DraftDeletePromptUi? {
    val row = vault.draftRow(draftId) ?: return null
    val recordingId = row.recording_id
    val session = vault.session(recordingId)
    val identity = vault.callIdentityFromLocalRows(recordingId)
    val savedContact = vault.isSavedContact(identity)
    val isCall = runCatching {
        vault.callLabel(recordingId) != null || vault.callJudgement(recordingId) != null || vault.isHandoffRecording(recordingId)
    }.getOrDefault(false)
    return DraftDeletePromptUi(
        draftId = draftId,
        name = identity.name,
        source = identity.source,
        startedAtMs = session?.started_at ?: 0L,
        durationMs = session?.duration_ms ?: 0L,
        isCall = isCall,
        savedContact = savedContact,
        canBeRule = identity.canBeRule,
        canAlwaysSkip = vault.isHandoffRecording(recordingId) && identity.canBeRule && !savedContact,
    )
}
