package com.toptomcruise.missy.v2.data

import com.google.protobuf.Timestamp
import com.toptomcruise.missy.v2.AnswerProgressAskRequest
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.ListProgressAsksResponse
import com.toptomcruise.missy.v2.ProgressAsk
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskMutationResult
import com.toptomcruise.missy.v2.ProgressAskOption
import com.toptomcruise.missy.v2.ProgressAskSource
import com.toptomcruise.missy.v2.ProgressAskStatus
import com.toptomcruise.missy.v2.ProgressAskTrigger
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TranscriptSegment
import com.toptomcruise.missy.v2.UndoProgressAskRequest
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CompletableDeferred

/**
 * 票 #543 端到端測試用的雲端替身：
 * - 走正式 [CloudApi.listProgressAsks]／[answerProgressAsk]／[undoProgressAsk]（真的組 JSON、編碼路徑、解 JSON）。
 * - [createDraft] 完成且帶 dealId 時自動建立提問（對齊雲端 tryAutoEvaluateProgressAsk）；
 *   若關掉 [autoTriggerEnabled]，提問不會出現，端到端測試會紅。
 */
class ProgressAskFakeCloud(val base: DealFakeCloud = DealFakeCloud()) : CloudApi by base {
    var autoTriggerEnabled = true
    var oldCloudUnsupported = false
    val asks = linkedMapOf<String, ProgressAsk>()
    val dealStages = linkedMapOf<String, DealStage>()
    val createdTodos = mutableListOf<String>()
    val suppressedKeys = mutableSetOf<String>()
    private val undoSnapshots = mutableMapOf<String, ProgressAsk>()
    private val receipts = mutableMapOf<String, String>()
    var listCalls = 0
    var answerCalls = 0
    var undoCalls = 0
    var answerGate: CompletableDeferred<Unit>? = null
    var failNextAnswerTimeout = false
    /** 清單回應卡住用：內容在卡住前就定了，模擬比回答晚到的舊清單。 */
    var listGate: CompletableDeferred<Unit>? = null
    val answerMutationIds = mutableListOf<String>()
    var onAutoEvaluate: (Draft) -> ProgressAsk? = { draft -> defaultAskFor(draft) }

    override suspend fun createDraft(
        recordingId: String,
        brandId: String,
        transcript: List<TranscriptSegment>,
        startedAtMs: Long,
        timezone: String,
        durationMs: Long,
        segmentCount: Int,
        missingRanges: List<TimeRange>,
        rememberedTerms: List<String>,
        revokePrivateDeletionId: String,
        dealId: String,
        source: String,
        counterpartLineName: String,
    ): Draft {
        if (base.base.draft == null) {
            base.base.draft = Draft.newBuilder()
                .setDraftId("draft_$recordingId")
                .setRecordingId(recordingId)
                .setBrandId(brandId)
                .setDealId(dealId)
                .setRevision(1)
                .build()
        }
        val draft = base.createDraft(
            recordingId, brandId, transcript, startedAtMs, timezone, durationMs,
            segmentCount, missingRanges, rememberedTerms, revokePrivateDeletionId, dealId,
            source, counterpartLineName,
        )
        base.base.draft = null
        if (autoTriggerEnabled && dealId.isNotBlank()) {
            onAutoEvaluate(draft)?.let { ask ->
                asks.putIfAbsent(ask.questionId, ask)
            }
        }
        return draft
    }

    override suspend fun changeDealStage(dealId: String, bodyJson: String): com.toptomcruise.missy.v2.DealMutationResult {
        val req = com.toptomcruise.missy.v2.ChangeDealStage.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val current = base.deals[dealId] ?: throw ApiException("not_found", 404, "找不到商機")
        val updated = current.toBuilder().setStage(req.stage).setRevision(current.revision + 1).build()
        base.deals[dealId] = updated
        dealStages[dealId] = req.stage
        return com.toptomcruise.missy.v2.DealMutationResult.newBuilder()
            .setReceipt(receipt(req.mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, updated.revision))
            .setDeal(updated)
            .build()
    }

    override suspend fun listProgressAsks(): ListProgressAsksResponse = super<CloudApi>.listProgressAsks()

    override suspend fun answerProgressAsk(
        questionId: String,
        request: AnswerProgressAskRequest,
    ): ProgressAskMutationResult = super<CloudApi>.answerProgressAsk(questionId, request)

    override suspend fun undoProgressAsk(
        questionId: String,
        request: UndoProgressAskRequest,
    ): ProgressAskMutationResult = super<CloudApi>.undoProgressAsk(questionId, request)

