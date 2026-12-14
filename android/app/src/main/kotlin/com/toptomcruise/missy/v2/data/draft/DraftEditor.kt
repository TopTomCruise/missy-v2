package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.FieldOwnership
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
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
        if (kind == TodoActionKind.TODO_ACTION_KIND_SNOOZE) requireNotNull(snoozeUntilMs) { "稍後需要真實的喚回時間" }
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
        recomputeTodo(todoId)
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
        val id = ids.nextClientMutationId()
        val body = Mutations.letterEdit(
            Mutations.ref(letter.workspaceId, id, letterId, 0),
            field.name,
            text,
            recipients,
            paragraphIndex,
        )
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
        recomputeLetter(letterId)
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
        if (action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_REMOVE &&
            letter.attachmentsList.none { it.attachmentId == attachmentId }
        ) return null
        val id = ids.nextClientMutationId()
        val body = Mutations.attachmentEdit(
            Mutations.ref(letter.workspaceId, id, letterId, 0),
            attachmentId,
            action,
            fileName,
            sizeBytes,
        )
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
        recomputeLetter(letterId)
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
        // 只有已確認內容剛好是建議產生的那一版，本機才看得到「採用」；佇列裡的舊版不算。
        val apply = accepted && confirmedLetter(suggestion.letterId)?.revision == suggestion.baseRevision
        val defer = if (apply) UndoWindow.WINDOW_MS else 0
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
                preImage = ProtoJson.write(confirmedLetter(suggestion.letterId) ?: letter),
                deferMs = defer,
            ),
        )
        recomputeLetter(suggestion.letterId)
        schedule(defer)
        return id
    }

    // ---------------------------------------------------------------- 復原與回執

    /** 只有還在 4 秒窗內、且尚未送出的那筆能復原；回 false 代表重新整理畫面即可。 */
    fun undo(clientMutationId: String): Boolean {
        val row = vault.mutation(clientMutationId) ?: return false
        if (row.notBefore <= clock.nowMs()) return false
        val rows = vault.mutationsForSyncEntity(vault.syncEntityId(row))
        if (row.kind == MutationKind.SUGGESTION_DECISION) {
            if (!canUndoSuggestion(row, rows)) return false
        } else if (rows.last().clientMutationId != clientMutationId) {
            // 後面又接了同一實體的新動作：單獨抽掉會讓畫面對不上。
            return false
        }
        val remaining = rows.filter { it.clientMutationId != clientMutationId }
        vault.transaction {
            if (row.kind != MutationKind.PENDING_ANSWER) restorePreimage(row)
            if (row.kind == MutationKind.SUGGESTION_DECISION) {
                vault.suggestion(row.entityId)?.let {
                    vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
                }
            }
            // 復原的是佇列裡最後一筆時，才回到它的 preimage；前面還有答案時，畫面要用剩下的
            // 佇列重算（只看 preimage 會顯示待查，但前一筆答案其實還會送）。使用者打過的字要留著。
            val localAnswer = vault.pendingRow(row.entityId)?.local_answer.orEmpty()
            // 前一筆刪掉後，後面只是為了等它才延後的立即動作可以馬上送；自己的 4 秒窗要留著。
            // 要在刪列前做：刪掉後就看不到那筆的 notBefore，後面的等待放不掉。
            releaseWaitingAfterUndo(row)
            vault.deleteMutation(clientMutationId)
            when (row.kind) {
                MutationKind.TODO_ACTION -> recomputeTodo(row.entityId)
                MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> recomputeLetter(row.entityId)
                MutationKind.SUGGESTION_DECISION -> vault.suggestion(row.entityId)?.let { recomputeLetter(it.letterId) }
                MutationKind.PENDING_ANSWER -> {
                    if (remaining.isEmpty()) restorePreimage(row)
                    else recomputePending(row.entityId, localAnswer)
                }
            }
        }
        return true
    }

    suspend fun applyReceipt(mutation: PendingMutation, receipt: com.toptomcruise.missy.v2.Receipt) {
        val draftId = draftIdOf(mutation) ?: return
        val base = mutation.baseRevision
        when {
            // 期限是雲端讀懂回覆才算的：內容只有雲端知道，不能只拿回執版號就前進。
            mutation.kind == MutationKind.TODO_ACTION && replyKindOf(mutation) == TodoActionKind.TODO_ACTION_KIND_REPLY ->
                resolveCloudOnly(mutation, receipt, draftId, selfApplied = true)
            // 保留原文只改建議狀態，信稿版本不是自己造成的。回執等於 base 才可以直接刪。
            mutation.kind == MutationKind.SUGGESTION_DECISION && decisionKindOf(mutation) == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL ->
                if (receipt.revision == base) {
                    vault.deleteMutation(mutation.clientMutationId)
                } else {
                    resolveCloudOnly(mutation, receipt, draftId, selfApplied = false)
                }
            // 自己造成的新版：內容就是剛送出的那筆，版本與內容成對前進，後面的照順序繼續。
            receipt.revision == base + 1 -> adopt(mutation, receipt.revision)
            // 回執沒有新版：沒有內容可以換，直接刪列讓後面的照原順序送。
            receipt.revision == base -> vault.deleteMutation(mutation.clientMutationId)
            // 中間有別處的版本：先補拉，換上雲端內容再讓後面的停住等使用者決定。
            else -> resolveCloudOnly(mutation, receipt, draftId, selfApplied = false)
        }
        if (vault.setting(refreshKey(draftId)) == "1" && vault.mutations().none { draftIdOf(it) == draftId }) {
            try {
                refresh(draftId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 留著記號，下次開草稿再補。
            }
        }
    }

    /** 自己造成的新版：把那一筆套到 preimage 上，內容與版號一起換，後面的 preimage 跟著更新。 */
    private fun adopt(mutation: PendingMutation, revision: Long) {
        val entity = vault.syncEntityId(mutation)
        vault.transaction {
            when (mutation.kind) {
                MutationKind.TODO_ACTION -> {
                    val todo = applyTodo(todoOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(todo))
                    vault.deleteMutation(mutation.clientMutationId)
                    if (vault.mutationsForSyncEntity(entity).isEmpty()) vault.saveTodo(todo) else recomputeTodo(entity)
                }
                MutationKind.PENDING_ANSWER -> {
                    val pending = applyPending(pendingOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(pending))
                    vault.deleteMutation(mutation.clientMutationId)
                    // 像信稿與待辦：最後一筆送達、佇列空了，卡片就要存下這次確認的狀態與新版號。
                    // 從舊 payload 重算會把版號留在舊的，第二次改答案就會撞自己。
                    val localAnswer = vault.pendingRow(entity)?.local_answer.orEmpty()
                    if (vault.mutationsForSyncEntity(entity).isEmpty()) {
                        vault.updatePending(entity, pending.status, pending.revision, localAnswer)
                    } else {
                        recomputePending(entity, localAnswer)
                    }
                }
                else -> {
                    val letter = applyLetter(letterOf(mutation.preImageJson), mutation).toBuilder().setRevision(revision).build()
                    rebaseRows(entity, ProtoJson.write(letter))
                    vault.deleteMutation(mutation.clientMutationId)
                    if (vault.mutationsForSyncEntity(entity).isEmpty()) vault.saveLetter(letter) else recomputeLetter(entity)
                }
            }
        }
    }

    /**
     * 本機不能自行套用的回執：先補拉雲端內容，成功才在同一個交易換上內容與版號、刪掉那一列。
     * 回覆是自己的新版（selfApplied 且版本等於回執）後面照順序送；別處也改了或保留原文，
     * 後面第一筆標成衝突停住。補拉失敗就留著那一列，之後同 id 重送再補拉。
     */
    private suspend fun resolveCloudOnly(
        mutation: PendingMutation,
        receipt: com.toptomcruise.missy.v2.Receipt,
        draftId: String,
        selfApplied: Boolean,
    ): Boolean {
        val server = try {
            api.getDraft(draftId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            markRefreshNeeded(draftId)
            return false
        }
        val entity = vault.syncEntityId(mutation)
        val letter = server.lettersList.firstOrNull { it.letterId == entity }
        val todo = server.todosList.firstOrNull { it.todoId == entity }
        val pending = server.pendingList.firstOrNull { it.pendingId == entity }
        val version = letter?.revision ?: todo?.revision ?: pending?.revision ?: run {
            markRefreshNeeded(draftId)
            return false
        }
        if (version < receipt.revision) {
            markRefreshNeeded(draftId)
            return false
        }
        vault.transaction {
            rebaseRows(entity, ProtoJson.write(letter ?: todo ?: pending!!))
            vault.deleteMutation(mutation.clientMutationId)
            val remaining = vault.mutationsForSyncEntity(entity)
            if (!selfApplied || version > receipt.revision) {
                remaining.firstOrNull { it.status == MutationStatus.PENDING }?.let { vault.rejectMutation(it.clientMutationId, MutationRejection.CODE_CONFLICT) }
            }
            when {
                letter != null -> if (remaining.isEmpty()) vault.saveLetter(letter) else recomputeLetter(entity)
                todo != null -> if (remaining.isEmpty()) vault.saveTodo(todo) else recomputeTodo(entity)
                else -> recomputePending(entity, vault.pendingRow(entity)?.local_answer.orEmpty())
            }
        }
        return true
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

    /** 送出時回應在網路途中遺失：雲端可能已套用，先留待補拉記號；同 id 重送會拿回同一張回執。 */
    fun onUnknown(mutation: PendingMutation) {
        draftIdOf(mutation)?.let { markRefreshNeeded(it) }
    }

    private fun refreshKey(draftId: String) = "draft_needs_refresh:$draftId"

    private fun replyKindOf(mutation: PendingMutation): TodoActionKind? = runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().kind
    }.getOrNull()

    private fun decisionKindOf(mutation: PendingMutation): SuggestionDecisionKind? = runCatching {
        SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build().kind
    }.getOrNull()

    // ---------------------------------------------------------------- 拒絕、重送與放棄（B）

    /**
     * 被伺服器拒絕（4xx 或版本衝突）：使用者的輸入與 preimage 都留著。
     * 版本衝突只標停住、留下待補拉記號，版號不動；等使用者重試或放棄。
     */
    suspend fun onMutationRejected(mutation: PendingMutation, serverRevision: Long) {
        if (mutation.kind == MutationKind.SUGGESTION_DECISION) {
            vault.suggestion(mutation.entityId)?.let {
                vault.saveSuggestion(it.toBuilder().setState(SuggestionState.SUGGESTION_STATE_PENDING).build())
            }
        }
        // 4xx 沒有新版本；衝突回執的版號沒有內容，不能寫進卡片，只留待補拉記號。
        if (vault.mutation(mutation.clientMutationId)?.lastError == MutationRejection.CODE_CONFLICT) {
            draftIdOf(mutation)?.let { markRefreshNeeded(it) }
        }
    }

    /**
     * 使用者按重試：先補拉這一實體的雲端內容（沒有拉到就維持停住，不拿舊版硬送），
     * 再換新 id 原地解鎖；後面的修改照原順序送，不從畫面重組（附件才不會少）。
     */
    suspend fun retry(clientMutationId: String): String? {
        val row = vault.mutation(clientMutationId) ?: return null
        if (row.status != MutationStatus.REJECTED) return null
        val draftId = draftIdOf(row) ?: return null
        // 版本衝突的列一律先補拉：衝突已寫進 DB、記號還沒寫就中斷時，記號不可信，不能拿舊內容解鎖。
        val mustPull = row.lastError == MutationRejection.CODE_CONFLICT ||
            vault.setting(refreshKey(draftId)) == "1"
        if (mustPull && !pullEntity(vault.syncEntityId(row), draftId)) {
            return null
        }
        if (vault.mutation(clientMutationId)?.status != MutationStatus.REJECTED) return null
        val id = ids.nextClientMutationId()
        vault.transaction { vault.retryMutation(clientMutationId, id, clock.nowMs()) }
        schedule(0)
        return id
    }

    /** 重試前只換這一實體的已確認內容與版本，不動停住記號；補拉失敗回 false，維持停住。 */
    private suspend fun pullEntity(entity: String, draftId: String): Boolean {
        val server = try {
            api.getDraft(draftId)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            markRefreshNeeded(draftId)
            return false
        }
        val letter = server.lettersList.firstOrNull { it.letterId == entity }
        val todo = server.todosList.firstOrNull { it.todoId == entity }
        val pending = server.pendingList.firstOrNull { it.pendingId == entity }
        if (letter == null && todo == null && pending == null) {
            markRefreshNeeded(draftId)
            return false
        }
        val serverRevision = letter?.revision ?: todo?.revision ?: pending!!.revision
        val confirmedRevision = vault.mutationsForSyncEntity(entity).firstOrNull()?.let { confirmedRevisionOf(it) }
            ?: return false
        // 伺服器比本機已確認的版本舊（例如同一次 flush 前面那筆剛換過）：不要倒回去。
        if (serverRevision < confirmedRevision) return true
        vault.transaction {
            rebaseRows(entity, ProtoJson.write(letter ?: todo ?: pending!!))
            when {
                letter != null -> recomputeLetter(entity)
                todo != null -> recomputeTodo(entity)
                else -> recomputePending(entity, vault.pendingRow(entity)?.local_answer.orEmpty())
            }
        }
        return true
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

    // ---------------------------------------------------------------- 已確認內容、套用與重算

    /** 已確認內容：佇列空時就是卡片；不空時是最舊那筆的 preimage（內容與版本成對）。 */
    private fun confirmedLetter(letterId: String): Letter? {
        val rows = vault.mutationsForSyncEntity(letterId)
        return if (rows.isEmpty()) vault.letter(letterId) else letterOf(rows.first().preImageJson)
    }

    private fun confirmedRevisionOf(row: PendingMutation): Long = when (row.kind) {
        MutationKind.TODO_ACTION -> todoOf(row.preImageJson).revision
        MutationKind.PENDING_ANSWER -> pendingOf(row.preImageJson).revision
        else -> letterOf(row.preImageJson).revision
    }

    private fun letterOf(json: String): Letter =
        Letter.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun todoOf(json: String): TodoCard =
        TodoCard.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun pendingOf(json: String): PendingQuestion =
        PendingQuestion.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun rebaseRows(entity: String, confirmedJson: String) {
        for (row in vault.mutationsForSyncEntity(entity)) vault.updateMutationPreImage(row.clientMutationId, confirmedJson)
    }

    /** 一個純函式：把一筆 mutation 套到一張信稿上；編輯、復原、放棄、補拉與回執都共用。 */
    private fun applyLetter(source: Letter, row: PendingMutation): Letter = when (row.kind) {
        MutationKind.LETTER_EDIT -> {
            val edit = LetterEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            source.toBuilder().apply {
                when (edit.field) {
                    LetterField.LETTER_FIELD_SUBJECT -> subject = edit.text
                    LetterField.LETTER_FIELD_BODY -> {
                        if (edit.paragraphIndex == 0) {
                            val next = LetterBody.paragraphs(paragraphsList, edit.text)
                            clearParagraphs()
                            addAllParagraphs(next)
                        } else if (edit.paragraphIndex < paragraphsCount) {
                            setParagraphs(
                                edit.paragraphIndex,
                                getParagraphs(edit.paragraphIndex).toBuilder().setText(edit.text).build(),
                            )
                        }
                    }
                    LetterField.LETTER_FIELD_TO -> {
                        clearTo()
                        addAllTo(edit.recipientsList)
                    }
                    LetterField.LETTER_FIELD_CC -> {
                        clearCc()
                        addAllCc(edit.recipientsList)
                    }
                    LetterField.LETTER_FIELD_BCC -> {
                        clearBcc()
                        addAllBcc(edit.recipientsList)
                    }
                    else -> Unit
                }
                setOwnership(edit.field, source.revision)
            }.build()
        }
        MutationKind.LETTER_ATTACHMENT -> {
            val edit = LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            source.toBuilder().apply {
                val index = attachmentsList.indexOfFirst { it.attachmentId == edit.attachmentId }
                if (edit.action == AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD) {
                    val added = edit.attachment.toBuilder()
                        .setAttachmentId(edit.attachmentId)
                        .setState(AttachmentState.ATTACHMENT_STATE_PRESENT)
                        .build()
                    if (index >= 0) setAttachments(index, added) else addAttachments(added)
                } else if (index >= 0) {
                    // 人移除的附件留 tombstone；AI 之後只能建議，不能讓它復活（D7A）。
                    setAttachments(
                        index,
                        getAttachments(index).toBuilder().setState(AttachmentState.ATTACHMENT_STATE_REMOVED_BY_HUMAN).build(),
                    )
                }
                setOwnership(LetterField.LETTER_FIELD_ATTACHMENTS, source.revision)
            }.build()
        }
        MutationKind.SUGGESTION_DECISION -> {
            val decision = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
            val suggestion = vault.suggestion(decision.suggestionId)
            if (decision.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT &&
                suggestion != null && suggestion.baseRevision == source.revision
            ) applySuggestion(source, suggestion) else source
        }
        else -> source
    }

    private fun applyTodo(source: TodoCard, row: PendingMutation): TodoCard {
        val body = TodoAction.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
        return when (body.kind) {
            TodoActionKind.TODO_ACTION_KIND_ADD -> source.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build()
            TodoActionKind.TODO_ACTION_KIND_SNOOZE -> source.toBuilder()
                .setState(TodoState.TODO_STATE_SNOOZED)
                .setSnoozedUntil(body.snoozeUntil)
                .build()
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> source.toBuilder()
                .setState(TodoState.TODO_STATE_DISMISSED)
                .build()
            // REPLY 的期限只有雲端讀懂後才算：本機畫面不動，補拉後由已確認內容帶進來。
            else -> source
        }
    }

    private fun applyPending(source: PendingQuestion, row: PendingMutation): PendingQuestion {
        val body = PendingAnswer.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build()
        val status = when (body.kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            -> PendingStatus.PENDING_STATUS_ANSWERED
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
            else -> source.status
        }
        return source.toBuilder().setStatus(status).build()
    }

    private fun recomputeLetter(letterId: String) {
        val rows = vault.mutationsForSyncEntity(letterId)
        val confirmed = if (rows.isEmpty()) vault.letter(letterId) ?: return else letterOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyLetter(screen, row)
        vault.saveLetter(screen.toBuilder().setRevision(confirmed.revision).build())
    }

    private fun recomputeTodo(todoId: String) {
        val rows = vault.mutationsForSyncEntity(todoId)
        val confirmed = if (rows.isEmpty()) vault.todo(todoId) ?: return else todoOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyTodo(screen, row)
        vault.saveTodo(screen.toBuilder().setRevision(confirmed.revision).build())
    }

    private fun recomputePending(pendingId: String, localAnswer: String) {
        val rows = vault.mutationsForSyncEntity(pendingId)
        val confirmed = if (rows.isEmpty()) {
            val row = vault.pendingRow(pendingId) ?: return
            pendingOf(row.payload_json)
        } else pendingOf(rows.first().preImageJson)
        var screen = confirmed
        for (row in rows) screen = applyPending(screen, row)
        vault.updatePending(pendingId, screen.status, confirmed.revision, localAnswer)
    }

    /** 放棄：preimage 已經是完整快照，版本號照它自己的；補拉成功後才會變成雲端版本。 */
    private fun restorePreimage(row: PendingMutation) {
        when (row.kind) {
            MutationKind.PENDING_ANSWER -> {
                val pending = pendingOf(row.preImageJson)
                // 還原到已補狀態時，畫面要拿回那一句（雲端事實，可能是別支手機補的；本機沒有事實時
                // 至少留著剛才顯示的字）。只有還原到未補才清空，避免把使用者打過的字一起抹掉。
                val draftId = vault.pendingDraftId(pending.pendingId)
                val draft = draftId?.let { vault.draft(it) }
                // 本機草稿的版本落後 preimage 時，裡面的事實是舊的（剛送出的那筆還沒補拉），
                // 要用畫面上剛才顯示的字，不能拿舊事實蓋掉新的答案。
                val localPending = draft?.pendingList?.firstOrNull { it.pendingId == pending.pendingId }
                val fact = if (localPending != null && localPending.revision >= pending.revision) {
                    draft?.let { vault.answerFromFact(it, pending) }.orEmpty()
                } else {
                    ""
                }
                val current = vault.pendingRow(pending.pendingId)?.local_answer.orEmpty()
                val answer = if (pending.status == PendingStatus.PENDING_STATUS_ANSWERED) {
                    fact.ifEmpty { current }
                } else {
                    ""
                }
                vault.updatePending(pending.pendingId, pending.status, pending.revision, answer)
            }
            MutationKind.TODO_ACTION -> vault.saveTodo(todoOf(row.preImageJson))
            MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT, MutationKind.SUGGESTION_DECISION ->
                vault.saveLetter(letterOf(row.preImageJson))
        }
    }

    private fun draftIdOf(mutation: PendingMutation): String? = when (mutation.kind) {
        MutationKind.LETTER_EDIT, MutationKind.LETTER_ATTACHMENT -> vault.letterDraftId(mutation.entityId)
        MutationKind.PENDING_ANSWER -> vault.pendingDraftId(mutation.entityId)
        MutationKind.TODO_ACTION -> vault.todoDraftId(mutation.entityId)
        MutationKind.SUGGESTION_DECISION -> vault.suggestionDraftId(mutation.entityId)
    }

    /** 前面那筆刪掉後，後面只是為了等它的立即動作可以馬上送；自己的 4 秒窗（建議決定）留著。 */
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
    }

    /**
     * 從雲端補拉一份草稿：佇列空著的實體換成雲端版本；還有等待中的實體先不動（留待補拉記號）；
     * 只有停住（被拒）的實體可以把雲端內容換成新的已確認版本，後面照順序重算畫面。
     */
    suspend fun refresh(draftId: String) {
        val server = api.getDraft(draftId)
        val busy = vault.mutations().map { vault.syncEntityId(it) }.toSet()
        var held = false
        for (letter in server.lettersList) {
            val rows = vault.mutationsForSyncEntity(letter.letterId)
            if (rows.isEmpty()) continue
            if (rows.any { it.status == MutationStatus.PENDING }) {
                held = true
            } else if (letter.revision > letterOf(rows.first().preImageJson).revision) {
                vault.transaction {
                    rebaseRows(letter.letterId, ProtoJson.write(letter))
                    recomputeLetter(letter.letterId)
                }
            }
        }
        for (todo in server.todosList) {
            val rows = vault.mutationsForSyncEntity(todo.todoId)
            if (rows.isEmpty()) continue
            if (rows.any { it.status == MutationStatus.PENDING }) {
                held = true
            } else if (todo.revision > todoOf(rows.first().preImageJson).revision) {
                vault.transaction {
                    rebaseRows(todo.todoId, ProtoJson.write(todo))
                    recomputeTodo(todo.todoId)
                }
            }
        }
        for (pending in server.pendingList) {
            val rows = vault.mutationsForSyncEntity(pending.pendingId)
            if (rows.isEmpty()) continue
            if (rows.any { it.status == MutationStatus.PENDING }) {
                held = true
            } else if (pending.revision > pendingOf(rows.first().preImageJson).revision) {
                vault.transaction {
                    rebaseRows(pending.pendingId, ProtoJson.write(pending))
                    recomputePending(pending.pendingId, vault.pendingRow(pending.pendingId)?.local_answer.orEmpty())
                }
            }
        }
        val serverIds = server.lettersList.map { it.letterId } + server.todosList.map { it.todoId } + server.pendingList.map { it.pendingId }
        if (busy.any { it !in serverIds }) held = true
        if (held) markRefreshNeeded(draftId) else vault.clearSetting(refreshKey(draftId))
        val merged = server.toBuilder()
        merged.clearLetters()
        for (serverLetter in server.lettersList) {
            val local = vault.letter(serverLetter.letterId)
            val useLocal = local != null && (serverLetter.letterId in busy || local.revision > serverLetter.revision)
            merged.addLetters(if (useLocal) local!! else serverLetter)
        }
        merged.clearPending()
        for (pending in server.pendingList) {
            val local = vault.pendingRow(pending.pendingId)
            val useLocal = local != null && (pending.pendingId in busy || local.revision > pending.revision)
            merged.addPending(if (useLocal) localPending(pending) ?: pending else pending)
        }
        merged.clearTodos()
        for (todo in server.todosList) {
            val local = vault.todo(todo.todoId)
            val useLocal = local != null && (todo.todoId in busy || local.revision > todo.revision)
            merged.addTodos(if (useLocal) local!! else todo)
        }
        // 別支手機補的答案在雲端事實裡：這題佇列空了就要顯示那句話，不能清成空白。
        // 佇列還有這題的修改（busy）時，畫面仍是使用者自己打的字。
        val facts = server.brandFactsList
            .filter { it.pendingId.isNotEmpty() && it.text.isNotEmpty() }
            .associate { it.pendingId to it.text }
        val localAnswers = buildMap {
            for (row in vault.pendingRows(draftId)) {
                val answer = if (row.pending_id in busy) row.local_answer else facts[row.pending_id].orEmpty()
                if (answer.isNotEmpty()) put(row.pending_id, answer)
            }
        }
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
     * 採用建議只有「那個欄位後面的內容仍等於採用時寫入的字」才能復原；
     * 同一個欄位後來又被改過（全文編輯也包含那段）就不做部分復原，回 false。
     */
    private fun canUndoSuggestion(row: PendingMutation, rows: List<PendingMutation>): Boolean {
        val suggestion = vault.suggestion(row.entityId) ?: return false
        val letter = vault.letter(suggestion.letterId) ?: return false
        val pre = letterOf(row.preImageJson)
        if (pre.revision != suggestion.baseRevision) return true
        val written = appliedTextOf(pre, suggestion) ?: return true
        if (currentTextOf(letter, suggestion) != written) return false
        val index = rows.indexOfFirst { it.clientMutationId == row.clientMutationId }
        val field = serverFieldName(suggestion.field)
        return rows.drop(index + 1).none { it.kind == MutationKind.LETTER_EDIT && it.field == field }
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
        // 佇列只存意圖：新的一筆也要用「已確認內容」（最舊那筆的 preimage）當快照，
        // 不能拿畫面上已套用前面幾筆的卡片，否則它變成最舊那筆時版本與內容會對不上。
        val snapshot = queued.firstOrNull()?.preImageJson ?: preImage
        // 使用者又改了同一個意圖：舊的 4xx 內容拒絕由這次取代；版本衝突要等使用者重試或放棄，不能順手清掉。
        // 附件是不同的動作（att_a 不是 att_b）：不能因為同一個欄位就清掉另一筆，順序與內容都要留。
        if (deferMs == 0L && kind != MutationKind.LETTER_ATTACHMENT) {
            vault.deleteSupersededRejections(entityId, queued, kind, field)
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
