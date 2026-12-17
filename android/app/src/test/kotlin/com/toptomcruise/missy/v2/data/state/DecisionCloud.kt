package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.decideSuggestion
import com.toptomcruise.missy.v2.data.answerPending
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.SuggestionDecision
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException

/**
 * 假的雲端：只收待查回答與建議決定（票 #109）。
 *
 * 跟真的 `workspace-do.ts` 同一組語義：同一個 client_mutation_id 回同一張回執（只生效一次）、
 * 版本對不上回衝突回執（版號是雲端那一版、內容不套用）、待查回答自己讓版號前進一版、
 * 建議決定以「建議產生時的 base」當鎖（保留原文不改信稿版號）。
 * 建議存在信稿之外（跟真的存法一樣）：`getDraft` 不會帶建議回來，變更得自己留。
 *
 * 可指定：先套用再把回應丟掉（`loseNextResponse`）、卡住送出（`gate`）、
 * 下一次直接回明確拒絕（`failNext`）、或讓別台先改一版（`advance*`）。
 */
class DecisionCloud : CloudApi by FakeCloudApi() {
    /** 雲端那一份建議：只有 base、狀態與要寫回哪個欄位，跟真的 `suggestion` 表一樣。 */
    data class CloudSuggestion(
        val suggestionId: String,
        val letterId: String,
        val field: LetterField,
        val paragraphIndex: Int,
        val baseRevision: Long,
        val proposedText: String,
        var state: SuggestionState = SuggestionState.SUGGESTION_STATE_PENDING,
    )

    var draft: Draft? = null
    val suggestions = mutableMapOf<String, CloudSuggestion>()
    val receipts = mutableMapOf<String, Receipt>()
    val sentIds = mutableListOf<String>()
    val appliedIds = mutableListOf<String>()
    val attempts = mutableListOf<PendingMutation>()
    var gate: CompletableDeferred<Unit>? = null
    var loseNextResponse = false
    var failNext: ApiException? = null

    fun seed(draft: Draft, suggestion: CloudSuggestion? = null) {
        this.draft = draft
        receipts.clear()
        sentIds.clear()
        appliedIds.clear()
        attempts.clear()
        suggestions.clear()
        if (suggestion != null) suggestions[suggestion.suggestionId] = suggestion
    }

    /** 別台先把這一題回答了：版號前進，本地手上的是舊版。 */
    fun answerElsewhere(pendingId: String, status: PendingStatus = PendingStatus.PENDING_STATUS_ANSWERED) {
        val current = draft ?: return
        val index = current.pendingList.indexOfFirst { it.pendingId == pendingId }
        if (index < 0) return
        val pending = current.getPending(index)
        draft = current.toBuilder()
            .setPending(index, pending.toBuilder().setStatus(status).setRevision(pending.revision + 1).build())
            .build()
    }

