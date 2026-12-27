package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.net.ProtoJson

/**
 * 票 #484：所有草稿統一的純刪除。先留完整快照、寫刪除記號，只刪草稿、逐字稿、未確認待辦與信稿；
 * 已處理的待辦（加入／稍後／完成／移除）、期限提醒與已確認案情脫鉤保留。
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
        val keepTodoIds = keptTodoIds(snap.todos)
        val draft = runCatching {
            com.toptomcruise.missy.v2.Draft.newBuilder().also { ProtoJson.parseInto(snap.draft.payload_json, it) }.build()
        }.getOrNull()
        val draftFacts = draft?.brandFactsList.orEmpty()
        val keepFactIds = confirmedFactIds(draftFacts)
        val keepPendingIds = draftFacts
            .filter { it.brandFactId in keepFactIds }
            .mapNotNull { it.pendingId.takeIf { id -> id.isNotBlank() } }
            .toSet() +
            snap.brandFacts.filter { it.brand_fact_id in keepFactIds }
                .mapNotNull { it.pending_id.takeIf { id -> id.isNotBlank() } }
        val identifiers = snap.identifiers - keepTodoIds - keepFactIds - keepPendingIds
        detachKeptTodos(draftId, keepTodoIds)
        detachKeptFacts(keepFactIds)
        q.insertDeletedDraft(
            draft_id = draftId,
            recording_id = recordingId,
            deleted_at = atMs,
            identifiers = identifiers.joinToString("\n"),
            deletion_kind = DELETION_KIND_DRAFT,
        )
        deleteDraftRows(draftId, recordingId, identifiers, keepTodoIds, keepFactIds)
        callSkips.deleteIdentity(recordingId)
        snap.copy(identifiers = identifiers)
    } ?: return false
    synchronized(privateDeletionsLock) {
        privateDeletions[token] = Vault.PrivateDeletion(saved, expiresAtMs, addedRuleId, legacyPrivate = false)
    }
    if (saved.todos.isNotEmpty() || saved.dueReminders.isNotEmpty()) notifyTodosChanged()
    return true
}

private fun keptTodoIds(rows: List<Todo_card>): Set<String> =
    rows.filter { it.state != TodoState.TODO_STATE_SUGGESTED.name || addedByStatusUpdate(it.todo_id) }
        .mapTo(LinkedHashSet()) { it.todo_id }

private fun confirmedFactIds(facts: List<BrandFact>): Set<String> =
    facts.filter {
        it.state == BrandFactState.BRAND_FACT_STATE_CONFIRMED ||
            it.state == BrandFactState.BRAND_FACT_STATE_UNSPECIFIED
    }.mapTo(LinkedHashSet()) { it.brandFactId }

private fun Vault.detachKeptTodos(draftId: String, keepTodoIds: Set<String>) {
    if (keepTodoIds.isEmpty()) return
    q.selectTodoCardsForDraft(draftId).executeAsList()
        .filter { it.todo_id in keepTodoIds }
        .forEach { row ->
            val payload = runCatching {
                val todo = TodoCard.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
                ProtoJson.write(todo.toBuilder().clearDraftId().build())
            }.getOrDefault(row.payload_json)
            q.insertTodoCard(row.todo_id, "", row.state, row.snoozed_until, row.revision, payload)
        }
}

private fun Vault.detachKeptFacts(keepFactIds: Set<String>) {
    if (keepFactIds.isEmpty()) return
    q.selectAllBrandFacts().executeAsList()
        .filter { it.brand_fact_id in keepFactIds }
        .forEach { q.insertBrandFact(it.brand_fact_id, it.workspace_id, it.brand_id, "", it.text, it.created_at) }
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
        brandFacts = q.selectAllBrandFacts().executeAsList()
            .filter { it.brand_fact_id in identifiers || it.pending_id in identifiers },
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
