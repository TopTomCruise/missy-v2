package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.google.protobuf.Message
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.RememberedTerm
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.PendingCard
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.db.Brand_fact as BrandFactRow
import com.toptomcruise.missy.v2.data.db.Draft as DraftRow
import com.toptomcruise.missy.v2.data.db.Letter as LetterRow
import com.toptomcruise.missy.v2.data.db.Mutation as MutationRow
import com.toptomcruise.missy.v2.data.db.Pending_question as PendingRow
import com.toptomcruise.missy.v2.data.db.Transcript_line as TranscriptLineRow
import com.toptomcruise.missy.v2.data.db.Todo_card as TodoRow
import com.toptomcruise.missy.v2.data.db.Receipt as ReceiptRow
import com.toptomcruise.missy.v2.data.db.Recording_segment as SegmentRow
import com.toptomcruise.missy.v2.data.db.Recording_session as SessionRow
import com.toptomcruise.missy.v2.data.db.Processing_state as ProcessingRow
import com.toptomcruise.missy.v2.createdAtOrNull
import com.toptomcruise.missy.v2.readAtOrNull
import com.toptomcruise.missy.v2.rememberedTerm
import com.toptomcruise.missy.v2.snoozedUntilOrNull

/** 一次寫入某段的逐字稿行；ordinal 由 Vault 在 transaction 內分配，呼叫端不需自己算。 */
data class TranscriptLineInput(
    val speakerLabel: String,
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

/**
 * 本機金庫唯一的寫入點：Repository 不直接碰 SQL，畫面也不碰資料庫。
 * 原型訊息以 proto JSON 存進 payload_json，避免為每個契約欄位手寫一份 Kotlin 資料類別；
 * 需要查詢的欄位（到期、狀態、版本）才拉成獨立欄位。
 */
class Vault(
    private val db: MissyDatabase,
    private val clock: Clock = Clock.System,
) {
    val queries get() = db.vaultQueries
    private val q get() = db.vaultQueries

    // ---------------------------------------------------------------- 錄音場次與分段

    fun saveSession(session: SessionRow) {
        q.insertRecordingSession(
            recording_id = session.recording_id,
            workspace_id = session.workspace_id,
            device_id = session.device_id,
            meeting_id = session.meeting_id,
            brand_id = session.brand_id,
            started_at = session.started_at,
            ended_at = session.ended_at,
            duration_ms = session.duration_ms,
            segment_count = session.segment_count,
            consent_version = session.consent_version,
            audio_expires_at = session.audio_expires_at,
            transcript_expires_at = session.transcript_expires_at,
            interrupted_at = session.interrupted_at,
        )
    }

    fun finishSession(recordingId: String, endedAt: Long?, durationMs: Long, segmentCount: Int, interruptedAt: Long?) {
        q.finishRecordingSession(
            ended_at = endedAt,
            duration_ms = durationMs,
            segment_count = segmentCount.toLong(),
            interrupted_at = interruptedAt,
            recording_id = recordingId,
        )
    }

    fun session(recordingId: String): SessionRow? = q.selectRecordingSession(recordingId).executeAsOneOrNull()

    fun latestSession(): SessionRow? = q.selectLatestRecordingSession().executeAsOneOrNull()

    /** 首頁多場：所有場次，新的在前。 */
    fun allSessions(): List<SessionRow> = q.selectAllRecordingSessions().executeAsList()

    fun interruptedSession(): SessionRow? = q.selectInterruptedRecordingSession().executeAsOneOrNull()

    fun expiredAudioSessions(nowMs: Long): List<SessionRow> = q.selectExpiredAudioSessions(nowMs).executeAsList()

    fun expiredTranscriptSessions(nowMs: Long): List<SessionRow> = q.selectExpiredTranscriptSessions(nowMs).executeAsList()

    fun saveSegment(segment: SegmentRow) {
        q.insertRecordingSegment(
            recording_id = segment.recording_id,
            idx = segment.idx,
            start_ms = segment.start_ms,
            end_ms = segment.end_ms,
            file_path = segment.file_path,
            local_digest = segment.local_digest,
            state = segment.state,
            attempts = segment.attempts,
            failure = segment.failure,
            transcribed_at = segment.transcribed_at,
            audio_removed = segment.audio_removed,
        )
    }

    fun segments(recordingId: String): List<SegmentRow> = q.selectRecordingSegments(recordingId).executeAsList()

    fun segment(recordingId: String, index: Int): SegmentRow? =
        q.selectRecordingSegment(recordingId, index.toLong()).executeAsOneOrNull()

    fun updateSegment(
        recordingId: String,
        index: Int,
        state: String,
        attempts: Int,
        failure: String?,
        transcribedAt: Long?,
        audioRemoved: Boolean,
    ) {
        q.updateSegmentState(
            state = state,
            attempts = attempts.toLong(),
            failure = failure,
            transcribed_at = transcribedAt,
            audio_removed = if (audioRemoved) 1 else 0,
            recording_id = recordingId,
            idx = index.toLong(),
        )
    }

    // ---------------------------------------------------------------- 給畫面的 Flow（只讀這裡，畫面不碰 SQL）

    fun latestSessionFlow(): Flow<SessionRow?> = q.selectLatestRecordingSession().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun allSessionsFlow(): Flow<List<SessionRow>> =
        q.selectAllRecordingSessions().asFlow().mapToList(Dispatchers.IO)

    fun sessionFlow(recordingId: String): Flow<SessionRow?> =
        q.selectRecordingSession(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun interruptedSessionFlow(): Flow<SessionRow?> =
        q.selectInterruptedRecordingSession().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun segmentsFlow(recordingId: String): Flow<List<SegmentRow>> =
        q.selectRecordingSegments(recordingId).asFlow().mapToList(Dispatchers.IO)

    /** 首頁所有場次的逐段狀態：單段完成就要讓進度格跟著動。 */
    fun allSegmentsFlow(): Flow<List<SegmentRow>> =
        q.selectAllRecordingSegments().asFlow().mapToList(Dispatchers.IO)

    fun transcriptLinesFlow(recordingId: String): Flow<List<TranscriptLineRow>> =
        q.selectTranscriptLines(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun transcriptMetaFlow(recordingId: String): Flow<Transcript_meta?> =
        q.selectTranscriptMeta(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun latestDraftFlow(): Flow<DraftRow?> = q.selectLatestDraft().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun allDraftsFlow(): Flow<List<DraftRow>> = q.selectAllDrafts().asFlow().mapToList(Dispatchers.IO)

    fun draftFlow(draftId: String): Flow<DraftRow?> = q.selectDraft(draftId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun lettersFlow(draftId: String): Flow<List<LetterRow>> =
        q.selectLettersForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun todosFlow(draftId: String): Flow<List<TodoRow>> =
        q.selectTodoCardsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun allTodosFlow(): Flow<List<TodoRow>> = q.selectAllTodoCards().asFlow().mapToList(Dispatchers.IO)

    fun pendingFlow(draftId: String): Flow<List<PendingRow>> =
        q.selectPendingQuestionsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun suggestionsFlow(draftId: String): Flow<List<com.toptomcruise.missy.v2.data.db.Suggestion>> =
        q.selectSuggestionsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun speakerNamesFlow(recordingId: String): Flow<List<Speaker_name>> =
        q.selectSpeakerNames(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun mutationsFlow(): Flow<List<MutationRow>> = q.selectMutations().asFlow().mapToList(Dispatchers.IO)

    fun processingFlow(recordingId: String): Flow<ProcessingRow?> =
        q.selectProcessingState(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun allProcessingFlow(): Flow<List<ProcessingRow>> =
        q.selectAllProcessingStates().asFlow().mapToList(Dispatchers.IO)

    fun termsFlow(): Flow<List<Remembered_term>> = q.selectRememberedTerms().asFlow().mapToList(Dispatchers.IO)

    // ---------------------------------------------------------------- 正式逐字稿

    fun transcriptLines(recordingId: String): List<TranscriptLineRow> = q.selectTranscriptLines(recordingId).executeAsList()

    fun appendTranscriptLine(
        recordingId: String,
        ordinal: Int,
        segmentIndex: Int,
        speakerLabel: String,
        startMs: Long,
        endMs: Long,
        text: String,
    ) {
        q.insertTranscriptLine(
            recording_id = recordingId,
            ordinal = ordinal.toLong(),
            segment_index = segmentIndex.toLong(),
            speaker_label = speakerLabel,
            start_ms = startMs,
            end_ms = endMs,
            text = text,
            human_edited = 0,
        )
    }

    /**
     * 以整段取代該段的逐字稿，並在同一個 transaction 更新段落狀態。
     * 只刪這一段的行，其他段（含人工編輯）不動；ordinal 用目前最大值往後配，
     * 舊 ordinal 不會被新行重用，避免畫面快照或 undo 指到別行。
     */
    fun replaceSegmentTranscript(
        recordingId: String,
        segmentIndex: Int,
        lines: List<TranscriptLineInput>,
        state: String,
        attempts: Int,
        failure: String?,
        transcribedAt: Long?,
        audioRemoved: Boolean,
    ) {
        q.transaction {
            val nextOrdinal = (q.selectTranscriptLines(recordingId).executeAsList().maxOfOrNull { it.ordinal } ?: -1L) + 1L
            q.deleteTranscriptLinesForSegment(recordingId, segmentIndex.toLong())
            lines.forEachIndexed { offset, line ->
                q.insertTranscriptLine(
                    recording_id = recordingId,
                    ordinal = nextOrdinal + offset,
                    segment_index = segmentIndex.toLong(),
                    speaker_label = line.speakerLabel,
                    start_ms = line.startMs,
                    end_ms = line.endMs,
                    text = line.text,
                    human_edited = 0,
                )
            }
            q.updateSegmentState(
                state = state,
                attempts = attempts.toLong(),
                failure = failure,
                transcribed_at = transcribedAt,
                audio_removed = if (audioRemoved) 1 else 0,
                recording_id = recordingId,
                idx = segmentIndex.toLong(),
            )
        }
    }

    /** 人改過的句子不因重轉而被蓋掉（D11T：只改這句，不送雲端）。 */
    fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) {
        q.updateTranscriptLineText(text = text, recording_id = recordingId, ordinal = ordinal.toLong())
    }

    fun renameSpeaker(recordingId: String, speakerLabel: String, displayName: String) {
        q.insertSpeakerName(recordingId, speakerLabel, displayName)
    }

    fun speakerNames(recordingId: String): Map<String, String> =
        q.selectSpeakerNames(recordingId).executeAsList().associate { it.speaker_label to it.display_name }

    fun missingRanges(recordingId: String): String = q.selectTranscriptMeta(recordingId).executeAsOneOrNull()?.missing_ranges ?: ""

    fun saveTranscriptMeta(recordingId: String, durationMs: Long, segmentCount: Int, missingRanges: String, completedAt: Long?) {
        q.insertTranscriptMeta(
            recording_id = recordingId,
            duration_ms = durationMs,
            segment_count = segmentCount.toLong(),
            missing_ranges = missingRanges,
            completed_at = completedAt,
        )
    }

    fun deleteTranscript(recordingId: String) {
        q.transaction {
            q.deleteTranscriptLines(recordingId)
            q.deleteTranscriptMeta(recordingId)
        }
    }

    // ---------------------------------------------------------------- 記住的詞

    fun rememberTerm(original: String, replacement: String) {
        q.insertRememberedTerm(original.trim(), replacement.trim(), clock.nowMs())
    }

    fun forgetTerm(original: String) {
        q.deleteRememberedTerm(original)
    }

    /** 最近記住的先；上傳時超過 8 KB 就從這裡的尾端丟。 */
    fun rememberedTerms(): List<RememberedTerm> =
        q.selectRememberedTerms().executeAsList().map { rememberedTerm { original = it.original; replacement = it.replacement } }

    // ---------------------------------------------------------------- 草稿與其投影

    fun saveDraft(
        draft: Draft,
        fetchedAt: Long = clock.nowMs(),
        cards: Map<String, PendingCard> = emptyMap(),
        clearSettingOnSave: String? = null,
    ) {
        q.transaction {
            saveDraftBody(draft, fetchedAt, cards)
            // 補拉記號只能跟新內容在同一個交易清：中斷時兩個一起留著，下次開稿會再補。
            if (clearSettingOnSave != null) q.deleteSetting(clearSettingOnSave)
        }
    }

    /**
     * 補拉的讀、決定、寫都在同一個交易：[prepare] 進到交易裡才執行，網路快照只是它的參數。
     * `fetchedAt` 的預設值在交易前算（呼叫端注入點），佇列與本機卡片則是交易內才讀。
     */
    fun saveDraftPrepared(
        fetchedAt: Long = clock.nowMs(),
        prepare: () -> PreparedDraft,
    ) {
        q.transaction {
            val prepared = prepare()
            saveDraftBody(prepared.draft, fetchedAt, prepared.cards)
            // 決定要留記號時也在同一個交易寫，才不會被中間另一個補拉清掉。
            prepared.markSettingKey?.let { q.putSetting(it, "1") }
            prepared.clearSettingKey?.let { q.deleteSetting(it) }
        }
    }

    private fun saveDraftBody(draft: Draft, fetchedAt: Long, cards: Map<String, PendingCard>) {
        // 補拉同一份草稿時，雲端 payload 沒有本機的「已看過」；保留較新的本機 read_at。
        val existingReadAt = q.selectDraft(draft.draftId).executeAsOneOrNull()?.read_at
        val remoteReadAt = draft.readAtOrNull
        val localReadAtMs = readAtMillis(existingReadAt)
        val remoteReadAtMs = remoteReadAt?.toEpochMs()
        val readAt = when {
            remoteReadAt == null -> existingReadAt
            localReadAtMs != null && localReadAtMs >= (remoteReadAtMs ?: Long.MIN_VALUE) -> existingReadAt
            else -> ProtoJson.write(remoteReadAt)
        }
        q.insertDraft(
            draft_id = draft.draftId,
            workspace_id = draft.workspaceId,
            recording_id = draft.recordingId,
            revision = draft.revision,
            state = draft.state.name,
            read_at = readAt,
            summary_json = ProtoJson.write(draft.summary),
            framework_json = ProtoJson.write(draft.framework),
            evidence_json = draft.evidenceList.joinToString(",") { ProtoJson.write(it) },
            transcript_meta_json = ProtoJson.write(draft.transcript),
            items_json = draft.itemsList.joinToString(",") { ProtoJson.write(it) },
            brand_facts_json = draft.brandFactsList.joinToString(",") { ProtoJson.write(it) },
            payload_json = ProtoJson.write(draft),
            fetched_at = fetchedAt,
        )
        q.deleteLettersForDraft(draft.draftId)
        for (letter in draft.lettersList) saveLetter(letter)
        q.deleteTodoCardsForDraft(draft.draftId)
        for (todo in draft.todosList) saveTodo(todo)
        q.deletePendingQuestionsForDraft(draft.draftId)
        // 忙碌或較新的本機卡片由呼叫端整張傳進來；其他一律照雲端規則換卡。
        for (pending in draft.pendingList) {
            savePending(cards[pending.pendingId] ?: PendingCard(pending, answerFromFact(draft, pending)))
        }
        for (fact in draft.brandFactsList) saveBrandFact(fact)
    }

    /** 本機 read_at 可能是 markDraftRead 寫的 ISO 或舊版 ProtoJson 的 RFC3339（含引號）。 */
    private fun readAtMillis(raw: String?): Long? = raw?.trim()?.trim('"')?.let {
        runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull()
    }

    /** 雲端內容換成待查卡只有這一條規則：ANSWERED 才有字，等於可確認原句時是空的。 */
    fun answerFromFact(draft: Draft, pending: PendingQuestion): String {
        if (pending.status != PendingStatus.PENDING_STATUS_ANSWERED) return ""
        val fact = draft.brandFactsList.firstOrNull { it.pendingId == pending.pendingId }?.text.orEmpty()
        val confirmed = com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(draft, pending.pendingId)
        return if (fact == confirmed) "" else fact
    }

    fun answerFromFact(pending: PendingQuestion): String {
        val draftId = pendingDraftId(pending.pendingId) ?: return ""
        return runCatching { answerFromFact(draft(draftId), pending) }.getOrDefault("")
    }

    fun draftRow(draftId: String): DraftRow? = q.selectDraft(draftId).executeAsOneOrNull()

    fun draftForRecording(recordingId: String): DraftRow? = q.selectDraftForRecording(recordingId).executeAsOneOrNull()

    fun latestDraft(): DraftRow? = q.selectLatestDraft().executeAsOneOrNull()

    fun allDrafts(): List<DraftRow> = q.selectAllDrafts().executeAsList()

    fun draft(draftId: String): Draft = draftRow(draftId)?.let { parseDraft(it.payload_json) } ?: error("找不到草稿 $draftId")

    fun markDraftRead(draftId: String, readAtIso: String) {
        q.updateDraftReadAt(read_at = readAtIso, draft_id = draftId)
    }

    fun letters(draftId: String): List<Letter> =
        q.selectLettersForDraft(draftId).executeAsList().map { parseLetter(it.payload_json) }

    fun letter(letterId: String): Letter? = q.selectLetter(letterId).executeAsOneOrNull()?.let { parseLetter(it.payload_json) }

    /** 人改過的欄位整欄歸人；humans 這個集合是合併衝突時的唯一依據。 */
    fun saveLetter(letter: Letter) {
        val human = letter.ownershipList.filter { it.owner == com.toptomcruise.missy.v2.FieldOwner.FIELD_OWNER_HUMAN }.joinToString(",") { it.field.name }
        // 既有信稿走 UPDATE，rowid 不變，清單順序才留得住（INSERT OR REPLACE 會換 rowid 排到最後）。
        if (q.selectLetter(letter.letterId).executeAsOneOrNull() != null) {
            q.updateLetter(
                revision = letter.revision,
                human_fields = human,
                payload_json = ProtoJson.write(letter),
                letter_id = letter.letterId,
            )
        } else {
            q.insertLetter(
                letter_id = letter.letterId,
                draft_id = letter.draftId,
                channel = letter.channel.name,
                revision = letter.revision,
                human_fields = human,
                payload_json = ProtoJson.write(letter),
            )
        }
    }

    fun humanFields(letterId: String): Set<String> =
        q.selectLetter(letterId).executeAsOneOrNull()?.human_fields?.split(",")?.filter { it.isNotEmpty() }?.toSet() ?: emptySet()

    fun todos(draftId: String): List<TodoCard> =
        q.selectTodoCardsForDraft(draftId).executeAsList().map { parseTodo(it.payload_json) }

    fun saveTodo(todo: TodoCard) {
        // 稍後／復原只是改狀態：走 UPDATE 保留 rowid，卡片才回到原位而不是清單最後。
        if (q.selectTodoCard(todo.todoId).executeAsOneOrNull() != null) {
            q.updateTodoCard(
                state = todo.state.name,
                snoozed_until = todo.snoozedUntilOrNull?.toEpochMs(),
                revision = todo.revision,
                payload_json = ProtoJson.write(todo),
                todo_id = todo.todoId,
            )
        } else {
            q.insertTodoCard(
                todo_id = todo.todoId,
                draft_id = todo.draftId,
                state = todo.state.name,
                snoozed_until = todo.snoozedUntilOrNull?.toEpochMs(),
                revision = todo.revision,
                payload_json = ProtoJson.write(todo),
            )
        }
    }

    fun todo(todoId: String): TodoCard? = q.selectTodoCard(todoId).executeAsOneOrNull()?.let { parseTodo(it.payload_json) }

    fun pending(draftId: String): List<PendingQuestion> =
        q.selectPendingQuestionsForDraft(draftId).executeAsList().map { parsePending(it.payload_json) }

    fun pendingRows(draftId: String): List<PendingRow> = q.selectPendingQuestionsForDraft(draftId).executeAsList()

    fun pendingRow(pendingId: String): PendingRow? = q.selectPendingQuestion(pendingId).executeAsOneOrNull()

    /** A：這一題可確認的陳述（沒有就是 null）；畫面只拿這個值，不自己推。 */
    fun confirmableStatement(draftId: String, pendingId: String): String? {
        val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return null
        return com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(parseDraft(row.payload_json), pendingId)
    }

    fun pendingCard(pendingId: String): PendingCard? {
        val row = pendingRow(pendingId) ?: return null
        return PendingCard(parsePending(row.payload_json), row.local_answer)
    }

    fun savePending(card: PendingCard) {
        val pending = card.question
        q.insertPendingQuestion(
            pending_id = pending.pendingId,
            draft_id = pending.draftId,
            workspace_id = pending.workspaceId,
            question_key = pending.questionKey,
            status = pending.status.name,
            revision = pending.revision,
            local_answer = card.answer,
            payload_json = ProtoJson.write(pending),
        )
    }

    fun updatePending(card: PendingCard) {
        val pending = card.question
        // UPDATE 連 payload_json 一起換，不重插一列：待查順序照雲端草稿，不因補答跳到最後。
        q.updatePendingQuestionState(
            status = pending.status.name,
            revision = pending.revision,
            local_answer = card.answer,
            payload_json = ProtoJson.write(pending),
            pending_id = pending.pendingId,
        )
    }

    fun saveBrandFact(fact: BrandFact) {
        q.insertBrandFact(
            brand_fact_id = fact.brandFactId,
            workspace_id = fact.workspaceId,
            brand_id = fact.brandId,
            pending_id = fact.pendingId,
            text = fact.text,
            created_at = fact.createdAtOrNull?.toEpochMs() ?: clock.nowMs(),
        )
    }

    fun brandFacts(draftId: String): List<BrandFactRow> = q.selectBrandFactsForDraft(draftId).executeAsList()

    fun saveSuggestion(suggestion: Suggestion) {
        val draftId = letter(suggestion.letterId)?.draftId ?: ""
        q.insertSuggestion(
            suggestion_id = suggestion.suggestionId,
            letter_id = suggestion.letterId,
            draft_id = draftId,
            state = suggestion.state.name,
            payload_json = ProtoJson.write(suggestion),
        )
    }

    fun suggestions(letterId: String): List<Suggestion> =
        q.selectSuggestionsForLetter(letterId).executeAsList().map {
            Suggestion.newBuilder().also { builder -> ProtoJson.parseInto(it.payload_json, builder) }.build()
        }

    fun suggestion(suggestionId: String): Suggestion? =
        q.selectSuggestion(suggestionId).executeAsOneOrNull()?.let {
            Suggestion.newBuilder().also { builder -> ProtoJson.parseInto(it.payload_json, builder) }.build()
        }

    fun suggestionDraftId(suggestionId: String): String? = q.selectSuggestion(suggestionId).executeAsOneOrNull()?.draft_id

    fun letterDraftId(letterId: String): String? = q.selectLetter(letterId).executeAsOneOrNull()?.draft_id

    fun todoDraftId(todoId: String): String? = q.selectTodoCard(todoId).executeAsOneOrNull()?.draft_id

    fun pendingDraftId(pendingId: String): String? = q.selectPendingQuestion(pendingId).executeAsOneOrNull()?.draft_id

    // ---------------------------------------------------------------- 待決 mutation 與回執

    fun insertMutation(mutation: PendingMutation) {
        q.insertMutation(
            client_mutation_id = mutation.clientMutationId,
            entity_id = mutation.entityId,
            kind = mutation.kind.name,
            field_ = mutation.field,
            base_revision = mutation.baseRevision,
            body_json = mutation.bodyJson,
            not_before = mutation.notBefore,
            status = mutation.status.name,
            attempts = mutation.attempts.toLong(),
            last_error = mutation.lastError,
            pre_image_json = mutation.preImageJson,
            created_at = mutation.createdAt,
        )
    }

    fun mutations(): List<PendingMutation> = q.selectMutations().executeAsList().map { it.toDomain() }

    /** 同一個同步實體的變更：信稿、附件與對它的建議決定算同一組，嚴格照寫入順序。 */
    fun mutationsForSyncEntity(entityId: String): List<PendingMutation> =
        mutations().filter { syncEntityId(it) == entityId }

    fun syncEntityId(row: PendingMutation): String =
        if (row.kind == MutationKind.SUGGESTION_DECISION) suggestion(row.entityId)?.letterId ?: row.entityId else row.entityId

    /** 同一個實體上的所有變更（含等待中與被拒絕）；重送與放棄都要看整組。 */
    fun mutationsForEntity(entityId: String): List<PendingMutation> =
        q.selectMutationsForEntity(entityId).executeAsList().map { it.toDomain() }

    fun mutation(id: String): PendingMutation? = q.selectMutation(id).executeAsOneOrNull()?.toDomain()

    fun deleteMutation(id: String) {
        q.deleteMutation(id)
    }

    /** 同一個實體、同一個意圖有了更新的變更：[rows] 裡較舊、被拒絕的就不用再處理。
     *  版本衝突是「這個實體停住」的記號，只能由使用者重試或放棄清掉，不能被下一次編輯默默取代。 */
    fun deleteSupersededRejections(entityId: String, rows: List<PendingMutation>, kind: MutationKind, field: String) {
        for (row in rows) {
            if (row.entityId == entityId && row.kind == kind && row.field == field &&
                row.status == MutationStatus.REJECTED && row.lastError != MutationRejection.CODE_CONFLICT
            ) {
                deleteMutation(row.clientMutationId)
            }
        }
    }

    fun noteMutationAttempt(id: String, attempts: Int, error: String?) {
        q.noteMutationAttempt(attempts.toLong(), error, id)
    }

    /** 重試：同一個 rowid 換新 id，內容與 preimage 不動，所以附件不會少。 */
    fun retryMutation(oldId: String, newId: String, notBefore: Long) {
        q.retryMutation(
            new_id = newId,
            not_before = notBefore,
            status = MutationStatus.PENDING.name,
            old_id = oldId,
        )
    }

    fun updateMutationNotBefore(id: String, notBefore: Long) {
        q.updateMutationNotBefore(notBefore, id)
    }

    fun updateMutationPreImage(id: String, json: String) {
        q.updateMutationPreImage(json, id)
    }

    /** 把「對版本與佇列的改動」放進同一個 SQLite 交易：重試與放棄都不會只做一半。 */
    fun transaction(block: () -> Unit) {
        q.transaction { block() }
    }

    fun <T> transactionResult(block: () -> T): T = q.transactionWithResult { block() }

    /** 被拒絕的變更不刪（使用者的字還在），只標狀態與可顯示的原因類別。 */
    fun rejectMutation(id: String, reason: String) {
        q.rejectMutation(status = MutationStatus.REJECTED.name, last_error = reason, client_mutation_id = id)
    }

    fun insertReceipt(id: String, receiptJson: String, status: String, revision: Long, appliedAt: Long) {
        q.insertReceipt(id, receiptJson, status, revision, appliedAt)
    }

    fun receipt(id: String): ReceiptRow? = q.selectReceipt(id).executeAsOneOrNull()

    // ---------------------------------------------------------------- 設定與處理進度

    fun putSetting(key: String, value: String) = q.putSetting(key, value)

    fun setting(key: String): String? = q.selectSetting(key).executeAsOneOrNull()

    fun settings(): Map<String, String> =
        q.selectAllSettings().executeAsList().associate { it.key to it.value_ }

    fun setSetting(key: String, value: String) {
        q.putSetting(key, value)
    }

    fun clearSetting(key: String) {
        q.deleteSetting(key)
    }

    fun putProcessing(recordingId: String, phase: String, detail: String) {
        q.putProcessingState(recordingId, phase, detail, clock.nowMs())
    }

    fun processing(recordingId: String): ProcessingRow? = q.selectProcessingState(recordingId).executeAsOneOrNull()

    fun latestProcessing(): ProcessingRow? = q.selectLatestProcessingState().executeAsOneOrNull()

    // ---------------------------------------------------------------- proto JSON

    private fun parseDraft(json: String): Draft = Draft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun parseLetter(json: String): Letter = Letter.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun parseTodo(json: String): TodoCard = TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun parsePending(json: String): PendingQuestion =
        PendingQuestion.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun MutationRow.toDomain(): PendingMutation = PendingMutation(
        clientMutationId = client_mutation_id,
        entityId = entity_id,
        kind = MutationKind.valueOf(kind),
        field = field_,
        baseRevision = base_revision,
        bodyJson = body_json,
        notBefore = not_before,
        status = MutationStatus.valueOf(status),
        attempts = attempts.toInt(),
        lastError = last_error,
        preImageJson = pre_image_json,
        createdAt = created_at,
    )
}

/** 補拉在交易裡算好的結果：要存的整份草稿、卡片，以及成功時要一起清掉的記號。 */
data class PreparedDraft(
    val draft: Draft,
    val cards: Map<String, PendingCard> = emptyMap(),
    val clearSettingKey: String? = null,
    val markSettingKey: String? = null,
)