    /** 別台先改了這封信：版號（可選）與主旨一起換，本地手上的是舊版。 */
    fun changeLetterElsewhere(letterId: String, subject: String? = null, bumpRevision: Boolean = true) {
        val current = draft ?: return
        val index = current.lettersList.indexOfFirst { it.letterId == letterId }
        if (index < 0) return
        val letter = current.getLetters(index).toBuilder()
        if (subject != null) letter.subject = subject
        if (bumpRevision) letter.revision = current.getLetters(index).revision + 1
        draft = current.toBuilder().setLetters(index, letter.build()).build()
    }

    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        attempts += mutation
        sentIds += mutation.clientMutationId
        gate?.await()
        failNext?.let {
            failNext = null
            throw it
        }
        receipts[mutation.clientMutationId]?.let { return it }
        val current = draft ?: error("沒有設定草稿")
        val receipt = when (mutation.route) {
            MutationRoute.PENDING_ANSWER -> answerPending(current, mutation)
            MutationRoute.SUGGESTION_DECISION -> decideSuggestion(current, mutation)
            else -> error("假的雲端只收待查回答與建議決定：${mutation.route}")
        }
        receipts[mutation.clientMutationId] = receipt
        if (receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED) appliedIds += mutation.clientMutationId
        // 回應在網路途中遺失：雲端已經套用，手機只看到斷線。
        if (loseNextResponse) {
            loseNextResponse = false
            throw ApiException.network(IOException("回應在網路途中遺失"))
        }
        return receipt
    }

    override suspend fun getDraft(draftId: String): Draft = draft ?: error("沒有設定草稿")

    private fun answerPending(current: Draft, mutation: PendingMutation): Receipt {
        val index = current.pendingList.indexOfFirst { it.pendingId == mutation.entityId }
        if (index < 0) return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, 0)
        val pending = current.getPending(index)
        if (mutation.baseRevision != pending.revision) {
            return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, pending.revision)
        }
        val body = PendingAnswer.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val status = when (body.kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT ->
                PendingStatus.PENDING_STATUS_ANSWERED
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
            else -> error("未知的待查回答種類：${body.kind}")
        }
        var next = current.toBuilder()
            .setPending(index, pending.toBuilder().setStatus(status).setRevision(pending.revision + 1).build())
        if (body.kind == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM || body.kind == PendingAnswerKind.PENDING_ANSWER_KIND_TEXT) {
            next = next.addBrandFacts(
                brandFact {
                    workspaceId = pending.workspaceId
                    brandFactId = "fact_${pending.pendingId}"
                    brandId = "brand_fake"
                    pendingId = pending.pendingId
                    text = body.text
                },
            )
        }
        draft = next.build()
        return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, pending.revision + 1)
    }

    private fun decideSuggestion(current: Draft, mutation: PendingMutation): Receipt {
        val body = SuggestionDecision.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val suggestion = suggestions[body.suggestionId] ?: return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, 0)
        val letterIndex = current.lettersList.indexOfFirst { it.letterId == suggestion.letterId }
        if (letterIndex < 0) return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, 0)
        val letter = current.getLetters(letterIndex)
        // 真雲端：建議已經有結果、或 base 不是建議產生時那一版，一律回衝突（信稿版號）。
        if (suggestion.state != SuggestionState.SUGGESTION_STATE_PENDING || mutation.baseRevision != suggestion.baseRevision) {
            return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, letter.revision)
        }
        if (body.kind == SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL) {
            suggestion.state = SuggestionState.SUGGESTION_STATE_KEPT_ORIGINAL
            return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, letter.revision)
        }
        if (body.kind != SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT) error("未知的建議決定：${body.kind}")
        // 採用：信稿得還停在建議產生時那一版，否則雲端不套用（跟 workspace-do.ts 一樣）。
        if (letter.revision != suggestion.baseRevision) {
            return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, letter.revision)
        }
        val applied = appliedLetter(letter, suggestion)
        draft = current.toBuilder().setLetters(letterIndex, applied).build()
        suggestion.state = SuggestionState.SUGGESTION_STATE_ACCEPTED
        return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, applied.revision)
    }

    private fun appliedLetter(letter: Letter, suggestion: CloudSuggestion): Letter =
        letter.toBuilder().apply {
            when (suggestion.field) {
                LetterField.LETTER_FIELD_SUBJECT -> subject = suggestion.proposedText
                LetterField.LETTER_FIELD_BODY -> {
                    val index = suggestion.paragraphIndex
                    if (index in 0 until paragraphsCount) {
                        setParagraphs(index, getParagraphs(index).toBuilder().setText(suggestion.proposedText).build())
                    }
                }
                else -> Unit
            }
            revision = letter.revision + 1
        }.build()

    private fun receipt(mutation: PendingMutation, status: ReceiptStatus, revision: Long): Receipt =
        Receipt.newBuilder().apply {
            workspaceId = mutation.entityId
            this.mutation = com.toptomcruise.missy.v2.mutationRef {
                workspaceId = mutation.entityId
                clientMutationId = mutation.clientMutationId
                entityId = mutation.entityId
                baseRevision = mutation.baseRevision
            }
            this.status = status
            this.revision = revision
        }.build()
}
