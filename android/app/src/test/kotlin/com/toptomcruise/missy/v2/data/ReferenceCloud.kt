package com.toptomcruise.missy.v2.data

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
) : CloudApi by fallback {
    val receipts = mutableMapOf<String, Receipt>()

    /** 一題一筆事實：pendingId → text。 */
    val facts = mutableMapOf<String, String>()
    val attempts = mutableListOf<PendingMutation>()

    var pendingRevision = 1L
    var pendingStatus = PendingStatus.PENDING_STATUS_OPEN

    /** 下一次送出先套用、再把回應弄丟（模擬斷線）：重送同一個 id 會拿到同一張回執。 */
    var loseNextResponse = false

    /** 下一次送出回指定的可重試錯誤（不套用）：模擬上游 5xx／斷網。 */
    var failNext: ApiException? = null

    /** 下一次送出回 400（不套用）：使用者的字必須留在手機上。 */
    var rejectNext = false

    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        attempts += mutation
        failNext?.let {
            failNext = null
            throw it
        }
        if (rejectNext) {
            rejectNext = false
            throw ApiException("bad_request", 400, "伺服器拒絕這次內容")
        }
        // 只有待查回答由這裡模擬；信稿與待辦沿用 FakeCloudApi 的版本語義。
        if (mutation.kind != com.toptomcruise.missy.v2.data.draft.MutationKind.PENDING_ANSWER) {
            return fallback.sendMutation(mutation)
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
        val receipt = receipt(mutation, ReceiptStatus.RECEIPT_STATUS_APPLIED, pendingRevision)
        receipts[mutation.clientMutationId] = receipt
        if (loseNextResponse) {
            loseNextResponse = false
            throw ApiException.network(IOException("回應在網路途中遺失"))
        }
        return receipt
    }

    /** 另一支手機補了同一題：伺服器版本前進，之後拿舊版本送出的變更會被判衝突。 */
    fun advanceExternally(text: String) {
        facts[pendingId] = text
        pendingStatus = PendingStatus.PENDING_STATUS_ANSWERED
        pendingRevision += 1
    }

    override suspend fun getDraft(draftId: String): Draft = serverDraft()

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

    private companion object {
        const val WORKSPACE = "ws_test"
    }
}