    override suspend fun cloudCall(path: String, bodyJson: String?): String? {
        if (!path.startsWith("/v1/progress-asks")) return base.cloudCall(path, bodyJson)
        if (oldCloudUnsupported) return null

        if (path == "/v1/progress-asks" && bodyJson == null) {
            listCalls++
            val snapshot = ProtoJson.write(ListProgressAsksResponse.newBuilder().addAllQuestions(asks.values.map(::named)))
            listGate?.await()
            return snapshot
        }

        val match = Regex("^/v1/progress-asks/([^/]+)/(answer|undo)$").matchEntire(path)
            ?: throw ApiException("not_found", 404, "找不到端點")
        val questionId = URLDecoder.decode(match.groupValues[1], StandardCharsets.UTF_8.name())
        val action = match.groupValues[2]

        return if (action == "answer") {
            answerCalls++
            val req = AnswerProgressAskRequest.newBuilder().also { ProtoJson.parseInto(bodyJson.orEmpty(), it) }.build()
            answerMutationIds += req.mutation.clientMutationId
            answerGate?.await()
            if (failNextAnswerTimeout) {
                failNextAnswerTimeout = false
                throw ApiException.timeout(IOException("回應逾時"))
            }
            handleAnswer(questionId, req)
        } else {
            undoCalls++
            val req = UndoProgressAskRequest.newBuilder().also { ProtoJson.parseInto(bodyJson.orEmpty(), it) }.build()
            handleUndo(questionId, req)
        }
    }

    private fun handleAnswer(questionId: String, req: AnswerProgressAskRequest): String {
        receipts[req.mutation.clientMutationId]?.let { return it }
        val current = asks[questionId] ?: throw ApiException("not_found", 404, "找不到這一題")
        if (current.revision != req.mutation.baseRevision) {
            val conflict = ProgressAskMutationResult.newBuilder()
                .setReceipt(receipt(req.mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, current.revision))
                .setQuestion(named(current))
                .build()
            return ProtoJson.write(conflict)
        }
        undoSnapshots[questionId] = current
        val nextRev = current.revision + 1L
        val intent = req.chosenIntent
        val answerText = req.answerText.ifBlank { current.optionsList.firstOrNull { it.intent == intent }?.label.orEmpty() }
        val prevStage = dealStages[current.dealId] ?: DealStage.DEAL_STAGE_PROPOSAL
        var appliedStage = 0
        var needsWonConfirm = false
        val status: ProgressAskStatus
        val summary: String // 與雲端 answerProgressAsk 回的字一樣，截圖才是使用者會看到的。
        when (intent) {
            ProgressAskIntent.PROGRESS_ASK_INTENT_DONE -> {
                status = ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED
                if (current.targetStage == DealStage.DEAL_STAGE_WON_VALUE) {
                    needsWonConfirm = true
                    summary = "已記下完成。要標成成交嗎？"
                } else {
                    if (current.targetStage > 0 && current.targetStage != prevStage.number) {
                        appliedStage = current.targetStage
                        dealStages[current.dealId] = DealStage.forNumber(current.targetStage) ?: prevStage
                    }
                    summary = if (appliedStage != 0) "已記下完成，階段從「提案／報價」改為「議價」。" else "已記下完成。"
                }
            }
            ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET -> {
                status = ProgressAskStatus.PROGRESS_ASK_STATUS_TODO_CREATED
                createdTodos += current.suggestedTodoText.ifBlank { current.question }
                summary = "已排成待辦。"
            }
            ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP -> {
                status = ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED
                suppressedKeys += "${current.dealId}:${current.topicKey}"
                summary = "好，以後不再問這件事。"
            }
            else -> throw ApiException("bad_request", 400, "未知的回答")
        }
        val updated = current.toBuilder()
            .setStatus(status)
            .setAnswerIntent(intent)
            .setAnswerText(answerText)
            .setPreviousStage(prevStage.number)
            .setAppliedStage(appliedStage)
            .setNeedsWonConfirm(needsWonConfirm)
            .setAnsweredAt(Timestamp.newBuilder().setSeconds(1_766_000_100L))
            .setResultSummary(summary)
            .setCanUndo(true)
            .setRevision(nextRev)
            .build()
        asks[questionId] = updated
        return ProtoJson.write(
            ProgressAskMutationResult.newBuilder()
                .setReceipt(receipt(req.mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, nextRev))
                .setQuestion(named(updated))
                .setResultSummary(summary)
                .setNeedsWonConfirm(needsWonConfirm)
                .build(),
        ).also { receipts[req.mutation.clientMutationId] = it }
    }

