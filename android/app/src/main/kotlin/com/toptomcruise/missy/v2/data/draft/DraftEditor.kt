package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.FieldOwnership
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import java.util.UUID

/** 測試要固定 id 才好對帳；正式路徑用 UUID。 */
fun interface ClientIds {
    fun nextClientMutationId(): String

    companion object {
        val Uuid = ClientIds { "cm_" + UUID.randomUUID().toString().replace("-", "") }
    }
}

/**
 * 會後草稿的唯一寫入端：所有變更先寫本機（0ms 生效）與待決佇列，再交給 MutationSender。
 * 4 秒復原窗只存在手機；窗內 undo 會把佇列整筆刪掉，雲端什麼都不會收到（undo-window 向量）。
 */
class DraftEditor(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val schedule: (Long) -> Unit,
    /** REPLY 要帶裝置時區（IANA），雲端才能把「這週五前」換算成當地日期。 */
    private val timezone: () -> String = { java.util.TimeZone.getDefault().id },
    private val ids: ClientIds = ClientIds.Uuid,
) {
    // ---------------------------------------------------------------- 待查

    /**
     * A：事實只能來自使用者認可的明確陳述。
     * `CONFIRM`／`TEXT` 的文字空白時不寫本機、不進佇列、回 null（雲端也會回 400，不能先假裝補好）。
     * `NOT_DISCUSSED`／`NEVER_ASK_AGAIN` 一律不帶文字，也不會產生品牌事實。
     */
    fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
        val row = vault.pendingRow(pendingId) ?: return null
        val pending = PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
        val (status, factText) = when (kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            -> {
                val statement = text.trim()
                if (statement.isEmpty()) return null
                PendingStatus.PENDING_STATUS_ANSWERED to statement
            }
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED to ""
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN to ""
            else -> return null
        }
        // 「確認無誤」沒有使用者打的字：本機答案留空，畫面才分得出「你確認這句沒問題」與「你補的：…」。
        // 「不用再問」可以復原，原本補的字先留著，復原才拿得回來。
        val localAnswer = when (kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> ""
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> row.local_answer
            else -> factText
        }
        val id = ids.nextClientMutationId()
        val body = Mutations.pendingAnswer(
            Mutations.ref(pending.workspaceId, id, pendingId, 0),
            pendingId,
            kind,
            factText,
        )
        vault.insertMutation(
            mutation(
                id = id,
                entityId = pendingId,
                kind = MutationKind.PENDING_ANSWER,
                field = "status",
                body = body,
                preImage = ProtoJson.write(pending),
                deferMs = if (kind == PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN) UndoWindow.WINDOW_MS else 0,
            ),
        )
        // 本機版本永遠是已確認的雲端版本；送出的 base 在送出那一刻才填。
        vault.updatePending(pendingId, status, pending.revision, localAnswer)
        schedule(if (kind == PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN) UndoWindow.WINDOW_MS else 0)
        return id
    }

    /** 只在這一題真的有可確認的陳述時才送 CONFIRM；沒有陳述就不假裝補好（回 null）。 */
    fun confirmPending(pendingId: String): String? {
        val draftId = vault.pendingDraftId(pendingId) ?: return null
        val statement = vault.confirmableStatement(draftId, pendingId) ?: return null
        return answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, statement)
    }

    // ---------------------------------------------------------------- 待辦手勢

    fun todoAction(
        todoId: String,
        kind: TodoActionKind,
        snoozeUntilMs: Long? = null,
        replyText: String = "",
        removalReason: com.toptomcruise.missy.v2.SuppressionReason? = null,
    ): String? {
        val todo = vault.todo(todoId) ?: return null
        val next = when (kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> todo.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build()
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                requireNotNull(snoozeUntilMs) { "稍後需要真實的喚回時間" }
                todo.toBuilder()
                    .setState(TodoState.TODO_STATE_SNOOZED)
                    .setSnoozedUntil(timestampFromEpochMillis(snoozeUntilMs))
                    .build()
            }
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> todo.toBuilder()
                .setState(TodoState.TODO_STATE_DISMISSED)
                .build()
            // REPLY 不改本機期限：等雲端讀懂回覆、回執成功後補拉草稿，新期限才出現。
            else -> todo
        }
        val id = ids.nextClientMutationId()
        val body = Mutations.todoAction(
            Mutations.ref(todo.workspaceId, id, todoId, 0),
            kind,
            snoozeUntilMs,
            replyText,
            removalReason,
            repliedAtEpochMs = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) clock.nowMs() else null,
            timezone = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) timezone() else "",
        )
        val defer = when (kind) {
            TodoActionKind.TODO_ACTION_KIND_REMOVE, TodoActionKind.TODO_ACTION_KIND_SNOOZE -> UndoWindow.WINDOW_MS
            else -> 0
        }
        vault.insertMutation(
            mutation(
                id = id,
                entityId = todoId,
                kind = MutationKind.TODO_ACTION,
                // 期限回覆和狀態操作是兩件事：新的狀態不取代被拒絕的改期原文。
                field = if (kind == TodoActionKind.TODO_ACTION_KIND_REPLY) "due" else "state",
                body = body,
                preImage = ProtoJson.write(todo),
                deferMs = defer,
            ),
        )
        if (next !== todo) vault.saveTodo(next)
        schedule(defer)
        return id
    }

    // ---------------------------------------------------------------- 信稿欄位與附件

    fun editLetterField(
        letterId: String,
        field: LetterField,
        text: String = "",
        recipients: List<Recipient> = emptyList(),
        paragraphIndex: Int = 0,
    ): String? {
        val letter = vault.letter(letterId) ?: return null
        val updated = letter.toBuilder().apply {
            when (field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = text
                LetterField.LETTER_FIELD_BODY -> {
                    if (paragraphIndex == 0) {
                        val next = LetterBody.paragraphs(paragraphsList, text)
                        clearParagraphs()
                        addAllParagraphs(next)
                    } else {
                        val existing = getParagraphs(paragraphIndex)
                        setParagraphs(
                            paragraphIndex,
                            existing.toBuilder().setText(text).build(),
                        )
                    }
                }
                LetterField.LETTER_FIELD_TO -> {
                    clearTo()
                    addAllTo(recipients)
                }
                LetterField.LETTER_FIELD_CC -> {
                    clearCc()
                    addAllCc(recipients)
                }
                LetterField.LETTER_FIELD_BCC -> {
                    clearBcc()
                    addAllBcc(recipients)
                }
                else -> return null
            }
            setOwnership(field, letter.revision)
        }.build()
        val id = ids.nextClientMutationId()
        val body = Mutations.letterEdit(
            Mutations.ref(letter.workspaceId, id, letterId, 0),
            field.name,
            text,
            recipients,
            paragraphIndex,
        )
        vault.saveLetter(updated)
        vault.insertMutation(
            mutation(
                id = id,
                entityId = letterId,
                kind = MutationKind.LETTER_EDIT,
                field = serverFieldName(field),
                body = body,
                preImage = ProtoJson.write(letter),
                deferMs = 0,
            ),
        )
        schedule(0)
        return id
    }

    fun editAttachment(
        letterId: String,
        attachmentId: String,
        action: AttachmentEditAction,
        fileName: String = "",
        sizeBytes: Long = 0,
    ): String? {
        val letter = vault.letter(letterId) ?: return null
        val updated = letter.toBuilder().apply {
            val index = attachmentsList.indexOfFirst { it.attachmentId == attachmentId }
            if (action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD) {
                val added = LetterAttachment.newBuilder()
                    .setAttachmentId(attachmentId)
                    .setFileName(fileName)
                    .setSizeBytes(sizeBytes)
                    .setState(AttachmentState.ATTACHMENT_STATE_PRESENT)
                    .build()
                if (index >= 0) setAttachments(index, added) else addAttachments(added)
            } else {
                if (index < 0) return null
                // 人移除的附件留 tombstone；AI 之後只能建議，不能讓它復活（D7A）。
                setAttachments(index, getAttachments(index).toBuilder().setState(AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN).build())
            }
            setOwnership(LetterField.LETTER_FIELD_ATTACHMENTS, letter.revision)
        }.build()
        val id = ids.nextClientMutationId()
        val body = Mutations.attachmentEdit(
            Mutations.ref(letter.workspaceId, id, letterId, 0),
            attachmentId,
            action,
            fileName,
            sizeBytes,
        )
        vault.saveLetter(updated)
        vault.insertMutation(
            mutation(
                id = id,
                entityId = letterId,
                kind = MutationKind.LETTER_ATTACHMENT,
                field = "attachments",
                body = body,
                preImage = ProtoJson.write(letter),
                deferMs = 0,
            ),
        )
        schedule(0)
        return id
    }

    // ---------------------------------------------------------------- 建議

    suspend fun rewrite(letterId: String, field: LetterField, paragraphIndex: Int, askName: String): Suggestion? {
        val entry = when (askName) {
            "shorter" -> RewriteAsk.REWRITE_ASK_SHORTER
            "more_formal" -> RewriteAsk.REWRITE_ASK_MORE_FORMAL
            else -> RewriteAsk.REWRITE_ASK_UNSPECIFIED
        }
        val suggestion = api.rewrite(letterId, serverFieldName(field), paragraphIndex, entry, askName)
        vault.saveSuggestion(suggestion)
        return suggestion
    }

    fun decideSuggestion(suggestionId: String, kind: SuggestionDecisionKind): String? {
        val suggestion = vault.suggestion(suggestionId) ?: return null
        if (suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING) return null
        val letter = vault.letter(suggestion.letterId) ?: return null
        val accepted = kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT
        val apply = accepted && letter.revision == suggestion.baseRevision
        val defer = if (apply) UndoWindow.WINDOW_MS else 0
        val updatedLetter = if (apply) applySuggestion(letter, suggestion) else null
        updatedLetter?.let { vault.saveLetter(it) }
        vault.saveSuggestion(
            suggestion.toBuilder()
                .setState(if (accepted) SuggestionState.SUGGESTION_STATE_ACCEPTED else SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL)
                .build(),
        )
        val id = ids.nextClientMutationId()
        val body = Mutations.suggestionDecision(
            Mutations.ref(suggestion.workspaceId, id, suggestionId, 0),
            suggestionId,
            kind,
        )
        vault.insertMutation(
            mutation(
                id = id,
                entityId = suggestionId,
                kind = MutationKind.SUGGESTION_DECISION,
                field = "suggestion",
                body = body,
                preImage = ProtoJson.write(letter),
                deferMs = defer,
            ),
        )
        schedule(defer)
        return id
    }

    // ---------------------------------------------------------------- 復原與回執

    /** 只有還在 4 秒窗內、且尚未送出的那筆能復原；回 false 代表重新整理畫面即可。 */
    fun undo(clientMutationId: String): Boolean {
        val row = vault.mutation(clientMutationId) ?: return false
        if (row.notBefore <= clock.nowMs()) return false
        // 後面又接了同一實體的新動作：單獨抽掉會讓畫面對不上（採用建議除外，它只還原一個欄位）。
        if (row.kind != MutationKind.SUGGESTION_DECISION &&
            vault.mutationsForSyncEntity(vault.syncEntityId(row)).last().clientMutationId != clientMutationId
        ) return false
        // 採用建議只動信稿的一個欄位：看內容決定能不能還原；找不到那一段也算沒還原。
        if (row.kind == MutationKind.SUGGESTION_DECISION && !restoreSuggestedField(row)) return false
        when (row.kind) {
            MutationKind.TODO_ACTION -> restoreTodo(row)
            MutationKind.PENDING_ANSWER -> {
                val pending = PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
                val current = vault.pendingRow(pending.pendingId)
                // 版本只有回執、空白佇列補拉與重試能改；復原只把內容與狀態放回去。
                vault.updatePending(pending.pendingId, pending.status, current?.revision ?: pending.revision, current?.local_answer.orEmpty())
            }
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> {
                val pre = Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
                val current = vault.letter(pre.letterId) ?: pre
                vault.saveLetter(pre.toBuilder().setRevision(current.revision).build())
            }
            // 信稿那一個欄位已由 restoreSuggestedField 還原，這裡只把建議放回待決定。
            MutationKind.SUGGESTION_DECISION -> vault.suggestion(row.entityId)?.let {
                vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
            }
        }
        // 前一筆刪掉後，後面只是為了等它才延後的立即動作可以馬上送；自己的 4 秒窗要留著。
        releaseWaitingAfterUndo(row)
        vault.deleteMutation(clientMutationId)
        return true
    }

    suspend fun applyReceipt(mutation: PendingMutation, receipt: com.toptomcruise.missy.v2.Receipt) {
        val revision = receipt.revision
        when (mutation.kind) {
            MutationKind.PENDING_ANSWER -> {
                val row = vault.pendingRow(mutation.entityId) ?: return
                vault.updatePending(
                    pendingId = mutation.entityId,
                    status = PendingStatus.valueOf(row.status),
                    revision = maxOf(row.revision, revision),
                    localAnswer = row.local_answer,
                )
            }
            MutationKind.TODO_ACTION -> {
                val todo = vault.todo(mutation.entityId) ?: return
                vault.saveTodo(todo.toBuilder().setRevision(maxOf(todo.revision, revision)).build())
            }
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> {
                val letter = vault.letter(mutation.entityId) ?: return
                vault.saveLetter(letter.toBuilder().setRevision(maxOf(letter.revision, revision)).build())
            }
            MutationKind.SUGGESTION_DECISION -> {
                val suggestion = vault.suggestion(mutation.entityId) ?: return
                val letter = vault.letter(suggestion.letterId)
                if (letter != null) vault.saveLetter(letter.toBuilder().setRevision(maxOf(letter.revision, revision)).build())
            }
        }
        // 回覆的期限是雲端讀懂後才算的：回執成功就補拉一次，新期限才會出現。
        if (mutation.kind == MutationKind.TODO_ACTION && replyKindOf(mutation) == TodoActionKind.TODO_ACTION_KIND_REPLY) {
            refetchAfterReply(mutation)
        }
    }

    /** 補拉失敗不能讓回執變失敗（只是期限還沒更新）：記下來，下次開草稿再補。 */
    private suspend fun refetchAfterReply(mutation: PendingMutation) {
        val draftId = vault.todoDraftId(mutation.entityId) ?: return
        try {
            refresh(draftId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            markRefreshNeeded(draftId)
        }
    }

    /** 上次補拉沒成功（斷線、5xx）：下次開這份草稿時再補一次。 */
    suspend fun refreshIfNeeded(draftId: String): Boolean {
        if (vault.setting(refreshKey(draftId)) != "1") return false
        return try {
            refresh(draftId)
            true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    fun markRefreshNeeded(draftId: String) {
        vault.setSetting(refreshKey(draftId), "1")
    }

    private fun refreshKey(draftId: String) = "draft_needs_refresh:$draftId"

    private fun replyKindOf(mutation: PendingMutation): TodoActionKind? = runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().kind
    }.getOrNull()

    // ---------------------------------------------------------------- 拒絕、重送與放棄（B）

    /**
     * 被伺服器拒絕（4xx 或版本衝突）：使用者的輸入與 preimage 都留著。
     * 版本衝突的回執帶著伺服器版本，本機只更新版本、內容不動；之後由使用者決定重試或放棄。
     */
    suspend fun onMutationRejected(mutation: PendingMutation, serverRevision: Long) {
        if (mutation.kind == MutationKind.SUGGESTION_DECISION) {
            vault.suggestion(mutation.entityId)?.let {
                vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
            }
        }
        // 4xx 沒有新版本；只有版本衝突才把本機對回回執那一版。內容與佇列都留給使用者決定。
        if (vault.mutation(mutation.clientMutationId)?.lastError == MutationRejection.CODE_CONFLICT) {
            setRevision(mutation, serverRevision)
        }
        val draftId = draftIdOf(mutation) ?: return
        refresh(draftId)
    }

    /**
     * 使用者按重試：同一個交易把版本對到衝突回執那一版、被拒那一筆換新 id 留在原位；
     * 其他修改原封不動照順序送，不從畫面重組（附件才不會少）。只在使用者明確要求時呼叫。
     */
    fun retry(clientMutationId: String): String? {
        val row = vault.mutation(clientMutationId) ?: return null
        if (row.status != MutationStatus.REJECTED) return null
        val conflictRevision = if (row.lastError == MutationRejection.CODE_CONFLICT) vault.receipt(row.clientMutationId)?.revision else null
        val id = ids.nextClientMutationId()
        vault.transaction {
            if (conflictRevision != null) setRevision(row, conflictRevision)
            vault.retryMutation(row.clientMutationId, id, clock.nowMs())
        }
        schedule(0)
        return id
    }

    /**
     * 放棄：這個同步實體所有還沒送出的修改一起丟掉（含停住後才打的字），
     * 畫面在同一個交易回到最舊那筆的 preimage，先寫下待補拉記號；補拉成功後顯示雲端版本。
     * 不可以留下「畫面已經沒有、卻還會送出」的內容。
     */
    fun discard(clientMutationId: String): String? {
        val row = vault.mutation(clientMutationId) ?: return null
        if (row.status != MutationStatus.REJECTED) return null
        val rows = vault.mutationsForSyncEntity(vault.syncEntityId(row))
        val oldest = rows.firstOrNull() ?: return null
        val draftId = draftIdOf(oldest) ?: return null
        vault.transaction {
            markRefreshNeeded(draftId)
            restorePreimage(oldest)
            for (other in rows) {
                if (other.kind == MutationKind.SUGGESTION_DECISION) {
                    vault.suggestion(other.entityId)?.let {
                        vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                    }
                }
                vault.deleteMutation(other.clientMutationId)
            }
        }
        return draftId
    }

    /** 只改已確認的版本：自己的回執、空白佇列補拉、使用者按重試（還有衝突回執）。 */
    private fun setRevision(row: PendingMutation, revision: Long) {
        when (row.kind) {
            MutationKind.PENDING_ANSWER -> {
                val pending = vault.pendingRow(row.entityId) ?: return
                vault.updatePending(row.entityId, PendingStatus.valueOf(pending.status), revision, pending.local_answer)
            }
            MutationKind.TODO_ACTION -> vault.todo(row.entityId)?.let {
                vault.saveTodo(it.toBuilder().setRevision(revision).build())
            }
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letter(row.entityId)?.let {
                vault.saveLetter(it.toBuilder().setRevision(revision).build())
            }
            MutationKind.SUGGESTION_DECISION -> {
                val letterId = vault.suggestion(row.entityId)?.letterId ?: return
                vault.letter(letterId)?.let { vault.saveLetter(it.toBuilder().setRevision(revision).build()) }
            }
        }
    }

    /** 期限只有雲端會改：還原手勢時留著目前的期限，不把剛讀懂的新期限倒回去。 */
    private fun restoreTodo(row: PendingMutation) {
        val before = TodoCard.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
        val current = vault.todo(row.entityId) ?: before
        vault.saveTodo(
            before.toBuilder().apply {
                if (current.hasDue()) due = current.due else clearDue()
                revision = current.revision
            }.build(),
        )
    }

    /** 放棄：preimage 已經是完整快照，版本號照它自己的；補拉成功後才會變成雲端版本。 */
    private fun restorePreimage(row: PendingMutation) {
        when (row.kind) {
            MutationKind.PENDING_ANSWER -> {
                val pending = PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
                vault.updatePending(pending.pendingId, pending.status, pending.revision, "")
            }
            MutationKind.TODO_ACTION -> vault.saveTodo(
                TodoCard.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build(),
            )
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT, MutationKind.SUGGESTION_DECISION -> vault.saveLetter(
                Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build(),
            )
        }
    }

    private fun draftIdOf(mutation: PendingMutation): String? = when (mutation.kind) {
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letterDraftId(mutation.entityId)
        MutationKind.PENDING_ANSWER -> vault.pendingDraftId(mutation.entityId)
        MutationKind.TODO_ACTION -> vault.todoDraftId(mutation.entityId)
        MutationKind.SUGGESTION_DECISION -> vault.suggestionDraftId(mutation.entityId)
    }

    private fun withDueOf(source: TodoCard, card: TodoCard): TodoCard =
        card.toBuilder().apply { if (source.hasDue()) due = source.due else clearDue() }.build()

    /**
     * 前面那筆刪掉後，後面只是為了等它的立即動作可以馬上送；自己的 4 秒窗（建議決定）留著。
     * 同時把後面排隊項目的 preimage 跟著還原，否則放棄時會把已經復原的建議又寫回去。
     */
    private fun releaseWaitingAfterUndo(row: PendingMutation) {
        if (row.kind != MutationKind.SUGGESTION_DECISION) return
        val rows = vault.mutationsForSyncEntity(vault.syncEntityId(row))
        val after = rows.dropWhile { it.clientMutationId != row.clientMutationId }.drop(1)
        val now = clock.nowMs()
        for (next in after) {
            if (next.status != MutationStatus.PENDING) continue
            if (next.kind == MutationKind.SUGGESTION_DECISION) continue
            if (next.notBefore in (now + 1)..row.notBefore) vault.updateMutationNotBefore(next.clientMutationId, now)
        }
        val suggestion = vault.suggestion(row.entityId) ?: return
        val preAccept = Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
        for (next in after) {
            val before = Letter.newBuilder().also { ProtoJson.parseInto(next.preImageJson, it) }.build()
            vault.updateMutationPreImage(
                next.clientMutationId,
                ProtoJson.write(restoreFieldOf(before, preAccept, suggestion)),
            )
        }
    }

    /**
     * 從雲端補拉一份草稿：佇列空著的實體換成雲端版本；還有未送修改的實體整張不動，
     * 補拉本身絕不能默默接受別人的版本。
     */
    suspend fun refresh(draftId: String) {
        val server = api.getDraft(draftId)
        vault.clearSetting(refreshKey(draftId))
        val busy = vault.mutations().map { vault.syncEntityId(it) }.toSet()
        val merged = server.toBuilder()
        merged.clearLetters()
        for (serverLetter in server.lettersList) {
            val local = vault.letter(serverLetter.letterId)
            merged.addLetters(if (local != null && serverLetter.letterId in busy) local else serverLetter)
        }
        merged.clearPending()
        for (pending in server.pendingList) {
            merged.addPending(if (pending.pendingId in busy) localPending(pending) ?: pending else pending)
        }
        merged.clearTodos()
        for (todo in server.todosList) {
            val local = vault.todo(todo.todoId)
            // 待辦的期限是雲端讀懂回覆才算的；本機還有狀態修改時，只借雲端的新期限，版本仍留本機。
            merged.addTodos(if (todo.todoId in busy && local != null) withDueOf(todo, local) else todo)
        }
        val localAnswers = vault.pendingRows(draftId)
            .filter { it.pending_id in busy }
            .associate { it.pending_id to it.local_answer }
        vault.saveDraft(merged.build(), localAnswers = localAnswers)
    }

    private fun localPending(server: PendingQuestion): PendingQuestion? {
        val row = vault.pendingRow(server.pendingId) ?: return null
        return PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.payload_json, it) }.build()
    }

    private fun applySuggestion(letter: Letter, suggestion: Suggestion): Letter =
        letter.toBuilder().apply {
            when (suggestion.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = suggestion.proposedText
                LetterField.LETTER_FIELD_BODY -> {
                    val index = suggestion.paragraphIndex
                    if (index > 0 && index < paragraphsCount) {
                        setParagraphs(index, getParagraphs(index).toBuilder().setText(suggestion.proposedText).build())
                    }
                }
                LetterField.LETTER_FIELD_ATTACHMENTS -> {
                    // AI 的新附件只能停在建議，等人按「採用」才由這裡轉成人的編輯（尚未在 T1 開啟）。
                }
                else -> Unit
            }
            setOwnership(suggestion.field, letter.revision)
        }.build()

    private fun Letter.Builder.setOwnership(field: LetterField, revision: Long) {
        val existing = ownershipList.indexOfFirst { it.field == field }
        val value = FieldOwnership.newBuilder()
            .setField(field)
            .setOwner(FieldOwner.FIELD_OWNER_HUMAN)
            .setRevision(revision)
            .build()
        if (existing >= 0) setOwnership(existing, value) else addOwnership(value)
    }

    /**
     * 採用建議只改信稿的一個欄位：復原也只還原那個欄位，而且只有目前的內容仍等於採用時寫入的內容才還原。
     * 段落已不在也算沒還原（回 false，畫面要照實說）；信稿其他欄位一律不碰。
     */
    private fun restoreSuggestedField(row: PendingMutation): Boolean {
        val suggestion = vault.suggestion(row.entityId) ?: return false
        val letter = vault.letter(suggestion.letterId) ?: return false
        val pre = Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
        // 採用當下版本已不符就沒有把建議寫進信稿：信稿不動，只把建議放回待決定。
        if (pre.revision != suggestion.baseRevision) return true
        // 採用時那一段是否存在，看採用前的 preimage，不看現在的段落數。
        val written = appliedTextOf(pre, suggestion) ?: return true
        if (currentTextOf(letter, suggestion) != written) return false
        vault.saveLetter(restoreFieldOf(letter, pre, suggestion))
        return true
    }

    /** 採用建議會寫進信稿的內容；附件建議與當時就不存在的段落不會改信稿（回 null）。 */
    private fun appliedTextOf(letter: Letter, suggestion: Suggestion): String? = when (suggestion.field) {
        LetterField.LETTER_FIELD_SUBJECT -> suggestion.proposedText
        LetterField.LETTER_FIELD_BODY ->
            if (suggestion.paragraphIndex > 0 && suggestion.paragraphIndex < letter.paragraphsCount) suggestion.proposedText else null
        else -> null
    }

    private fun currentTextOf(letter: Letter, suggestion: Suggestion): String? = when (suggestion.field) {
        LetterField.LETTER_FIELD_SUBJECT -> letter.subject
        LetterField.LETTER_FIELD_BODY -> letter.paragraphsList.getOrNull(suggestion.paragraphIndex)?.text
        else -> null
    }

    /** 只把那一個欄位（連同欄位歸屬）換回採用前的樣子，其他欄位照目前畫面留著；版本不動。 */
    private fun restoreFieldOf(current: Letter, pre: Letter, suggestion: Suggestion): Letter =
        current.toBuilder().apply {
            when (suggestion.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = pre.subject
                LetterField.LETTER_FIELD_BODY -> {
                    val index = suggestion.paragraphIndex
                    if (index > 0 && index < paragraphsCount && index < pre.paragraphsCount) {
                        setParagraphs(index, pre.getParagraphs(index))
                    }
                }
                else -> Unit
            }
            val restored = pre.ownershipList.firstOrNull { it.field == suggestion.field }
            val existing = ownershipList.indexOfFirst { it.field == suggestion.field }
            when {
                restored != null && existing >= 0 -> setOwnership(existing, restored)
                restored != null -> addOwnership(restored)
                existing >= 0 -> removeOwnership(existing)
            }
        }.build()

    private fun mutation(
        id: String,
        entityId: String,
        kind: MutationKind,
        field: String,
        body: com.google.protobuf.Message,
        preImage: String,
        deferMs: Long,
    ): PendingMutation {
        val now = clock.nowMs()
        val syncEntity = if (kind == MutationKind.SUGGESTION_DECISION) {
            vault.suggestion(entityId)?.letterId ?: entityId
        } else {
            entityId
        }
        val queued = vault.mutationsForSyncEntity(syncEntity)
        // 使用者又改了同一個意圖：舊的 4xx 內容拒絕由這次取代；版本衝突要等使用者重試或放棄，不能順手清掉。
        // 但停住後又明確改了同一個欄位，就是新的完整內容：舊的衝突與排隊版本一起收掉，不讓舊版偷偷送出。
        // 附件是不同的動作（att_a 不是 att_b）：不能因為同一個欄位就清掉另一筆，順序與內容都要留。
        var snapshot = preImage
        if (deferMs == 0L && kind != MutationKind.LETTER_ATTACHMENT) {
            val sameIntent = queued.filter { it.entityId == entityId && it.kind == kind && it.field == field }
            val otherIntent = queued.any { it.entityId != entityId || it.kind != kind || it.field != field }
            val stuck = sameIntent.any { it.status == MutationStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT }
            if (stuck && !otherIntent) {
                // 只有這一個欄位在排隊時，新內容才取代整個欄位舊意圖；還有附件或其他欄位時，
                // 停住記號要留著，否則那些更早排隊的內容會跟著偷偷送出。
                snapshot = sameIntent.first().preImageJson
                for (row in sameIntent) vault.deleteMutation(row.clientMutationId)
            } else {
                vault.deleteSupersededRejections(entityId, queued, kind, field)
            }
        }
        // 同一實體嚴格照順序：前一筆還在復原窗內，這一筆就等它一起送，不能搶先。
        val afterQueued = queued.filter { it.status == MutationStatus.PENDING }.maxOfOrNull { it.notBefore } ?: 0L
        return PendingMutation(
            clientMutationId = id,
            entityId = entityId,
            kind = kind,
            field = field,
            baseRevision = 0,
            bodyJson = ProtoJson.write(body),
            notBefore = maxOf(now + deferMs, afterQueued),
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = snapshot,
            createdAt = now,
        )
    }

    fun serverFieldName(field: LetterField): String = when (field) {
        LetterField.LETTER_FIELD_SUBJECT -> "subject"
        LetterField.LETTER_FIELD_BODY -> "body"
        LetterField.LETTER_FIELD_TO -> "to"
        LetterField.LETTER_FIELD_CC -> "cc"
        LetterField.LETTER_FIELD_BCC -> "bcc"
        LetterField.LETTER_FIELD_ATTACHMENTS -> "attachments"
        else -> "subject"
    }
}
