package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.state.MissyRepository

// 測試專用（票 #112）：離線佇列的入列入口已刪，既有測試仍用同一個名字表達「使用者按了這個動作」。
// 這些擴充只存在測試原始碼；實際走的是連網入口：4 秒復原窗、等雲端回覆才改本機、沒有佇列列。
// 正式程式沒有這些函式，也不會有任何寫 legacy_write 的 INSERT。

private fun LetterActionKindOf(field: LetterField): LetterActionKind = when (field) {
    LetterField.LETTER_FIELD_TO -> LetterActionKind.TO
    LetterField.LETTER_FIELD_CC -> LetterActionKind.CC
    LetterField.LETTER_FIELD_BCC -> LetterActionKind.BCC
    LetterField.LETTER_FIELD_SUBJECT -> LetterActionKind.SUBJECT
    LetterField.LETTER_FIELD_BODY -> LetterActionKind.BODY
    else -> LetterActionKind.BODY
}

fun DraftEditor.answerPending(pendingId: String, kind: PendingAnswerKind, text: String = ""): String? =
    startOnlinePendingAnswer(pendingId, kind, text, onlineNow = true)

fun DraftEditor.todoAction(
    todoId: String,
    kind: TodoActionKind,
    snoozeUntilMs: Long? = null,
    replyText: String = "",
    removalReason: SuppressionReason? = null,
    text: String = "",
): String? = startOnlineTodoAction(
    todoId = todoId,
    kind = kind,
    snoozeUntilMs = snoozeUntilMs,
    replyText = replyText,
    removalReason = removalReason,
    onlineNow = true,
    stopped = false,
    text = text,
)

fun DraftEditor.editLetterField(
    letterId: String,
    field: LetterField,
    text: String = "",
    recipients: List<Recipient> = emptyList(),
    paragraphIndex: Int = 0,
): String? = startOnlineLetterAction(
    letterId = letterId,
    kind = LetterActionKindOf(field),
    text = text,
    recipients = recipients,
    paragraphIndex = paragraphIndex,
    onlineNow = true,
)

fun DraftEditor.editAttachment(
    letterId: String,
    attachmentId: String,
    action: com.toptomcruise.missy.v2.AttachmentEditAction,
    fileName: String = "",
    sizeBytes: Long = 0,
): String? = startOnlineLetterAction(
    letterId = letterId,
    kind = if (action == com.toptomcruise.missy.v2.AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD) {
        LetterActionKind.ATTACHMENT_ADD
    } else {
        LetterActionKind.ATTACHMENT_REMOVE
    },
    attachmentId = attachmentId,
    fileName = fileName,
    sizeBytes = sizeBytes,
    onlineNow = true,
)

fun DraftEditor.confirmPending(pendingId: String): String? =
    startOnlinePendingAnswer(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, "", onlineNow = true)

/** 4 秒內復原：連網動作只在記憶體，收掉就等於沒發生。 */
fun DraftEditor.undo(clientMutationId: String): Boolean =
    undoOnlineTodoAction(clientMutationId) ||
        undoOnlinePendingAnswer(clientMutationId) ||
        undoOnlineSuggestionDecision(clientMutationId) ||
        undoOnlineLetterAction(clientMutationId)

/** 放棄一筆被拒的動作：回傳它屬於哪一份草稿。 */
fun DraftEditor.discard(clientMutationId: String): String? =
    (discardOnlineTodoAction(clientMutationId) ?: discardOnlinePendingAnswer(clientMutationId)
        ?: discardOnlineSuggestionDecision(clientMutationId) ?: discardOnlineLetterAction(clientMutationId))?.draftId

fun DraftEditor.decideSuggestion(suggestionId: String, kind: SuggestionDecisionKind): String? =
    startOnlineSuggestionDecision(suggestionId, kind, onlineNow = true)

fun MissyRepository.answerPending(pendingId: String, kind: PendingAnswerKind, text: String = ""): String? =
    pendingAnswerOnline(pendingId, kind, text)

fun MissyRepository.todoAction(
    todoId: String,
    kind: TodoActionKind,
    snoozeUntilMs: Long? = null,
    replyText: String = "",
    removalReason: SuppressionReason? = null,
    text: String = "",
): String? = todoActionOnline(todoId, kind, snoozeUntilMs, replyText, removalReason, text)

fun MissyRepository.editLetterField(
    letterId: String,
    field: LetterField,
    text: String = "",
    recipients: List<Recipient> = emptyList(),
    paragraphIndex: Int = 0,
): String? = letterActionOnline(
    letterId = letterId,
    kind = LetterActionKindOf(field),
    text = text,
    recipients = recipients,
    paragraphIndex = paragraphIndex,
)

fun MissyRepository.decideSuggestion(suggestionId: String, kind: SuggestionDecisionKind): String? =
    suggestionDecisionOnline(suggestionId, kind)

fun MissyRepository.confirmDraftDeal(draftId: String): String? = confirmDraftDealOnline(draftId)

fun MissyRepository.createDealForDraft(draftId: String, shortName: String): String? = createDealForDraftOnline(draftId, shortName)

fun MissyRepository.confirmPending(pendingId: String): String? = confirmPendingOnline(pendingId)

fun MissyRepository.assignDraftToDeal(draftId: String, dealId: String): String? = assignDraftToDealOnline(draftId, dealId)

fun DealCoordinator.confirm(draftId: String): String? =
    startOnlineAssignment(draftId, DealAssignKind.CONFIRM, onlineNow = true)

fun DealCoordinator.assignExisting(draftId: String, dealId: String): String? =
    startOnlineAssignment(draftId, DealAssignKind.PICK, dealId = dealId, onlineNow = true)

fun DealCoordinator.createNew(draftId: String, shortName: String): String? =
    startOnlineAssignment(draftId, DealAssignKind.NEW, shortName = shortName, onlineNow = true)

fun DealCoordinator.undoAssignment(clientMutationId: String): Boolean = undoOnlineAssignment(clientMutationId)

/**
 * 送出請求對應的伺服器欄位名：伺服器端只認這一個（回覆走出 due、其餘待辦狀態走 state）。
 * 欄位名現在放在 proto 內容裡，不在 [PendingMutation] 上，這裡照同樣的規則解析出來。
 */
val PendingMutation.field: String get() = when (route) {
    MutationRoute.TODO_ACTION -> com.toptomcruise.missy.v2.TodoAction.newBuilder()
        .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(bodyJson, it) }
        .build()
        .let {
            if (it.kind == TodoActionKind.TODO_ACTION_KIND_REPLY) "due" else "state"
        }
    MutationRoute.PENDING_ANSWER -> "status"
    MutationRoute.SUGGESTION_DECISION -> "suggestion"
    MutationRoute.LETTER_ATTACHMENT -> "attachments"
    MutationRoute.LETTER_EDIT -> com.toptomcruise.missy.v2.LetterEdit.newBuilder()
        .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(bodyJson, it) }
        .build()
        .field.name
    else -> "deal_id"
}

/** Worker 醒來做的那一輪：4 秒窗過後把連網動作全部送一次（測試用）。 */
fun MissyRepository.flushOnlineNow(): Long? = kotlinx.coroutines.runBlocking {
    listOfNotNull(
        flushOnlineTodoActions(),
        flushOnlineDecisions(),
        flushOnlineLetterActions(),
        flushCrossBrandAssignments(),
        flushOnlineAssignments(),
    ).minOrNull()
}