    private fun handleUndo(questionId: String, req: UndoProgressAskRequest): String {
        receipts[req.mutation.clientMutationId]?.let { return it }
        val current = asks[questionId] ?: throw ApiException("not_found", 404, "找不到這一題")
        if (current.revision != req.mutation.baseRevision) {
            return ProtoJson.write(
                ProgressAskMutationResult.newBuilder()
                    .setReceipt(receipt(req.mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, current.revision))
                    .setQuestion(named(current))
                    .build(),
            )
        }
        val prev = undoSnapshots.remove(questionId)
        val nextRev = current.revision + 1L
        if (current.appliedStage != 0 && current.previousStage != 0) {
            dealStages[current.dealId] = DealStage.forNumber(current.previousStage) ?: DealStage.DEAL_STAGE_PROPOSAL
        }
        if (current.status == ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED) {
            suppressedKeys.remove("${current.dealId}:${current.topicKey}")
        }
        if (current.status == ProgressAskStatus.PROGRESS_ASK_STATUS_TODO_CREATED && current.suggestedTodoText.isNotBlank()) {
            createdTodos.remove(current.suggestedTodoText)
        }
        val undoSummary = if (current.appliedStage != 0) "已復原，可以重新回答。階段回到「提案／報價」，剛剛記下的也移除了。" else "已復原，可以重新回答。"
        val restored = (prev ?: current).toBuilder()
            .setStatus(ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED)
            .setAnswerIntent(ProgressAskIntent.PROGRESS_ASK_INTENT_UNSPECIFIED)
            .setAnswerText("")
            .clearAnsweredAt() // 對齊雲端：復原後 answered_at 是空的。
            .setAppliedStage(0)
            .setNeedsWonConfirm(false)
            .setResultSummary(undoSummary)
            .setCanUndo(false)
            .setRevision(nextRev)
            .build()
        asks[questionId] = restored
        return ProtoJson.write(
            ProgressAskMutationResult.newBuilder()
                .setReceipt(receipt(req.mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, nextRev))
                .setQuestion(named(restored))
                .setResultSummary(undoSummary)
                .build(),
        ).also { receipts[req.mutation.clientMutationId] = it }
    }

    /** 雲端回題目時帶上品牌與商機名（rowToProgressAsk），這裡照做。 */
    private fun named(ask: ProgressAsk): ProgressAsk = ask.toBuilder()
        .setBrandName(base.base.brands[ask.brandId]?.displayName.orEmpty())
        .setDealName(base.deals[ask.dealId]?.shortName.orEmpty())
        .build()

    private fun receipt(mutation: com.toptomcruise.missy.v2.MutationRef, status: ReceiptStatus, rev: Long): Receipt =
        Receipt.newBuilder()
            .setWorkspaceId(mutation.workspaceId)
            .setMutation(mutation)
            .setStatus(status)
            .setRevision(rev)
            .build()

    companion object {
        fun defaultAskFor(draft: Draft, targetStage: DealStage = DealStage.DEAL_STAGE_NEGOTIATION): ProgressAsk {
            val isWon = targetStage == DealStage.DEAL_STAGE_WON
            val qId = "ask_${draft.draftId}"
            return ProgressAsk.newBuilder()
                .setQuestionId(qId)
                .setDealId(draft.dealId.ifBlank { "deal_e2e" })
                .setBrandId(draft.brandId.ifBlank { "brand_e2e" })
                .setDraftId(draft.draftId)
                .setItemId(if (isWon) "contract_signed_back" else "proposal_and_quote_sent")
                .setTopicKey(if (isWon) "contract_signed" else "quote_sent")
                .setTrigger(ProgressAskTrigger.PROGRESS_ASK_TRIGGER_POST_MEETING)
                .setQuestion(if (isWon) "合約簽回來了嗎？" else "報價已經送給林經理了嗎？")
                .setReason(if (isWon) "剛開完確認會議，簽回才算成交" else "會議說下週送審，送出就能進議價")
                .addOptions(
                    ProgressAskOption.newBuilder()
                        .setIntent(ProgressAskIntent.PROGRESS_ASK_INTENT_DONE)
                        .setLabel(if (isWon) "簽回來了" else "送了"),
                )
                .addOptions(
                    ProgressAskOption.newBuilder()
                        .setIntent(ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET)
                        .setLabel("還沒"),
                )
                .addOptions(
                    ProgressAskOption.newBuilder()
                        .setIntent(ProgressAskIntent.PROGRESS_ASK_INTENT_SKIP)
                        .setLabel(if (isWon) "不用簽" else "不用送"),
                )
                .setSource(
                    ProgressAskSource.newBuilder()
                        .setDraftId(draft.draftId)
                        .setQuote(if (isWon) "合約流程這週跑完" else "方案下週要給林經理看")
                        .setOccurredAt(Timestamp.newBuilder().setSeconds(1_766_000_000L)),
                )
                .setTargetStage(targetStage.number)
                .setStatus(ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED)
                .setAskedDate("2026-12-29")
                .setAskedAt(Timestamp.newBuilder().setSeconds(1_766_000_000L))
                .setSuggestedTodoText(if (isWon) "追蹤合約簽回" else "寄報價單給林經理")
                .setSuggestedTodoDue("2026-12-31")
                .setRevision(1L)
                .build()
        }
    }
}
