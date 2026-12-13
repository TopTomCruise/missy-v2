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
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.DueReminderRecord
import com.toptomcruise.missy.v2.data.domain.DueReminderState
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.ZoneId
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
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    /** 待辦寫入後通知提醒排程器重算；提醒只依 Vault 當下資料決定，不在這裡推。 */
    var todosChangedListener: (() -> Unit)? = null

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

    fun sessionFlow(recordingId: String): Flow<SessionRow?> =
        q.selectRecordingSession(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun interruptedSessionFlow(): Flow<SessionRow?> =
        q.selectInterruptedRecordingSession().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun segmentsFlow(recordingId: String): Flow<List<SegmentRow>> =
        q.selectRecordingSegments(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun transcriptLinesFlow(recordingId: String): Flow<List<TranscriptLineRow>> =
        q.selectTranscriptLines(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun transcriptMetaFlow(recordingId: String): Flow<Transcript_meta?> =
        q.selectTranscriptMeta(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun latestDraftFlow(): Flow<DraftRow?> = q.selectLatestDraft().asFlow().mapToOneOrNull(Dispatchers.IO)

    fun draftFlow(draftId: String): Flow<DraftRow?> = q.selectDraft(draftId).asFlow().mapToOneOrNull(Dispatchers.IO)

    fun lettersFlow(draftId: String): Flow<List<LetterRow>> =
        q.selectLettersForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun todosFlow(draftId: String): Flow<List<TodoRow>> =
        q.selectTodoCardsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun pendingFlow(draftId: String): Flow<List<PendingRow>> =
        q.selectPendingQuestionsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun suggestionsFlow(draftId: String): Flow<List<com.toptomcruise.missy.v2.data.db.Suggestion>> =
        q.selectSuggestionsForDraft(draftId).asFlow().mapToList(Dispatchers.IO)

    fun speakerNamesFlow(recordingId: String): Flow<List<Speaker_name>> =
        q.selectSpeakerNames(recordingId).asFlow().mapToList(Dispatchers.IO)

    fun mutationsFlow(): Flow<List<MutationRow>> = q.selectMutations().asFlow().mapToList(Dispatchers.IO)

    fun processingFlow(recordingId: String): Flow<ProcessingRow?> =
        q.selectProcessingState(recordingId).asFlow().mapToOneOrNull(Dispatchers.IO)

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
        localAnswers: Map<String, String> = emptyMap(),
        confirmedTodos: List<TodoCard> = draft.todosList,
    ) {
        q.transaction {
            q.insertDraft(
                draft_id = draft.draftId,
                workspace_id = draft.workspaceId,
                recording_id = draft.recordingId,
                revision = draft.revision,
                state = draft.state.name,
                read_at = draft.readAtOrNull?.let { ProtoJson.write(it) },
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
            // 先留下舊卡：刪掉重建後才比得出期限是否真的改了（舊日期的 PENDING 要失效）。
            val previousTodos = q.selectTodoCardsForDraft(draft.draftId).executeAsList()
                .associate { it.todo_id to parseTodo(it.payload_json) }
            q.deleteTodoCardsForDraft(draft.draftId)
            for (todo in draft.todosList) saveTodoRow(todo, previousTodos[todo.todoId], fromServer = true)
            q.deletePendingQuestionsForDraft(draft.draftId)
            // 等待中／被拒絕的答案不能被較舊的回應清掉：呼叫端把要保留的 local_answer 傳進來。
            for (pending in draft.pendingList) savePending(pending, localAnswer = localAnswers[pending.pendingId] ?: answerFromFact(draft, pending))
            for (fact in draft.brandFactsList) saveBrandFact(fact)
            // 這份草稿是雲端來的（或測試種子）：記下權威快照，提醒才不會被後來的樂觀本機狀態帶偏。
            for (todo in confirmedTodos) saveConfirmedTodo(todo)
        }
        notifyTodosChanged()
    }

    /** 已送達的補答從雲端事實還原，重新讀取或換手機才不會變成「你確認這句沒問題」；確認的那一句不算他打的字。 */
    private fun answerFromFact(draft: Draft, pending: PendingQuestion): String {
        if (pending.status != PendingStatus.PENDING_STATUS_ANSWERED) return ""
        val fact = draft.brandFactsList.firstOrNull { it.pendingId == pending.pendingId }?.text.orEmpty()
        val confirmed = com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(draft, pending.pendingId)
        return if (fact == confirmed) "" else fact
    }

    fun draftRow(draftId: String): DraftRow? = q.selectDraft(draftId).executeAsOneOrNull()

    fun draftForRecording(recordingId: String): DraftRow? = q.selectDraftForRecording(recordingId).executeAsOneOrNull()

    fun latestDraft(): DraftRow? = q.selectLatestDraft().executeAsOneOrNull()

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

    fun saveTodo(todo: TodoCard, action: TodoActionKind? = null) {
        q.transaction {
            val saved = saveTodoRow(todo, todo(todo.todoId), action = action)
            val confirmed = confirmedTodo(saved.todoId)
            // 直接改期限（不是待送出的狀態操作）時，權威快照的期限也要跟上；狀態仍以雲端為底。
            if (confirmed != null && confirmed.due != saved.due) {
                saveConfirmedTodo(confirmed.toBuilder().setDue(saved.due).build())
            }
            // 沒有未決操作時，這次寫入就是本機的權威狀態（測試直接改期、復原都走這裡）。
            if (mutationsForEntity(saved.todoId).isEmpty()) saveConfirmedTodo(saved)
        }
        notifyTodosChanged()
    }

    /**
     * 寫卡與「提醒資格」在同一個交易：加入或設定期限時就決定這一對是 PENDING 還是 SKIPPED，
     * 程序在第一次排程前被殺，重啟後才分得出「早上七點半前設的」與「下午才設的」。
     */
    private fun saveTodoRow(
        todo: TodoCard,
        previous: TodoCard?,
        action: TodoActionKind? = null,
        fromServer: Boolean = false,
    ): TodoCard {
        // ADDED 的「稍後」只是晚點再看：時間到就等於沒設，不把過期時間帶到畫面。
        val now = clock.nowMs()
        val saved = if (
            todo.state == TodoState.TODO_STATE_ADDED &&
            todo.hasSnoozedUntil() &&
            todo.snoozedUntil.toEpochMs() <= now
        ) {
            todo.toBuilder().clearSnoozedUntil().build()
        } else {
            todo
        }
        // 稍後／復原只是改狀態：走 UPDATE 保留 rowid，卡片才回到原位而不是清單最後。
        if (q.selectTodoCard(saved.todoId).executeAsOneOrNull() != null) {
            q.updateTodoCard(
                state = saved.state.name,
                snoozed_until = saved.snoozedUntilOrNull?.toEpochMs(),
                revision = saved.revision,
                payload_json = ProtoJson.write(saved),
                todo_id = saved.todoId,
            )
        } else {
            q.insertTodoCard(
                todo_id = saved.todoId,
                draft_id = saved.draftId,
                state = saved.state.name,
                snoozed_until = saved.snoozedUntilOrNull?.toEpochMs(),
                revision = saved.revision,
                payload_json = ProtoJson.write(saved),
            )
        }
        rememberReminderEligibility(saved, previous, action, fromServer)
        return saved
    }

    private fun rememberReminderEligibility(
        saved: TodoCard,
        previous: TodoCard?,
        action: TodoActionKind?,
        fromServer: Boolean,
    ) {
        val zone = zone()
        val confirmed = confirmedTodo(saved.todoId)
        val wasAdded = confirmed?.state == TodoState.TODO_STATE_ADDED ||
            (confirmed == null && previous?.state == TodoState.TODO_STATE_ADDED)
        // 期限是否真的改了，看期限本身，不看 state：完成／移除不改期限，4 秒內復原要留著資格。
        val oldDate = previous?.let { DueReminder.dueDateOf(it, zone) } ?: confirmed?.let { DueReminder.dueDateOf(it, zone) }
        val newDue = DueReminder.dueDateOf(saved, zone)
        if (oldDate != null && oldDate != newDue) {
            // 真的改期（或期限被拿掉）：舊日期的待排提醒失效；已響的 SHOWN 一律留著去重。
            q.deletePendingDueReminder(saved.todoId, oldDate.toString())
        }
        val isAdded = saved.state == TodoState.TODO_STATE_ADDED
        // 同一張卡連按兩次加入（第一個加入還在等待中）不是新的一次加入，不能把先前的資格重設。
        val forTodo = mutationsForEntity(saved.todoId)
        val pendingAdds = forTodo.count {
            it.status != MutationStatus.REJECTED && todoKindOf(it) == TodoActionKind.TODO_ACTION_KIND_ADD
        }
        // 只有「這次真的是加入」才算新加入：action=ADD、直接從未決寫成已加入，或雲端補拉且本機沒有等待中的加入。
        val freshAdd = isAdded && !wasAdded &&
            (
                previous?.state != TodoState.TODO_STATE_ADDED ||
                    action == TodoActionKind.TODO_ACTION_KIND_ADD ||
                    (fromServer && pendingAdds == 0)
                ) &&
            pendingAdds <= 1
        if (newDue != null) {
            when {
                // 新的一次加入（含被拒絕後重按、復原後再加）：先收回舊資格，再依現在時間重算。
                freshAdd -> q.deletePendingDueReminder(saved.todoId, newDue.toString())
                // 復原回「還沒決定」（例如 4 秒內收回加入）：原本就沒有資格，不能留下待排紀錄。
                !isAdded && saved.state == TodoState.TODO_STATE_SUGGESTED &&
                    (wasAdded || previous?.state == TodoState.TODO_STATE_ADDED) ->
                    q.deletePendingDueReminder(saved.todoId, newDue.toString())
            }
        }
        val newDate = if (isAdded) newDue else null
        if (newDate == null) return
        val firstEligible = if (confirmed == null) {
            previous == null || previous.state != TodoState.TODO_STATE_ADDED || oldDate != newDate
        } else {
            freshAdd || oldDate != newDate
        }
        if (!firstEligible) return
        val state = if (clock.nowMs() < DueReminder.reminderAtMs(newDate, zone)) {
            DueReminderState.PENDING
        } else {
            DueReminderState.SKIPPED
        }
        q.insertDueReminderIfAbsent(
            todo_id = saved.todoId,
            due_date = newDate.toString(),
            state = state.name,
            updated_at = clock.nowMs(),
        )
    }

    private fun notifyTodosChanged() {
        todosChangedListener?.invoke()
    }

    fun todo(todoId: String): TodoCard? = q.selectTodoCard(todoId).executeAsOneOrNull()?.let { parseTodo(it.payload_json) }

    fun allTodos(): List<TodoCard> = q.selectTodoCards().executeAsList().map { parseTodo(it.payload_json) }

    /** 之後首頁用：今天到期、過期未處理都只算仍「已加入」的；期限日只存在 payload，日期比較在記憶體。 */
    fun todosDueOn(date: java.time.LocalDate, zone: java.time.ZoneId): List<TodoCard> = addedTodos()
        .filter { DueReminder.dueDateOf(it, zone) == date }
        .sortedWith(compareBy({ it.due.dueDate }, { it.todoId }))

    fun overdueTodos(today: java.time.LocalDate, zone: java.time.ZoneId): List<TodoCard> = addedTodos()
        .filter { DueReminder.dueDateOf(it, zone)?.isBefore(today) == true }
        .sortedWith(compareBy({ it.due.dueDate }, { it.todoId }))

    // ---------------------------------------------------------------- 期限提醒紀錄

    private fun addedTodos(): List<TodoCard> =
        q.selectAddedTodoCards().executeAsList().map { parseTodo(it.payload_json) }

    fun dueReminders(): List<DueReminderRecord> = q.selectDueReminders().executeAsList().map {
        DueReminderRecord(todoId = it.todo_id, dueDate = it.due_date, state = DueReminderState.valueOf(it.state))
    }

    fun putDueReminder(todoId: String, dueDate: String, state: DueReminderState) {
        q.insertDueReminder(todo_id = todoId, due_date = dueDate, state = state.name, updated_at = clock.nowMs())
    }

    fun setDueReminderState(todoId: String, dueDate: String, state: DueReminderState) {
        q.updateDueReminderState(state = state.name, updated_at = clock.nowMs(), todo_id = todoId, due_date = dueDate)
    }

    /** 回覆回執成功但新期限還沒補拉回來：先隔離舊日期的提醒，不要讓它照舊響。 */
    fun markDueUnconfirmed(todoId: String) {
        setSetting("due_unconfirmed:$todoId", "1")
    }

    fun clearDueUnconfirmed(todoId: String) {
        clearSetting("due_unconfirmed:$todoId")
    }

    fun unconfirmedDueTodos(): Set<String> =
        q.selectSettingKeysWithPrefix("due_unconfirmed:").executeAsList()
            .map { it.removePrefix("due_unconfirmed:") }
            .toSet()

    /** 回執成功、補拉失敗的草稿；下次 Worker／開 App 自己再試，不等使用者點開。 */
    fun pendingRefreshDraftIds(): List<String> =
        q.selectSettingKeysWithPrefix("draft_needs_refresh:").executeAsList()
            .map { it.removePrefix("draft_needs_refresh:") }

    /**
     * 提醒的資料來源：雲端最後確認的快照＋還在等送出的操作。
     * 畫面可以保留被拒絕的本機字，但被拒絕的操作不能讓提醒誤響（A4／A5）。
     */
    fun reminderTodos(): List<TodoCard> = allTodos().map { reminderOf(it) }

    fun reminderTodo(todoId: String): TodoCard? = todo(todoId)?.let { reminderOf(it) }

    fun saveConfirmedTodo(todo: TodoCard) {
        setSetting("confirmed_todo:${todo.todoId}", ProtoJson.write(todo))
    }

    /**
     * 回執套用後推進權威快照：只套「這一筆」操作到既有快照上。
     * 不能拿本機卡片（可能已被後面還沒送出的操作改過）當權威，否則後一筆被拒絕時會留下錯的狀態。
     */
    fun applyConfirmedTodoAction(mutation: PendingMutation, revision: Long) {
        val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val base = confirmedTodo(mutation.entityId) ?: todo(mutation.entityId) ?: return
        val next = when (action.kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> base.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> base.toBuilder()
                .setState(if (base.state == TodoState.TODO_STATE_ADDED) TodoState.TODO_STATE_ADDED else TodoState.TODO_STATE_SNOOZED)
                .apply { if (action.hasSnoozeUntil()) snoozedUntil = action.snoozeUntil }
            TodoActionKind.TODO_ACTION_KIND_COMPLETE -> base.toBuilder()
                .setState(TodoState.TODO_STATE_DONE)
                .clearSnoozedUntil()
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> base.toBuilder()
                .setState(TodoState.TODO_STATE_DISMISSED)
            else -> return // REPLY 的新期限要等補拉
        }.setRevision(revision).build()
        saveConfirmedTodo(next)
    }

    private fun confirmedTodo(todoId: String): TodoCard? {
        val json = setting("confirmed_todo:$todoId") ?: return null
        return runCatching {
            TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
        }.getOrNull()
    }

    private fun reminderOf(local: TodoCard): TodoCard {
        val base = confirmedTodo(local.todoId) ?: local
        // REJECTED 留給人重試，但不參與提醒；SENT 還在等回執，仍算有效。
        val waiting = mutationsForEntity(local.todoId).filter { it.status != MutationStatus.REJECTED }
        if (waiting.isEmpty()) return base
        var state = base.state
        var snoozed: com.google.protobuf.Timestamp? = if (base.hasSnoozedUntil()) base.snoozedUntil else null
        for (mutation in waiting) {
            when (todoKindOf(mutation)) {
                TodoActionKind.TODO_ACTION_KIND_ADD -> {
                    state = TodoState.TODO_STATE_ADDED
                    snoozed = null
                }
                TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                    if (state != TodoState.TODO_STATE_ADDED) state = TodoState.TODO_STATE_SNOOZED
                    if (local.hasSnoozedUntil()) snoozed = local.snoozedUntil
                }
                TodoActionKind.TODO_ACTION_KIND_REMOVE -> state = TodoState.TODO_STATE_DISMISSED
                TodoActionKind.TODO_ACTION_KIND_COMPLETE -> state = TodoState.TODO_STATE_DONE
                else -> Unit // REPLY 的期限等補拉，先不猜
            }
        }
        val card = base.toBuilder().setState(state)
        if (snoozed != null) card.setSnoozedUntil(snoozed) else card.clearSnoozedUntil()
        return card.build()
    }

    private fun todoKindOf(mutation: PendingMutation): TodoActionKind? = runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().kind
    }.getOrNull()

    fun pending(draftId: String): List<PendingQuestion> =
        q.selectPendingQuestionsForDraft(draftId).executeAsList().map { parsePending(it.payload_json) }

    fun pendingRows(draftId: String): List<PendingRow> = q.selectPendingQuestionsForDraft(draftId).executeAsList()

    fun pendingRow(pendingId: String): PendingRow? = q.selectPendingQuestion(pendingId).executeAsOneOrNull()

    /** A：這一題可確認的陳述（沒有就是 null）；畫面只拿這個值，不自己推。 */
    fun confirmableStatement(draftId: String, pendingId: String): String? {
        val row = q.selectDraft(draftId).executeAsOneOrNull() ?: return null
        return com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(parseDraft(row.payload_json), pendingId)
    }

    fun savePending(pending: PendingQuestion, localAnswer: String) {
        q.insertPendingQuestion(
            pending_id = pending.pendingId,
            draft_id = pending.draftId,
            workspace_id = pending.workspaceId,
            question_key = pending.questionKey,
            status = pending.status.name,
            revision = pending.revision,
            local_answer = localAnswer,
            payload_json = ProtoJson.write(pending),
        )
    }

    fun updatePending(pendingId: String, status: PendingStatus, revision: Long, localAnswer: String) {
        val row = q.selectPendingQuestion(pendingId).executeAsOneOrNull() ?: return
        // UPDATE 連 payload_json 一起換，不重插一列：待查順序照雲端草稿，不因補答跳到最後。
        q.updatePendingQuestionState(
            status = status.name,
            revision = revision,
            local_answer = localAnswer,
            payload_json = ProtoJson.write(
                PendingQuestion.newBuilder().apply { ProtoJson.parseInto(row.payload_json, this) }
                    .setStatus(status)
                    .setRevision(revision)
                    .build(),
            ),
            pending_id = pendingId,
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

    /** 同一個實體上的所有變更（含等待中與被拒絕）；重送與放棄都要看整組。 */
    fun mutationsForEntity(entityId: String): List<PendingMutation> =
        q.selectMutationsForEntity(entityId).executeAsList().map { it.toDomain() }

    fun mutation(id: String): PendingMutation? = q.selectMutation(id).executeAsOneOrNull()?.toDomain()

    fun deleteMutation(id: String) {
        q.deleteMutation(id)
    }

    /** 同一個意圖有了更新的變更：[rows] 裡較舊、被拒絕的就不用再處理。 */
    fun deleteSupersededRejections(rows: List<PendingMutation>, kind: MutationKind, field: String) {
        for (row in rows) {
            if (row.kind == kind && row.field == field && row.status == MutationStatus.REJECTED) deleteMutation(row.clientMutationId)
        }
    }

    fun noteMutationAttempt(id: String, attempts: Int, error: String?) {
        q.noteMutationAttempt(attempts.toLong(), error, id)
    }

    fun rebaseMutation(id: String, baseRevision: Long, bodyJson: String) {
        q.rebaseMutation(base_revision = baseRevision, body_json = bodyJson, client_mutation_id = id)
    }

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

    private fun parseTodo(json: String): TodoCard {
        val todo = TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
        // 已加入的「稍後」時間到就等於沒設；不清狀態、不影響提醒。
        return if (
            todo.state == TodoState.TODO_STATE_ADDED &&
            todo.hasSnoozedUntil() &&
            todo.snoozedUntil.toEpochMs() <= clock.nowMs()
        ) {
            todo.toBuilder().clearSnoozedUntil().build()
        } else {
            todo
        }
    }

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
