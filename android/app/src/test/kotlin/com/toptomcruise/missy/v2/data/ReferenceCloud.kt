package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactAction
import com.toptomcruise.missy.v2.BrandFactActionKind
import com.toptomcruise.missy.v2.laterUntilOrNull
import com.toptomcruise.missy.v2.BrandFactMutationResult
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.facetEvidence
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import java.io.IOException

/**
 * 只實作「待查回答」的假雲端：版本鎖、同一個 client_mutation_id 冪等回同一張回執、
 * 一題只留一筆事實、空白不進事實。其他端點沿用 [FakeCloudApi]。
 *
 * 這份是同步 Oracle 的參考模型：雲端語義寫在這裡一次，測試端不再各自複製。
 */
class ReferenceCloud(
    val draftId: String = "draft_reference",
    val pendingId: String = "pending_reference",
    val statement: String? = "預算由總部營運長核准",
    val fallback: FakeCloudApi = FakeCloudApi(),
    val letterId: String = "letter_reference",
) : CloudApi by fallback {
    val receipts = mutableMapOf<String, Receipt>()

    /** 一題一筆事實：pendingId → text。 */
    val facts = mutableMapOf<String, String>()

    /**
     * 雲端真的套用了哪些 clientMutationId（待查、信稿、待辦都算），同一個 id 套用兩次就出現兩次。
     * 冪等回同一張回執的那一次不算套用。
     */
    val appliedIds = mutableListOf<String>()
    val attempts = mutableListOf<PendingMutation>()

    var pendingRevision = 1L
    var pendingStatus = PendingStatus.PENDING_STATUS_OPEN

    /** 待辦：REPLY 要把期限真的改掉（D5Q），其餘動作仍交給 fallback。 */
    var todoId: String = "todo_reference"
    var todoRevision = 3L
    var todoState = com.toptomcruise.missy.v2.TodoState.TODO_STATE_SUGGESTED
    var todoText: String = "整理 POS 欄位對照表"
    var todoDueDate: String = ""
    var todoDueSource = com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT
    var todoSnoozedUntilMs: Long? = null

    /** 回覆要模型讀懂；這份假模型只認「看不出」與固定日期，讓測試能分別踩兩條路。 */
    var replyDueDate: String? = "2026-12-14"

    /** 指定某個實體的下一次送出要失敗（測 5xx 只擋同一個實體）。 */
    var failEntity: String? = null
    var failOnce: ApiException? = null

    /** 下一次送出先套用、再把回應弄丟（模擬斷線）：重送同一個 id 會拿到同一張回執。 */
    var loseNextResponse = false

    /** 下一次送出回指定的可重試錯誤（不套用）：模擬上游 5xx／斷網。 */
    var failNext: ApiException? = null

    /** 下一次送出回 400（不套用）：使用者的字必須留在手機上。 */
    var rejectNext = false

    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        attempts += mutation
        if (failEntity != null && mutation.entityId == failEntity) {
            val error = failOnce ?: ApiException("upstream_unavailable", 502, "上游掛了")
            failEntity = null
            failOnce = null
            throw error
        }
        failNext?.let {
            failNext = null
            throw it
        }
        if (rejectNext) {
            rejectNext = false
            throw ApiException("bad_request", 400, "伺服器拒絕這次內容")
        }
        if (mutation.route == com.toptomcruise.missy.v2.data.draft.MutationRoute.TODO_ACTION) {
            return sendTodo(mutation)
        }
        // 只有待查回答與待辦回覆由這裡模擬；信稿沿用 FakeCloudApi 的版本語義。
        if (mutation.route != com.toptomcruise.missy.v2.data.draft.MutationRoute.PENDING_ANSWER) {
            val applied = fallback.sendMutation(mutation)
            if (applied.status == ReceiptStatus.RECEIPT_STATUS_APPLIED) appliedIds += mutation.clientMutationId
            return applied
        }
        receipts[mutation.clientMutationId]?.let { return it }
        val answer = PendingAnswer.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        if (mutation.baseRevision != pendingRevision) {
            return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, pendingRevision).also {
                receipts[mutation.clientMutationId] = it
            }
        }
        val fact = when (answer.kind) {
            PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
            -> {
                if (answer.text.trim().isEmpty()) throw ApiException("bad_request", 400, "這一題需要內容才能存成品牌事實")
                facts[answer.pendingId] = answer.text
                PendingStatus.PENDING_STATUS_ANSWERED
            }
            PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> PendingStatus.PENDING_STATUS_NOT_DISCUSSED
            PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN
            else -> throw ApiException("bad_request", 400, "未知的待查回答種類")
        }
        pendingStatus = fact
        pendingRevision += 1
        appliedIds += mutation.clientMutationId
        val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, pendingRevision)
        receipts[mutation.clientMutationId] = receipt
        if (loseNextResponse) {
            loseNextResponse = false
            throw ApiException.network(IOException("回應在網路途中遺失"))
        }
        return receipt
    }

    private suspend fun sendTodo(mutation: PendingMutation): Receipt {
        receipts[mutation.clientMutationId]?.let { return it }
        val action = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { ProtoJson.parseInto(mutation.bodyJson, it) }
            .build()
        if (mutation.baseRevision != todoRevision) {
            return receipt(mutation, ReceiptStatus.RECEIPT_STATUS_CONFLICT, todoRevision).also {
                receipts[mutation.clientMutationId] = it
            }
        }
        when (action.kind) {
            com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY -> {
                val due = replyDueDate
                    ?: throw ApiException("bad_request", 400, "看不出回覆裡的期限")
                todoDueDate = due
                todoDueSource = com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY
            }
            com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                if (todoState != com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED) {
                    todoState = com.toptomcruise.missy.v2.TodoState.TODO_STATE_SNOOZED
                }
                todoSnoozedUntilMs = action.snoozeUntil.seconds * 1000 + action.snoozeUntil.nanos / 1_000_000
            }
            com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_ADD -> {
                todoState = com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED
                todoSnoozedUntilMs = null
            }
            else -> return fallback.sendMutation(mutation)
        }
        todoRevision += 1
        appliedIds += mutation.clientMutationId
        val applied = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, todoRevision)
        receipts[mutation.clientMutationId] = applied
        return applied
    }

    /** 另一支手機補了同一題：伺服器版本前進，之後拿舊版本送出的變更會被判衝突。 */
    fun advanceExternally(text: String) {
        facts[pendingId] = text
        pendingStatus = PendingStatus.PENDING_STATUS_ANSWERED
        pendingRevision += 1
    }

    /** 回執成功後補拉失敗：模擬套用完成但回應期間斷線。 */
    var failGetDraft = false

    override suspend fun getDraft(draftId: String): Draft {
        if (failGetDraft) throw IOException("補拉失敗")
        return fallback.draft ?: serverDraft()
    }

    fun serverDraft(): Draft {
        val builder = Draft.newBuilder()
            .setWorkspaceId(WORKSPACE)
            .setDraftId(draftId)
            .setRecordingId("rec_reference")
            .setRevision(1)
            .setState(com.toptomcruise.missy.v2.DraftState.DRAFT_STATE_READY)
            .setSummary(
                summary {
                    conclusion = "這一場只有一題待查"
                    statement?.let {
                        points.add(
                            summaryPoint {
                                text = it
                                this.pendingId = this@ReferenceCloud.pendingId
                                sourceRef = localSourceRef {
                                    deviceId = "device_test"
                                    recordingId = "rec_reference"
                                    startMs = 258_000
                                    endMs = 266_000
                                    excerpt = "總部這邊就能簽"
                                }
                            },
                        )
                    }
                },
            )
        builder.addPending(
            pendingQuestion {
                workspaceId = WORKSPACE
                this.pendingId = this@ReferenceCloud.pendingId
                this.draftId = this@ReferenceCloud.draftId
                reason = "原話只說「總部這邊就能簽」，沒有提到是誰"
                status = pendingStatus
                revision = pendingRevision
                questionKey = "budget_owner"
            },
        )
        facts[pendingId]?.let { fact ->
            builder.addBrandFacts(
                com.toptomcruise.missy.v2.brandFact {
                    workspaceId = WORKSPACE
                    brandFactId = "fact_reference"
                    brandId = "brand_reference"
                    this.pendingId = this@ReferenceCloud.pendingId
                    text = fact
                },
            )
        }
        builder.addLetters(
            com.toptomcruise.missy.v2.letter {
                workspaceId = WORKSPACE
                this.letterId = this@ReferenceCloud.letterId
                this.draftId = this@ReferenceCloud.draftId
                channel = com.toptomcruise.missy.v2.LetterChannel.LETTER_CHANNEL_EMAIL
                revision = 4
                subject = "原本的主旨"
                paragraphs.add(com.toptomcruise.missy.v2.letterParagraph { text = "林經理您好：" })
            },
        )
        builder.addTodos(
            com.toptomcruise.missy.v2.todoCard {
                workspaceId = WORKSPACE
                this.todoId = this@ReferenceCloud.todoId
                this.draftId = this@ReferenceCloud.draftId
                text = todoText
                state = todoState
                revision = todoRevision
                due = com.toptomcruise.missy.v2.todoDue {
                    state = if (todoDueDate.isEmpty()) {
                        com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_PENDING
                    } else {
                        com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_FIXED
                    }
                    source = todoDueSource
                    dueDate = todoDueDate
                }
                todoSnoozedUntilMs?.let { snoozedUntil = timestampFromEpochMillis(it) }
            },
        )
        builder.addEvidence(
            facetEvidence {
                workspaceId = WORKSPACE
                evidenceId = "evidence_reference"
                this.draftId = this@ReferenceCloud.draftId
                facetKey = "E"
                status = FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE
                point = "總部就能簽，但沒說是誰"
                this.pendingId = this@ReferenceCloud.pendingId
                revision = 1
            },
        )
        return builder.build()
    }

    private fun receipt(mutation: PendingMutation, status: ReceiptStatus, revision: Long): Receipt =
        Receipt.newBuilder().apply {
            workspaceId = WORKSPACE
            this.mutation = com.toptomcruise.missy.v2.mutationRef {
                workspaceId = WORKSPACE
                clientMutationId = mutation.clientMutationId
                entityId = mutation.entityId
                baseRevision = mutation.baseRevision
            }
            this.status = status
            this.revision = revision
        }.build()

    // ---------------------------------------------------------------- 案情事實（票 #58）

    /** 事實動作的每一次送出（重試也算一筆）：用來核對同一個 id 只生效一次。 */
    data class FactAttempt(
        val factId: String,
        val clientMutationId: String,
        val baseRevision: Long,
        val kind: BrandFactActionKind,
        val laterUntilMs: Long?,
    )

    /** 雲端的事實：proto 就是真相，缺 state 一律當已確認（升級前的舊列）。 */
    val factProtos = linkedMapOf<String, BrandFact>()
    val factAttempts = mutableListOf<FactAttempt>()

    /** 雲端真的改了東西的 id：同一個 id 出現兩次就是套用兩次。 */
    val appliedFactIds = mutableListOf<String>()

    /** 每一次真的改動後的版本（同一筆事實照時間序）：版號只能往上、已確認不能變回希望。 */
    val factTransitions = mutableListOf<BrandFact>()

    private val factReceipts = mutableMapOf<String, BrandFactMutationResult>()

    /** 確認時間只由這裡決定，測試可比對。 */
    var factConfirmedAtMs: Long = 1_767_000_000_000L

    /** 下一次送出先套用、再把回應弄丟（模擬斷線）：重送同一個 id 只會拿到同一包，不會再套用一次。 */
    var loseNextFactResponse = false

    fun seedFact(fact: BrandFact) {
        factProtos[fact.brandFactId] = fact
    }

    fun resetFacts() {
        factProtos.clear()
        factAttempts.clear()
        appliedFactIds.clear()
        factTransitions.clear()
        factReceipts.clear()
    }

    /**
     * `POST /v1/facts/{id}/actions` 的參考語意：
     * - 同一個 client_mutation_id 重送回同一包，不再套用。
     * - 以最後要的狀態判斷：已經確認就回成功、版號與確認時間都不動（不論 base 多舊）。
     * - 真的要改才看 base：對不上回 CONFLICT 並帶雲端現況；對得上才套用、版號 +1。
     * - 稍後不改層級，只把再問的時間往後；改成已確認會清掉那個時間。
     */
    override suspend fun factAction(brandFactId: String, bodyJson: String): BrandFactMutationResult {
        val action = BrandFactAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientMutationId = action.mutation.clientMutationId
        val baseRevision = action.mutation.baseRevision
        factAttempts += FactAttempt(
            factId = brandFactId,
            clientMutationId = clientMutationId,
            baseRevision = baseRevision,
            kind = action.kind,
            laterUntilMs = action.laterUntilOrNull?.let { it.seconds * 1000 + it.nanos / 1_000_000 },
        )
        factReceipts[clientMutationId]?.let { return it }
        val current = factProtos[brandFactId] ?: throw ApiException("not_found", 404, "找不到這筆事實")
        val state = effectiveState(current)
        if (state == BrandFactState.BRAND_FACT_STATE_CONFIRMED) {
            return settle(clientMutationId, current, baseRevision).also { throwIfLost() }
        }
        if (baseRevision != current.revision) {
            return factReceipt(clientMutationId, brandFactId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, current, baseRevision)
        }
        val updated = when (action.kind) {
            BrandFactActionKind.BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED -> current.toBuilder()
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setConfirmedAt(timestampFromEpochMillis(factConfirmedAtMs))
                .setRevision(current.revision + 1)
                .clearLaterUntil()
                .build()
            BrandFactActionKind.BRAND_FACT_ACTION_KIND_SNOOZE -> current.toBuilder()
                .setLaterUntil(action.laterUntil)
                .setRevision(current.revision + 1)
                .build()
            else -> throw ApiException("bad_request", 400, "未知的事實動作")
        }
        factProtos[brandFactId] = updated
        factTransitions += updated
        appliedFactIds += clientMutationId
        return settle(clientMutationId, updated, baseRevision)
            .also { throwIfLost() }
    }

    private fun throwIfLost() {
        if (loseNextFactResponse) {
            loseNextFactResponse = false
            throw ApiException.network(IOException("回應在網路途中遺失"))
        }
    }

    /** 另一支手機先送出了同一筆：版本往前；這台之後拿舊 base 送出就會被拒。 */
    fun advanceFactExternally(fact: BrandFact) {
        val current = factProtos[fact.brandFactId]
        // 已確認後再按一次：雲端什麼都不改，不記一筆新版本。
        if (current != null && fact.revision <= current.revision) return
        factProtos[fact.brandFactId] = fact
        factTransitions += fact
    }

    private fun settle(
        clientMutationId: String,
        fact: BrandFact,
        baseRevision: Long,
    ): BrandFactMutationResult =
        factReceipt(
            clientMutationId,
            fact.brandFactId,
            ReceiptStatus.RECEIPT_STATUS_APPLIED,
            fact,
            baseRevision,
        )

    private fun factReceipt(
        clientMutationId: String,
        factId: String,
        status: ReceiptStatus,
        fact: BrandFact,
        baseRevision: Long,
    ): BrandFactMutationResult {
        val result = BrandFactMutationResult.newBuilder()
            .setReceipt(
                Receipt.newBuilder().apply {
                    workspaceId = WORKSPACE
                    mutation = com.toptomcruise.missy.v2.mutationRef {
                        workspaceId = WORKSPACE
                        this.clientMutationId = clientMutationId
                        entityId = factId
                        this.baseRevision = baseRevision
                    }
                    this.status = status
                    revision = fact.revision
                }.build(),
            )
            .setFact(fact)
            .build()
        factReceipts[clientMutationId] = result
        return result
    }

    fun effectiveState(fact: BrandFact): BrandFactState =
        if (fact.state == BrandFactState.BRAND_FACT_STATE_UNSPECIFIED) {
            BrandFactState.BRAND_FACT_STATE_CONFIRMED
        } else {
            fact.state
        }

    private companion object {
        const val WORKSPACE = "ws_test"
    }
}
