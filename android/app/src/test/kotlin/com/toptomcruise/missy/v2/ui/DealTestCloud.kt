package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.deal.AssignDraftBody
import com.toptomcruise.missy.v2.data.deal.DealAssignmentSource
import com.toptomcruise.missy.v2.data.deal.DealAssignmentStatus
import com.toptomcruise.missy.v2.data.deal.DealMutationResultWire
import com.toptomcruise.missy.v2.data.deal.DealSnapshotWire
import com.toptomcruise.missy.v2.data.deal.DealWire
import com.toptomcruise.missy.v2.data.deal.DraftDealFields
import com.toptomcruise.missy.v2.data.deal.DraftWire
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldConflict
import com.toptomcruise.missy.v2.mutationRef
import com.toptomcruise.missy.v2.receipt
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import java.io.IOException

/**
 * 雲端案子端點的測試替身：版本鎖、同一個 client_mutation_id 冪等回同一包、
 * 改選把草稿與這一場的待辦、事實一起換案；查案子只回自己的內容。
 * 絕不打 staging，也不連其他網路。
 */
class DealFakeCloud(
    val fallback: FakeCloudApi = FakeCloudApi(),
) : CloudApi by fallback {
    data class AssignCall(
        val draftId: String,
        val clientMutationId: String,
        val baseRevision: Long,
        val bodyJson: String,
    )

    val serverDrafts = LinkedHashMap<String, Draft>()
    val serverFields = LinkedHashMap<String, DraftDealFields>()
    val serverBrands = mutableMapOf<String, String>()
    val serverDeals = LinkedHashMap<String, DealWire>()
    private val dealFacts = mutableMapOf<String, MutableList<BrandFact>>()
    private val dealTodos = mutableMapOf<String, MutableList<TodoCard>>()
    private val receipts = mutableMapOf<String, DealMutationResultWire>()

    val assignCalls = mutableListOf<AssignCall>()
    val appliedAssignments = mutableListOf<String>()
    var offline = false
    /** 先套用或決定衝突，再把回應卡在這裡（模擬晚到的回執）。 */
    var returnGate: CompletableDeferred<Unit>? = null
    var onAssignComputed: (() -> Unit)? = null
    private var newDealCounter = 0

    fun seedDraft(draft: Draft, fields: DraftDealFields, brandId: String) {
        serverDrafts[draft.draftId] = draft
        serverFields[draft.draftId] = fields
        serverBrands[draft.draftId] = brandId
    }

    fun seedDeal(deal: DealWire, facts: List<BrandFact> = emptyList(), todos: List<TodoCard> = emptyList()) {
        serverDeals[deal.dealId] = deal
        dealFacts[deal.dealId] = facts.toMutableList()
        dealTodos[deal.dealId] = todos.toMutableList()
    }

    /** 另一台手機先改選了：伺服器版號前進、歸屬換案。 */
    fun advanceAssignmentExternally(draftId: String, dealId: String, shortName: String) {
        val draft = serverDrafts[draftId] ?: error("沒有這份草稿")
        val old = serverFields[draftId] ?: DraftDealFields.Empty
        serverFields[draftId] = DraftDealFields(
            dealId = dealId,
            assignmentStatus = DealAssignmentStatus.CONFIRMED,
            assignmentSource = old.assignmentSource,
            suggestedDealShortName = old.suggestedDealShortName,
            dealShortName = shortName,
        )
        serverDrafts[draftId] = draft.toBuilder().setRevision(draft.revision + 1).build()
    }

    fun snapshot(dealId: String): DealSnapshotWire {
        val deal = serverDeals[dealId] ?: error("沒有這個案子 $dealId")
        val draftIds = serverDrafts.values.filter { draft ->
            val fields = serverFields[draft.draftId]
            fields != null && fields.dealId == dealId && fields.assignmentStatus != DealAssignmentStatus.UNASSIGNED
        }.map { it.draftId }
        val facts = mutableListOf<BrandFact>()
        facts += dealFacts[dealId].orEmpty()
        for (id in draftIds) facts += serverDrafts[id]!!.brandFactsList
        val todos = mutableListOf<TodoCard>()
        todos += dealTodos[dealId].orEmpty()
        for (id in draftIds) todos += serverDrafts[id]!!.todosList
        return DealSnapshotWire(deal.workspaceId, deal, facts, todos, draftIds)
    }

    override suspend fun getDraft(draftId: String): Draft =
        serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")

    override suspend fun getDraftDealFields(draftId: String): DraftDealFields? {
        if (offline) throw ApiException.network(IOException("offline"))
        return serverFields[draftId]
    }

    override suspend fun listDeals(brandId: String): List<DealWire> {
        if (offline) throw ApiException.network(IOException("offline"))
        return serverDeals.values.filter { it.brandId == brandId }
    }

    override suspend fun dealSnapshot(dealId: String): DealSnapshotWire {
        if (offline) throw ApiException.network(IOException("offline"))
        return snapshot(dealId)
    }

    override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResultWire {
        val root = JSONObject(bodyJson)
        val mutation = root.getJSONObject("mutation")
        val clientId = mutation.getString("clientMutationId")
        val baseRevision = mutation.optString("baseRevision").toLongOrNull() ?: mutation.optLong("baseRevision")
        assignCalls += AssignCall(draftId, clientId, baseRevision, bodyJson)
        receipts[clientId]?.let { cached ->
            returnGate?.await()
            return cached
        }
        if (offline) throw ApiException.network(IOException("offline"))
        val draft = serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")
        val body = AssignDraftBody.parse(bodyJson) ?: throw ApiException("bad_request", 400, "歸案格式不對")
        val currentDealId = serverFields[draftId]?.dealId.orEmpty()
        if (baseRevision != draft.revision) {
            val receipt = buildReceipt(
                clientId = clientId,
                draftId = draftId,
                status = ReceiptStatus.RECEIPT_STATUS_CONFLICT,
                revision = draft.revision,
                baseRevision = baseRevision,
                conflictField = "deal_id",
            )
            val result = DealMutationResultWire(receipt, serverDeals[currentDealId])
            receipts[clientId] = result
            onAssignComputed?.invoke()
            returnGate?.await()
            return result
        }
        val brandId = serverBrands[draftId] ?: error("沒有品牌 $draftId")
        val targetDeal: DealWire = if (body.isExisting) {
            val found = serverDeals[body.dealId] ?: throw ApiException("not_found", 404, "找不到這個案子")
            if (found.brandId != brandId) throw ApiException("bad_request", 400, "這個案子不屬於這個品牌")
            found
        } else {
            val name = body.shortName.trim()
            if (name.isEmpty()) throw ApiException("bad_request", 400, "短名稱不可空白")
            if (body.brandId != brandId) throw ApiException("bad_request", 400, "新案必須是這個品牌")
            val id = "deal_new_" + (++newDealCounter)
            DealWire(
                workspaceId = draft.workspaceId,
                dealId = id,
                brandId = brandId,
                shortName = name,
                revision = 1,
                createdAtMs = 1,
                updatedAtMs = 1,
            ).also {
                serverDeals[id] = it
                dealFacts[id] = mutableListOf()
                dealTodos[id] = mutableListOf()
            }
        }
        val nextRevision = draft.revision + 1
        serverDrafts[draftId] = draft.toBuilder().setRevision(nextRevision).build()
        val old = serverFields[draftId] ?: DraftDealFields.Empty
        serverFields[draftId] = DraftDealFields(
            dealId = targetDeal.dealId,
            assignmentStatus = DealAssignmentStatus.CONFIRMED,
            assignmentSource = old.assignmentSource,
            suggestedDealShortName = old.suggestedDealShortName,
            dealShortName = targetDeal.shortName,
        )
        val receipt = buildReceipt(
            clientId = clientId,
            draftId = draftId,
            status = ReceiptStatus.RECEIPT_STATUS_APPLIED,
            revision = nextRevision,
            baseRevision = baseRevision,
        )
        val result = DealMutationResultWire(receipt, targetDeal)
        receipts[clientId] = result
        if (clientId !in appliedAssignments) appliedAssignments += clientId
        onAssignComputed?.invoke()
        returnGate?.await()
        return result
    }

    private fun buildReceipt(
        clientId: String,
        draftId: String,
        status: ReceiptStatus,
        revision: Long,
        baseRevision: Long,
        conflictField: String? = null,
    ): Receipt = receipt {
        workspaceId = "ws_test"
        mutation = mutationRef {
            workspaceId = "ws_test"
            clientMutationId = clientId
            entityId = draftId
            this.baseRevision = baseRevision
        }
        this.status = status
        this.revision = revision
        conflictField?.let { field ->
            conflicts.add(
                fieldConflict {
                    this.field = field
                    this.baseRevision = baseRevision
                    serverRevision = revision
                },
            )
        }
    }
}

