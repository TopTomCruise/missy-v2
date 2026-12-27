package com.toptomcruise.missy.v2.data.db

/**
 * 票 #484：所有草稿統一的純刪除。先留完整快照、寫刪除記號，再走同一條完整刪除路徑；
 * 不動略過清單或通話判斷；只有助手交來、可核實對象的非聯絡人通話勾了「以後都略過這個對象」才新增本機規則。
 */
fun Vault.beginDraftDeletion(
    draftId: String,
    token: String,
    atMs: Long,
    expiresAtMs: Long,
    alwaysSkip: Boolean = false,
): Boolean {
    expirePrivateDeletions(atMs)
    var addedRuleId: String? = null
    val saved: PrivateDraftSnapshot = q.transactionWithResult<PrivateDraftSnapshot?> {
        val snap = snapshotDraft(draftId) ?: return@transactionWithResult null
        val recordingId = snap.draft.recording_id
        val identity = callIdentityFromLocalRows(recordingId)
        val eligible = isHandoffRecording(recordingId) && identity.canBeRule && !isSavedContact(identity)
        if (alwaysSkip && eligible) addedRuleId = callSkips.addRuleFor(identity, atMs)
        q.insertDeletedDraft(
            draft_id = draftId,
            recording_id = recordingId,
            deleted_at = atMs,
            identifiers = snap.identifiers.joinToString("\n"),
        )
        deleteDraftRows(draftId, recordingId, snap.identifiers)
        callSkips.deleteIdentity(recordingId)
        snap
    } ?: return false
    synchronized(privateDeletionsLock) {
        privateDeletions[token] = Vault.PrivateDeletion(saved, expiresAtMs, addedRuleId, legacyPrivate = false)
    }
    if (saved.todos.isNotEmpty() || saved.dueReminders.isNotEmpty()) notifyTodosChanged()
    return true
}

internal fun Vault.snapshotDraft(draftId: String): PrivateDraftSnapshot? {
    val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return null
    val recordingId = row.recording_id
    val identifiers = identifiersForDraft(draftId, recordingId)
    return PrivateDraftSnapshot(
        draft = row,
        letters = q.selectLettersForDraft(draftId).executeAsList(),
        suggestions = q.selectSuggestionsForDraft(draftId).executeAsList(),
        todos = q.selectTodoCardsForDraft(draftId).executeAsList(),
        pendings = q.selectPendingQuestionsForDraft(draftId).executeAsList(),
        brandFacts = q.selectBrandFactsForDraft(draftId).executeAsList(),
        transcriptLines = q.selectTranscriptLines(recordingId).executeAsList(),
        transcriptMeta = q.selectTranscriptMeta(recordingId).executeAsOneOrNull(),
        speakerNames = q.selectSpeakerNames(recordingId).executeAsList(),
        callLabel = q.selectCallLabel(recordingId).executeAsOneOrNull(),
        localCallMatch = q.selectLocalCallMatch(recordingId).executeAsOneOrNull(),
        meetingLabel = q.selectMeetingLabel(recordingId).executeAsOneOrNull(),
        dueReminders = q.selectDueReminders().executeAsList().filter { it.todo_id in identifiers },
        processing = q.selectProcessingState(recordingId).executeAsOneOrNull(),
        settings = matchingSettings(identifiers),
        identifiers = identifiers,
        previousManualPrivateAt = q.selectCallJudgement(recordingId).executeAsOneOrNull()?.manual_private_at,
        callIdentity = callSkips.identity(recordingId),
    )
}
