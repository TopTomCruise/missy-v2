package com.toptomcruise.missy.v2.data.draft

import com.google.protobuf.Message
import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.FieldOwnership
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LetterParagraph
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.LetterMerge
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
        val base = nextBase(pendingId, pending.revision)
        val body = Mutations.pendingAnswer(
            Mutations.ref(pending.workspaceId, id, pendingId, base),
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
                baseRevision = base,
                body = body,
                preImage = ProtoJson.write(pending),
                deferMs = if (kind == PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN) UndoWindow.WINDOW_MS else 0,
            ),
        )
        // 與信稿一樣先推進本機版本：離線再改一次時，第二次的 base_revision 才是伺服器套用第一次後的版本。
        vault.updatePending(pendingId, status, base + 1, localAnswer)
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
        val base = nextBase(todoId, todo.revision)
        val next = when (kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> todo.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .setRevision(base + 1)
                .build()
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                requireNotNull(snoozeUntilMs) { "稍後需要真實的喚回時間" }
                todo.toBuilder()
                    .setState(TodoState.TODO_STATE_SNOOZED)
                    .setSnoozedUntil(timestampFromEpochMillis(snoozeUntilMs))
                    .setRevision(base + 1)
                    .build()
            }
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> todo.toBuilder()
                .setState(TodoState.TODO_STATE_DISMISSED)
                .setRevision(base + 1)
                .build()
            // REPLY 不改本機期限：等雲端讀懂回覆、回執成功後補拉草稿，新期限才出現。
            else -> todo
        }
        val id = ids.nextClientMutationId()
        val body = Mutations.todoAction(
            Mutations.ref(todo.workspaceId, id, todoId, base),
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
                baseRevision = base,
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
        val base = nextBase(letterId, letter.revision)
        val next = base + 1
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
            setOwnership(field, next)
            revision = next
        }.build()
        val id = ids.nextClientMutationId()
        val body = Mutations.letterEdit(
            Mutations.ref(letter.workspaceId, id, letterId, base),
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
                baseRevision = base,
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
        val base = nextBase(letterId, letter.revision)
        val next = base + 1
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
            setOwnership(LetterField.LETTER_FIELD_ATTACHMENTS, next)
            revision = next
        }.build()
        val id = ids.nextClientMutationId()
        val body = Mutations.attachmentEdit(
            Mutations.ref(letter.workspaceId, id, letterId, base),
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
                baseRevision = base,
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
            Mutations.ref(suggestion.workspaceId, id, suggestionId, suggestion.baseRevision),
            suggestionId,
            kind,
        )
        vault.insertMutation(
            mutation(
                id = id,
                entityId = suggestionId,
                kind = MutationKind.SUGGESTION_DECISION,
                field = "suggestion",
                baseRevision = suggestion.baseRevision,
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
        // 後面又接了新動作：新動作以這一筆為基礎，單獨抽掉會讓它撞版本。
        if (vault.mutationsForEntity(row.entityId).last().clientMutationId != clientMutationId) return false
        // 採用建議只動信稿的一個欄位：看內容決定能不能還原，版本號衝突後會降回來，不可靠。
        if (row.kind == MutationKind.SUGGESTION_DECISION && !restoreSuggestedField(row)) return false
        when (row.kind) {
            MutationKind.TODO_ACTION -> restoreTodo(row)
            MutationKind.PENDING_ANSWER -> {
                val pending = PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
                vault.updatePending(pending.pendingId, pending.status, pending.revision, vault.pendingRow(pending.pendingId)?.local_answer.orEmpty())
            }
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.saveLetter(
                Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build(),
            )
            // 信稿那一個欄位已由 restoreSuggestedField 還原，這裡只把建議放回待決定。
            MutationKind.SUGGESTION_DECISION -> vault.suggestion(row.entityId)?.let {
                vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
            }
        }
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
                    revision = revisionWithWaiting(mutation, revision),
                    localAnswer = row.local_answer,
                )
            }
            MutationKind.TODO_ACTION -> {
                val todo = vault.todo(mutation.entityId) ?: return
                vault.saveTodo(todo.toBuilder().setRevision(revisionWithWaiting(mutation, revision)).build())
            }
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> {
                val letter = vault.letter(mutation.entityId) ?: return
                vault.saveLetter(letter.toBuilder().setRevision(maxOf(letter.revision, revisionWithWaiting(mutation, revision))).build())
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
     * 被伺服器拒絕（4xx 或版本衝突）：使用者的輸入與 preimage 都留著，只把本機版本對回伺服器知道的版本，
     * 再拉一次最新草稿；等待中與被拒絕的項目不會被這次回應蓋掉。不自動重送。
     */
    suspend fun onMutationRejected(mutation: PendingMutation, serverRevision: Long) {
        if (mutation.kind == MutationKind.SUGGESTION_DECISION) {
            vault.suggestion(mutation.entityId)?.let {
                vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
            }
        }
        alignRevision(mutation, serverRevision)
        val draftId = draftIdOf(mutation) ?: return
        refresh(draftId)
    }

    /** 用新內容再送一次：新的 client_mutation_id、以目前最新版本為基礎；只在使用者明確要求時呼叫。 */
    fun retry(clientMutationId: String): String? {
        val row = vault.mutation(clientMutationId) ?: return null
        if (row.status != MutationStatus.REJECTED) return null
        // 被前一筆衝突一起擋下的修改：按重試等於看過最新版本，從最早那一筆起照原順序續送。
        val root = conflictRoot(row)
        val workspaceId = workspaceOf(root) ?: return null
        val rows = vault.mutationsForEntity(root.entityId)
        val index = rows.indexOfFirst { it.clientMutationId == root.clientMutationId }
        if (index < 0) return null
        val family = rows.filter {
            it.clientMutationId != root.clientMutationId && it.kind == root.kind && it.field == root.field
        }
        // 本機版本＝伺服器版本＋所有等待中的變更。重試那一筆會排到它們前面先送，
        // 所以把它後面等待中的樂觀推進扣回來，才是伺服器現在的版本。
        val waitingAfterRoot = rows.drop(index + 1).count { it.status == MutationStatus.PENDING }
        val baseRevision = (currentRevisionOf(root) ?: return null) - waitingAfterRoot
        val id = ids.nextClientMutationId()
        val body = rebuiltBody(root, workspaceId, id, baseRevision) ?: return null
        val superseded = family.filter { it.status == MutationStatus.REJECTED || it.status == MutationStatus.PENDING }
            .map { it.clientMutationId }
            .toSet()
        val followers = rows.drop(index + 1).filter {
            (it.status == MutationStatus.PENDING || it.lastError == MutationRejection.CODE_BLOCKED) &&
                it.clientMutationId !in superseded
        }
        for (other in family) {
            if (other.status == MutationStatus.REJECTED || other.status == MutationStatus.PENDING) {
                vault.deleteMutation(other.clientMutationId)
            }
        }
        vault.deleteMutation(root.clientMutationId)
        vault.insertMutation(
            mutation(id, root.entityId, root.kind, root.field, baseRevision, body, root.preImageJson, deferMs = 0),
        )
        releaseFollowers(followers, baseRevision)
        schedule(0)
        return id
    }

    /** 被擋下的那一筆要從最早撞到別人版本的那一筆算起，不然順序會亂。 */
    private fun conflictRoot(row: PendingMutation): PendingMutation =
        if (row.lastError == MutationRejection.CODE_BLOCKED) {
            vault.mutationsForEntity(row.entityId).firstOrNull {
                it.status == MutationStatus.REJECTED && it.lastError == MutationRejection.CODE_CONFLICT
            } ?: row
        } else {
            row
        }

    /**
     * 放棄：回到雲端版本（preimage）。preimage 用自己的版本號，不塞最新版本進去；
     * 這樣雲端已是別人的新內容時，下一次編輯會再被判衝突，而不是靜默蓋掉別人的字。
     * 回傳草稿 id，呼叫端要補拉一次（失敗就等下次開草稿再補）。
     */
    fun discard(clientMutationId: String): String? {
        val row = vault.mutation(clientMutationId) ?: return null
        if (row.status != MutationStatus.REJECTED) return null
        val family = vault.mutationsForEntity(row.entityId)
            .filter { it.status == MutationStatus.REJECTED }
        val oldest = family.firstOrNull() ?: row
        restorePreimage(oldest)
        for (rejected in family.ifEmpty { listOf(oldest) }) vault.deleteMutation(rejected.clientMutationId)
        return draftIdOf(oldest)
    }

    /** 本機版本＝伺服器版本＋其他還在等待的變更；被拒絕的那一筆不再推進版本。 */
    private fun alignRevision(mutation: PendingMutation, serverRevision: Long) {
        // 前一筆被拒時看伺服器實際版本：相同＝只是這一筆的內容被拒（例如期限看不懂），
        // 後面照順序重排 base；不同＝別處已經有新版本，同一實體後面等待中的修改一起停下，
        // 不能自動用新版本重送（那正是看都沒看就覆蓋別人的字）。
        if (serverRevision == mutation.baseRevision) {
            rebaseLater(mutation, serverRevision)
        } else {
            blockLater(mutation)
        }
        val waiting = vault.mutationsForEntity(mutation.entityId)
            .count { it.status == MutationStatus.PENDING && it.clientMutationId != mutation.clientMutationId }
        val revision = serverRevision + waiting
        when (mutation.kind) {
            MutationKind.PENDING_ANSWER -> {
                val row = vault.pendingRow(mutation.entityId) ?: return
                vault.updatePending(
                    pendingId = mutation.entityId,
                    status = PendingStatus.valueOf(row.status),
                    revision = revision,
                    localAnswer = row.local_answer,
                )
            }
            MutationKind.TODO_ACTION -> vault.todo(mutation.entityId)?.let {
                vault.saveTodo(it.toBuilder().setRevision(revision).build())
            }
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letter(mutation.entityId)?.let {
                vault.saveLetter(it.toBuilder().setRevision(revision).build())
            }
            MutationKind.SUGGESTION_DECISION -> {
                val letterId = vault.suggestion(mutation.entityId)?.letterId ?: return
                vault.letter(letterId)?.let { vault.saveLetter(it.toBuilder().setRevision(maxOf(it.revision, revision)).build()) }
            }
        }
    }

    private fun rebaseLater(rejected: PendingMutation, serverRevision: Long) {
        if (rejected.kind == MutationKind.SUGGESTION_DECISION) return
        val rows = vault.mutationsForEntity(rejected.entityId)
        val index = rows.indexOfFirst { it.clientMutationId == rejected.clientMutationId }
        if (index < 0) return
        var base = serverRevision
        for (row in rows.drop(index + 1)) {
            if (row.status != MutationStatus.PENDING) continue
            val body = rebaseBody(row, base) ?: continue
            vault.rebaseMutation(row.clientMutationId, base, body)
            base += 1
        }
    }

    /** 別處有新版本：後面還在等待的修改一起停下（內容與 preimage 都留著），等使用者決定。 */
    private fun blockLater(rejected: PendingMutation) {
        if (rejected.kind == MutationKind.SUGGESTION_DECISION) return
        val rows = vault.mutationsForEntity(rejected.entityId)
        val index = rows.indexOfFirst { it.clientMutationId == rejected.clientMutationId }
        if (index < 0) return
        for (row in rows.drop(index + 1)) {
            if (row.status != MutationStatus.PENDING) continue
            vault.rejectMutation(row.clientMutationId, MutationRejection.CODE_BLOCKED)
        }
    }

    /**
     * 使用者按重試後，原本排在那一筆後面的修改照原順序接回來：
     * 重新排 base（重試那一筆會成功）、回到等待中；重排也把佇列順序固定在重試那一筆之後。
     */
    private fun releaseFollowers(followers: List<PendingMutation>, retriedBase: Long) {
        var base = retriedBase
        for (row in followers) {
            val body = rebaseBody(row, base + 1) ?: continue
            vault.deleteMutation(row.clientMutationId)
            vault.insertMutation(
                row.copy(
                    baseRevision = base + 1,
                    bodyJson = body,
                    notBefore = clock.nowMs(),
                    status = MutationStatus.PENDING,
                    lastError = null,
                ),
            )
            base += 1
        }
    }

    /** 只換 body 裡的 mutation.base_revision，保留原本要做的內容（不從目前畫面重組）。 */
    private fun rebaseBody(row: PendingMutation, baseRevision: Long): String? = when (row.kind) {
        MutationKind.PENDING_ANSWER -> {
            val body = PendingAnswer.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            ProtoJson.write(body.toBuilder().setMutation(body.mutation.toBuilder().setBaseRevision(baseRevision)).build())
        }
        MutationKind.TODO_ACTION -> {
            val body = TodoAction.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            ProtoJson.write(body.toBuilder().setMutation(body.mutation.toBuilder().setBaseRevision(baseRevision)).build())
        }
        MutationKind.LETTER_EDIT -> {
            val body = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            ProtoJson.write(body.toBuilder().setMutation(body.mutation.toBuilder().setBaseRevision(baseRevision)).build())
        }
        MutationKind.LETTER_ATTACHMENT -> {
            val body = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            ProtoJson.write(body.toBuilder().setMutation(body.mutation.toBuilder().setBaseRevision(baseRevision)).build())
        }
        MutationKind.SUGGESTION_DECISION -> null
    }

    private fun revisionWithWaiting(mutation: PendingMutation, serverRevision: Long): Long {
        val waiting = vault.mutationsForEntity(mutation.entityId).count {
            it.status == MutationStatus.PENDING && it.clientMutationId != mutation.clientMutationId
        }
        return serverRevision + waiting
    }

    /** 期限只有雲端會改：還原手勢時留著目前的期限，不把剛讀懂的新期限倒回去。 */
    private fun restoreTodo(row: PendingMutation) {
        val before = TodoCard.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
        vault.saveTodo(withDueOf(vault.todo(row.entityId) ?: before, before))
    }

    private fun withDueOf(source: TodoCard, card: TodoCard): TodoCard =
        card.toBuilder().apply { if (source.hasDue()) due = source.due else clearDue() }.build()

    /** preimage 已經是完整快照，版本號就照它自己的（不是「看起來最新」的版本）。 */
    private fun restorePreimage(row: PendingMutation) {
        when (row.kind) {
            MutationKind.PENDING_ANSWER -> {
                val pending = PendingQuestion.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
                vault.updatePending(pending.pendingId, pending.status, pending.revision, "")
            }
            MutationKind.TODO_ACTION -> restoreTodo(row)
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.saveLetter(
                Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build(),
            )
            MutationKind.SUGGESTION_DECISION -> {
                vault.saveLetter(Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build())
                vault.suggestion(row.entityId)?.let {
                    vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                }
            }
        }
    }

    private fun draftIdOf(mutation: PendingMutation): String? = when (mutation.kind) {
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letterDraftId(mutation.entityId)
        MutationKind.PENDING_ANSWER -> vault.pendingDraftId(mutation.entityId)
        MutationKind.TODO_ACTION -> vault.todoDraftId(mutation.entityId)
        MutationKind.SUGGESTION_DECISION -> vault.suggestionDraftId(mutation.entityId)
    }

    private fun workspaceOf(row: PendingMutation): String? = when (row.kind) {
        MutationKind.PENDING_ANSWER -> vault.pendingRow(row.entityId)?.workspace_id
        MutationKind.TODO_ACTION -> vault.todo(row.entityId)?.workspaceId
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letter(row.entityId)?.workspaceId
        MutationKind.SUGGESTION_DECISION -> vault.suggestion(row.entityId)?.workspaceId
    }

    /** 重送要用的基礎版本：待查／待辦／信稿取現行版本；建議決定取它當初依據的版本（雲端這樣比）。 */
    private fun currentRevisionOf(row: PendingMutation): Long? = when (row.kind) {
        MutationKind.PENDING_ANSWER -> vault.pendingRow(row.entityId)?.revision
        MutationKind.TODO_ACTION -> vault.todo(row.entityId)?.revision
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letter(row.entityId)?.revision
        MutationKind.SUGGESTION_DECISION -> vault.suggestion(row.entityId)?.baseRevision
    }

    /** 重送的內容取自本機最新狀態（不是被拒絕當下的 body），非內容欄位（欄位名、動作）取原 body。 */
    private fun rebuiltBody(row: PendingMutation, workspaceId: String, id: String, baseRevision: Long): Message? {
        val ref = Mutations.ref(workspaceId, id, row.entityId, baseRevision)
        return when (row.kind) {
            MutationKind.PENDING_ANSWER -> {
                val stored = PendingAnswer.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                val needsText = stored.kind == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM ||
                    stored.kind == PendingAnswerKind.PENDING_ANSWER_KIND_TEXT
                if (needsText && stored.kind == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM) {
                    // 確認無誤重送的是目前那一題的可確認陳述（仍取自資料層，不自己推）。
                    val statement = vault.pendingDraftId(row.entityId)
                        ?.let { vault.confirmableStatement(it, row.entityId) }
                        ?: return null
                    Mutations.pendingAnswer(ref, row.entityId, stored.kind, statement)
                } else {
                    val text = vault.pendingRow(row.entityId)?.local_answer?.trim().orEmpty()
                    if (needsText && text.isEmpty()) return null
                    Mutations.pendingAnswer(ref, row.entityId, stored.kind, if (needsText) text else "")
                }
            }
            MutationKind.TODO_ACTION -> {
                val stored = TodoAction.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                val todo = vault.todo(row.entityId)
                val snoozeMs = todo?.takeIf { it.hasSnoozedUntil() }
                    ?.let { it.snoozedUntil.seconds * 1000 + it.snoozedUntil.nanos / 1_000_000 }
                Mutations.todoAction(
                    ref,
                    stored.kind,
                    snoozeMs,
                    stored.replyText,
                    stored.removalReason.takeIf { it != SuppressionReason.SUPPRESSION_REASON_UNSPECIFIED },
                    // 重送不改「按下時間」：期限要跟原本按下去那一刻算。
                    repliedAtEpochMs = stored.repliedAt.takeIf { stored.hasRepliedAt() }?.toEpochMs(),
                    timezone = stored.timezone,
                )
            }
            MutationKind.LETTER_EDIT -> {
                val stored = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                val letter = vault.letter(row.entityId) ?: return null
                val text = when (stored.field) {
                    LetterField.LETTER_FIELD_SUBJECT -> letter.subject
                    LetterField.LETTER_FIELD_BODY -> if (stored.paragraphIndex == 0) {
                        LetterBody.text(letter.paragraphsList.map { it.text })
                    } else {
                        letter.paragraphsList.getOrNull(stored.paragraphIndex)?.text ?: return null
                    }
                    else -> ""
                }
                val recipients = when (stored.field) {
                    LetterField.LETTER_FIELD_TO -> letter.toList
                    LetterField.LETTER_FIELD_CC -> letter.ccList
                    LetterField.LETTER_FIELD_BCC -> letter.bccList
                    else -> emptyList()
                }
                Mutations.letterEdit(ref, stored.field.name, text, recipients, stored.paragraphIndex)
            }
            MutationKind.LETTER_ATTACHMENT -> {
                val stored = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                val letter = vault.letter(row.entityId) ?: return null
                val attachment = letter.attachmentsList.firstOrNull { it.attachmentId == stored.attachmentId }
                Mutations.attachmentEdit(
                    ref,
                    stored.attachmentId,
                    stored.action,
                    attachment?.fileName ?: "",
                    attachment?.sizeBytes ?: 0,
                )
            }
            MutationKind.SUGGESTION_DECISION -> {
                val stored = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
                Mutations.suggestionDecision(ref, row.entityId, stored.kind)
            }
        }
    }

    /**
     * 從雲端補拉一份草稿，逐封信做 human-wins 合併；等待中與被拒絕的項目（含使用者打的字）
     * 不被這份回應蓋掉，人改過的欄位也不被較舊的版本覆蓋。
     */
    suspend fun refresh(draftId: String) {
        val server = api.getDraft(draftId)
        vault.clearSetting(refreshKey(draftId))
        val busy = vault.mutations().map { it.entityId }.toSet()
        val merged = server.toBuilder()
        merged.clearLetters()
        for (serverLetter in server.lettersList) {
            val local = vault.letter(serverLetter.letterId)
            var letter = LetterMerge.merge(local, serverLetter)
            // 被拒絕／等待中的信稿：人改過的欄位不管版本都留本機，等使用者決定重送或放棄。
            if (local != null && serverLetter.letterId in busy) letter = LetterMerge.keepLocalHumanFields(local, letter)
            merged.addLetters(letter)
        }
        merged.clearPending()
        for (pending in server.pendingList) {
            merged.addPending(if (pending.pendingId in busy) localPending(pending) ?: pending else pending)
        }
        merged.clearTodos()
        for (todo in server.todosList) {
            merged.addTodos(if (todo.todoId in busy) withDueOf(todo, vault.todo(todo.todoId) ?: todo) else todo)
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

    private fun applySuggestion(letter: Letter, suggestion: Suggestion): Letter {
        val next = letter.revision + 1
        return letter.toBuilder().apply {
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
            setOwnership(suggestion.field, next)
            revision = next
        }.build()
    }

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
     * 同一實體的版本是串聯的：前一筆還在佇列裡，後一筆就以「它套用後的版本」為基底，
     * 不管前一筆是 REPLY、狀態動作還是別的；被拒絕時由 [alignRevision] 重新排。
     */
    private fun nextBase(entityId: String, fallback: Long): Long {
        val lastWaiting = vault.mutationsForEntity(entityId)
            .lastOrNull { it.status == MutationStatus.PENDING }
        return lastWaiting?.let { maxOf(fallback, it.baseRevision + 1) } ?: fallback
    }

    /**
     * 採用建議只改信稿的一個欄位：復原也只還原那個欄位，而且只有目前的內容仍等於採用時寫入的內容才還原。
     * 版本號在衝突後會被對回伺服器版本，看不出有沒有後續修改，所以這裡只看實際內容；
     * 信稿其他欄位一律不碰。回 false 代表沒有復原（畫面要照實說）。
     */
    private fun restoreSuggestedField(row: PendingMutation): Boolean {
        val suggestion = vault.suggestion(row.entityId) ?: return false
        val letter = vault.letter(suggestion.letterId) ?: return false
        val pre = Letter.newBuilder().also { ProtoJson.parseInto(row.preImageJson, it) }.build()
        // 採用當下版本已不符就沒有把建議寫進信稿：信稿不動，只把建議放回待決定。
        if (pre.revision != suggestion.baseRevision) return true
        val written = appliedTextOf(letter, suggestion) ?: return true
        if (currentTextOf(letter, suggestion) != written) return false
        vault.saveLetter(restoreFieldOf(letter, pre, suggestion))
        return true
    }

    /** 採用建議會寫進信稿的內容；附件建議不會改信稿（回 null）。 */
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

    /** 只把那一個欄位（連同欄位歸屬）換回採用前的樣子，其他欄位照目前畫面留著。 */
    private fun restoreFieldOf(current: Letter, pre: Letter, suggestion: Suggestion): Letter {
        val revisionBefore = current.revision
        return current.toBuilder().apply {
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
            // 採用後沒有其他修改：版本也回到採用前，下一次編輯才以伺服器那一版為基礎。
            if (revisionBefore == pre.revision + 1) revision = pre.revision
        }.build()
    }

    private fun mutation(
        id: String,
        entityId: String,
        kind: MutationKind,
        field: String,
        baseRevision: Long,
        body: com.google.protobuf.Message,
        preImage: String,
        deferMs: Long,
    ): PendingMutation {
        val now = clock.nowMs()
        val queued = vault.mutationsForEntity(entityId)
        // 使用者又改了同一個意圖：舊的被拒絕版本由這次取代，不再要求他處理過期的拒絕。
        // 還能復原的動作先不取代（復原要回到原樣），真的送出時由 MutationSender 清掉。
        if (deferMs == 0L) vault.deleteSupersededRejections(queued, kind, field)
        // 同一個實體的版本是串聯的：前一筆還在復原窗內，這一筆就等它一起送，不能搶先。
        val afterQueued = queued.filter { it.status == MutationStatus.PENDING }.maxOfOrNull { it.notBefore } ?: 0L
        return PendingMutation(
            clientMutationId = id,
            entityId = entityId,
            kind = kind,
            field = field,
            baseRevision = baseRevision,
            bodyJson = ProtoJson.write(body),
            notBefore = maxOf(now + deferMs, afterQueued),
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = preImage,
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