fun dealLabelDraft(
    draftId: String,
    brandId: String,
    brandLabel: String,
    dealId: String,
    dealShortName: String,
    status: DealAssignmentStatus,
    suggestedShortName: String = "",
    conclusion: String = "先從兩家旗艦店導入",
    todoList: List<TodoCard> = emptyList(),
    factList: List<BrandFact> = emptyList(),
    revision: Long = 1,
): Draft = draft {
    workspaceId = "ws_test"
    this.draftId = draftId
    recordingId = "rec_$draftId"
    this.revision = revision
    state = com.toptomcruise.missy.v2.DraftState.DRAFT_STATE_READY
    summary = summary {
        this.conclusion = conclusion
        points.add(
            summaryPoint {
                text = "第一個月看客單決定五店"
            },
        )
    }
    framework = com.toptomcruise.missy.v2.meddicFramework {
        name = "MEDDIC"
    }
    todoList.forEach { todos.add(it) }
    factList.forEach { brandFacts.add(it) }
}

fun dealFields(
    dealId: String,
    dealShortName: String,
    status: DealAssignmentStatus,
    suggestedShortName: String = "",
): DraftDealFields = DraftDealFields(
    dealId = dealId,
    assignmentStatus = status,
    assignmentSource = if (status == DealAssignmentStatus.SUGGESTED) DealAssignmentSource.MODEL else DealAssignmentSource.UNSPECIFIED,
    suggestedDealShortName = suggestedShortName,
    dealShortName = dealShortName,
)

fun dealFact(id: String, brandId: String, text: String, pendingId: String = ""): BrandFact = brandFact {
    workspaceId = "ws_test"
    brandFactId = id
    this.brandId = brandId
    this.pendingId = pendingId
    this.text = text
}

fun dealTodo(id: String, draftId: String, text: String, dueDate: String = "2026-12-21"): TodoCard = todoCard {
    workspaceId = "ws_test"
    todoId = id
    this.draftId = draftId
    this.text = text
    state = TodoState.TODO_STATE_SUGGESTED
    revision = 1
    due = todoDue {
        state = TodoDueState.TODO_DUE_STATE_FIXED
        source = TodoDueSource.TODO_DUE_SOURCE_AGENT
        this.dueDate = dueDate
    }
}

fun draftDealJsonPreview(draft: Draft): String = ProtoJson.write(draft)
