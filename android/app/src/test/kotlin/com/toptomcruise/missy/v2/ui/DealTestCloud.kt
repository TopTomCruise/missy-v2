package com.toptomcruise.missy.v2.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeTestRule
import com.toptomcruise.missy.v2.AssignDraft
import com.toptomcruise.missy.v2.AssignDraftTodoDeal
import com.toptomcruise.missy.v2.AssignDraftTodoDealResult
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoAssignmentState
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.UndoDraftAutoActions
import com.toptomcruise.missy.v2.UndoDraftAutoActionsResult
import com.toptomcruise.missy.v2.DealProgressCandidate
import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DealProgressDecision
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DecideDealProgressCandidate
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandAssignmentResult
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.BrandList
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactAction
import com.toptomcruise.missy.v2.BrandFactActionKind
import com.toptomcruise.missy.v2.BrandFactMutationResult
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealList
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealProgress
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealProgressMutationResult
import com.toptomcruise.missy.v2.DismissDealStageSuggestion
import com.toptomcruise.missy.v2.SetDealProgress
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.UndoExpectedClose
import com.toptomcruise.missy.v2.SetExpectedClose
import com.toptomcruise.missy.v2.DecideExpectedCloseSuggestion
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.ExpectedCloseMutationResult
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAssignmentTarget
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.WorkspaceDeals
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.fieldConflict
import com.toptomcruise.missy.v2.meddicFramework
import com.toptomcruise.missy.v2.mutationRef
import com.toptomcruise.missy.v2.receipt
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CompletableDeferred
import java.io.IOException

/**
 * 雲端案子端點的測試替身：版本鎖、同一個 client_mutation_id 冪等回同一包、
 * 改選把草稿與這一場的待辦、事實一起換案；查案子只回自己的內容。
 * 全部使用 contract/gen/kotlin 的生成型別，絕不打 staging，也不連其他網路。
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
    val serverDeals = LinkedHashMap<String, Deal>()
    private val dealFacts = mutableMapOf<String, MutableList<BrandFact>>()
    private val dealTodos = mutableMapOf<String, MutableList<TodoCard>>()
    private val receipts = mutableMapOf<String, DealMutationResult>()
    private val brandReceipts = mutableMapOf<String, BrandAssignmentResult>()

    data class BrandAssignCall(
        val draftId: String,
        val clientMutationId: String,
        val baseRevision: Long,
        val bodyJson: String,
    )

    /** 雲端實際存在的品牌（依建立順序）：同名也照建，不合併。 */
    val brands = LinkedHashMap<String, Brand>()
    private var newBrandCounter = 0
    data class BrandCreateCall(val requestId: String, val displayName: String)
    val brandCreateCalls = mutableListOf<BrandCreateCall>()
    private val brandCreateRequests = mutableMapOf<String, Brand>()

    val assignCalls = mutableListOf<AssignCall>()
    val appliedAssignments = mutableListOf<String>()
    data class UndoAutoCall(val draftId: String, val clientMutationId: String, val baseRevision: Long, val scope: DraftAutoUndoScope, val todoId: String, val bodyJson: String, val itemId: String = "")
    val undoAutoCalls = mutableListOf<UndoAutoCall>()
    private val undoAutoReceipts = mutableMapOf<String, UndoDraftAutoActionsResult>()
    var dropNextUndoAutoResponse = false
    data class AssignTodoDealCall(val draftId: String, val clientMutationId: String, val baseRevision: Long, val todoId: String, val dealId: String, val bodyJson: String)
    val assignTodoDealCalls = mutableListOf<AssignTodoDealCall>()
    private val assignTodoDealReceipts = mutableMapOf<String, AssignDraftTodoDealResult>()
    var dropNextAssignTodoDealResponse = false
    var assignTodoDealGate: CompletableDeferred<Unit>? = null
    val brandAssignCalls = mutableListOf<BrandAssignCall>()
    val appliedBrandAssignments = mutableListOf<String>()
    /** 接下來這幾次改選品牌要先拋的錯（重試、被拒、放棄）；用完就回到正常行為。 */
    val brandAssignFailures = mutableListOf<Throwable>()
    /** `GET /v1/deals` 的順序：品牌建立順序、品牌內案子建立順序。沒設就照種子順序。 */
    var dealOrder: List<String> = emptyList()
    /** 雲端套用了，但回應在網路途中掉了：照樣生效，這一台收不到。 */
    var dropNextBrandAssignmentResponse = false
    var offline = false
    /** 雲端改選品牌時在同一個交易裡改掉的信稿（票 #314）；預設不動。 */
    var refitLetter: (Letter) -> Letter = { it }

    /** 先套用或決定衝突，再把回應卡在這裡（模擬晚到的回執）。 */
    var returnGate: CompletableDeferred<Unit>? = null
    var onAssignComputed: (() -> Unit)? = null
    /** 改選品牌已套用但回應還沒回來：模擬慢網路時使用者又按了一次。 */
    var brandAssignGate: CompletableDeferred<Unit>? = null
    /** 票 #577：不列出的備用品牌，改回它那一場就是未歸。 */
    val unlistedBrandIds = mutableSetOf<String>()
    private var newDealCounter = 0

    /** 雲端每份草稿都帶自己的 brand_id 與 brand_display_name；替身直接照草稿回傳。 */
    fun seedDraft(draft: Draft) {
        serverDrafts[draft.draftId] = draft
        seedBrand(draft.brandId, draft.brandDisplayName)
    }

    fun seedDeal(deal: Deal, facts: List<BrandFact> = emptyList(), todos: List<TodoCard> = emptyList()) {
        serverDeals[deal.dealId] = deal
        dealFacts[deal.dealId] = facts.toMutableList()
        dealTodos[deal.dealId] = todos.toMutableList()
        seedBrand(deal.brandId, deal.brandDisplayName)
    }

    private fun seedBrand(brandId: String, displayName: String) {
        if (brandId.isBlank() || displayName.isBlank() || brandId in brands) return
        brands[brandId] = com.toptomcruise.missy.v2.brand {
            this.brandId = brandId
            this.displayName = displayName
            revision = 1
            createdAt = timestampFromEpochMillis(1)
            updatedAt = timestampFromEpochMillis(1)
        }
    }

    /** 另一台手機先改選了：伺服器版號前進、歸屬換案。 */
    fun advanceAssignmentExternally(draftId: String, dealId: String, shortName: String) {
        val draft = serverDrafts[draftId] ?: error("沒有這份草稿")
        serverDrafts[draftId] = draft.toBuilder()
            .setDealId(dealId)
            .setAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setDealShortName(shortName)
            .setRevision(draft.revision + 1)
            .build()
    }

    /** 另一台手機先把這一場搬到別的品牌的案子：伺服器版號前進、品牌與案子一起換。 */
    fun advanceBrandExternally(
        draftId: String,
        brandId: String,
        brandDisplayName: String,
        dealId: String,
        shortName: String,
        revision: Long,
    ) {
        val draft = serverDrafts[draftId] ?: error("沒有這份草稿")
        serverDrafts[draftId] = draft.toBuilder()
            .setBrandId(brandId)
            .setBrandDisplayName(brandDisplayName)
            .setDealId(dealId)
            .setDealShortName(shortName)
            .setAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setRevision(revision)
            .build()
    }

    // ---- 票 #367：品牌頁新增與改名商機 ----

    data class DealWriteCall(val targetId: String, val clientMutationId: String, val shortName: String)

    val dealCreateCalls = mutableListOf<DealWriteCall>()
    val dealRenameCalls = mutableListOf<DealWriteCall>()
    var dealCreateGate: CompletableDeferred<Unit>? = null
    /** 雲端已經建好但回應遺失。 */
    var dropNextDealResponse = false
    private val dealWriteReceipts = mutableMapOf<String, DealMutationResult>()
    private var manualDealCounter = 0

    override suspend fun createDeal(brandId: String, bodyJson: String): DealMutationResult {
        val body = com.toptomcruise.missy.v2.CreateDeal.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        dealCreateCalls += DealWriteCall(brandId, clientId, body.shortName)
        if (offline) throw ApiException.network(IOException("offline"))
        dealCreateGate?.await()
        val result = dealWriteReceipts[clientId] ?: takeUnnamed(brandId, clientId, body) ?: run {
            val deal = Deal.newBuilder()
                .setWorkspaceId("ws_test")
                .setDealId("deal_manual_${++manualDealCounter}")
                .setBrandId(brandId)
                .setBrandDisplayName(brands[brandId]?.displayName.orEmpty())
                .setShortName(body.shortName)
                .setRevision(1)
                .setCreatedAt(timestampFromEpochMillis(1))
                .setUpdatedAt(timestampFromEpochMillis(1))
                .build()
            seedDeal(deal)
            fallback.seedUpdateDeal(deal.dealId, brandId, "ws_test", emptyList(), emptyList())
            dealWriteResult(clientId, brandId, ReceiptStatus.RECEIPT_STATUS_APPLIED, deal)
                .also { dealWriteReceipts[clientId] = it }
        }
        if (dropNextDealResponse) {
            dropNextDealResponse = false
            throw ApiException.network(IOException("lost"))
        }
        return result
    }

    override suspend fun renameDeal(dealId: String, bodyJson: String): DealMutationResult {
        val body = com.toptomcruise.missy.v2.RenameDeal.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        dealRenameCalls += DealWriteCall(dealId, clientId, body.shortName)
        if (offline) throw ApiException.network(IOException("offline"))
        dealWriteReceipts[clientId]?.let { return it }
        val deal = serverDeals[dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
        val result = if (body.mutation.baseRevision != deal.revision) {
            dealWriteResult(clientId, dealId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, deal)
        } else {
            val renamed = deal.toBuilder().setShortName(body.shortName).setRevision(deal.revision + 1).build()
            serverDeals[dealId] = renamed
            dealWriteResult(clientId, dealId, ReceiptStatus.RECEIPT_STATUS_APPLIED, renamed)
        }
        dealWriteReceipts[clientId] = result
        return result
    }

    /** 同雲端：名字沒人動過的「未命名商機」改名給新的這一個用。 */
    private fun takeUnnamed(brandId: String, clientId: String, body: com.toptomcruise.missy.v2.CreateDeal): DealMutationResult? {
        if (!body.reuseUnnamed) return null
        val deal = serverDeals.values.firstOrNull {
            it.brandId == brandId && it.shortName == "未命名商機" && it.revision == 1L + it.stageHistoryCount
        } ?: return null
        val renamed = deal.toBuilder().setShortName(body.shortName).setRevision(deal.revision + 1).build()
        serverDeals[deal.dealId] = renamed
        return dealWriteResult(clientId, brandId, ReceiptStatus.RECEIPT_STATUS_APPLIED, renamed).also { dealWriteReceipts[clientId] = it }
    }

    // ---- 票 #375：對話加待辦與收回 ----

    data class TodoCreateCall(val dealId: String, val clientMutationId: String, val text: String, val dueDate: String)

    val todoCreateCalls = mutableListOf<TodoCreateCall>()
    val todoUndoCalls = mutableListOf<Pair<String, Boolean>>()
    private val todoReceipts = mutableMapOf<String, com.toptomcruise.missy.v2.TodoMutationResult>()
    private val todoUndoReceipts = mutableMapOf<String, com.toptomcruise.missy.v2.UndoCreateTodoResult>()
    private var chatTodoCounter = 0
    var dropNextTodoResponse = false

    /** 改期限的回覆：雲端讀懂後換成這一天。 */
    var replyDueDate = ""
    var todoCreateGate: CompletableDeferred<Unit>? = null
    /** 這一句內容的待辦雲端不收（票 #420：好幾筆裡一筆失敗）。 */
    var rejectTodoText: String? = null

    /** 票 #521：對話已讀懂的改期限（帶 due_date／due_at／clear_due）走這裡；記錄呼叫、版本鎖與重放。 */
    val dueChangeCalls = mutableListOf<Triple<String, Long, String>>()
    var dueChangeGate: CompletableDeferred<Unit>? = null
    var dropNextDueResponse = false
    private val dueReceipts = mutableMapOf<String, Receipt>()

    /** 另一台手機先改了那一件：伺服器版號前進。 */
    fun advanceTodoExternally(todoId: String, change: (TodoCard.Builder) -> Unit) {
        val dealId = dealTodos.entries.first { (_, list) -> list.any { it.todoId == todoId } }.key
        val current = dealTodos.getValue(dealId).first { it.todoId == todoId }
        val next = current.toBuilder().setRevision(current.revision + 1)
        change(next)
        replaceTodo(next.build())
    }

    fun todosOf(dealId: String): List<TodoCard> = dealTodos[dealId].orEmpty()

    fun replaceTodo(todo: TodoCard) {
        val list = dealTodos.getValue(todo.dealId)
        list[list.indexOfFirst { it.todoId == todo.todoId }] = todo
    }

    /** 對話建的待辦也收得到後續動作（完成、改字…）；其他的照舊交給草稿替身。 */
    override suspend fun sendMutation(mutation: PendingMutation): Receipt {
        if (mutation.route == MutationRoute.PENDING_ANSWER) return answerPending(mutation)
        val todo = dealTodos.values.flatten().firstOrNull { it.todoId == mutation.entityId }
        if (mutation.route != MutationRoute.TODO_ACTION || todo == null) return fallback.sendMutation(mutation)
        if (offline) throw ApiException.network(IOException("offline"))
        val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val resolvedDue = action.kind == TodoActionKind.TODO_ACTION_KIND_REPLY &&
            (action.dueDate.isNotEmpty() || action.hasDueAt() || action.clearDue)
        if (resolvedDue) {
            dueChangeCalls += Triple(action.mutation.clientMutationId, action.mutation.baseRevision, action.dueDate.ifEmpty { if (action.clearDue) "clear" else action.dueAt.toString() })
            dueChangeGate?.await()
            dueReceipts[action.mutation.clientMutationId]?.let { receipt ->
                if (dropNextDueResponse) {
                    dropNextDueResponse = false
                    throw ApiException.network(IOException("lost"))
                }
                return receipt
            }
            val conflict = mutation.baseRevision != todo.revision || todo.state == TodoState.TODO_STATE_DONE || todo.state == TodoState.TODO_STATE_DISMISSED
            val receipt = if (conflict) {
                Receipt.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setMutation(action.mutation)
                    .setStatus(ReceiptStatus.RECEIPT_STATUS_CONFLICT)
                    .setRevision(todo.revision)
                    .build()
            } else {
                val due = TodoDue.newBuilder().setSource(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
                if (action.clearDue) {
                    due.state = TodoDueState.TODO_DUE_STATE_PENDING
                } else {
                    due.state = TodoDueState.TODO_DUE_STATE_FIXED
                    if (action.hasDueAt()) due.dueAt = action.dueAt else due.dueDate = action.dueDate
                }
                val next = todo.toBuilder().setDue(due).setRevision(todo.revision + 1).build()
                replaceTodo(next)
                Receipt.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setMutation(action.mutation)
                    .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
                    .setRevision(next.revision)
                    .build()
            }
            dueReceipts[action.mutation.clientMutationId] = receipt
            if (dropNextDueResponse) {
                dropNextDueResponse = false
                throw ApiException.network(IOException("lost"))
            }
            return receipt
        }
        val next = todo.toBuilder().setRevision(todo.revision + 1)
        when (action.kind) {
            TodoActionKind.TODO_ACTION_KIND_COMPLETE -> next.state = TodoState.TODO_STATE_DONE
            TodoActionKind.TODO_ACTION_KIND_REMOVE -> next.state = TodoState.TODO_STATE_DISMISSED
            TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT -> next.text = action.text
            TodoActionKind.TODO_ACTION_KIND_REPLY -> next.due = todo.due.toBuilder().setDueDate(replyDueDate).build()
            else -> Unit
        }
        replaceTodo(next.build())
        return Receipt.newBuilder()
            .setWorkspaceId("ws_test")
            .setMutation(action.mutation)
            .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
            .setRevision(next.revision)
            .build()
    }

    override suspend fun createTodo(dealId: String, bodyJson: String): com.toptomcruise.missy.v2.TodoMutationResult {
        val body = com.toptomcruise.missy.v2.CreateTodoRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        todoCreateCalls += TodoCreateCall(dealId, clientId, body.text, body.dueDate)
        if (offline) throw ApiException.network(IOException("offline"))
        todoCreateGate?.await()
        if (body.text == rejectTodoText) throw ApiException("invalid_request", 400, "這一件寫不進去")
        val result = todoReceipts[clientId] ?: run {
            if (dealId !in serverDeals) throw ApiException("not_found", 404, "找不到這個商機")
            val todo = todoCard {
                workspaceId = "ws_test"
                todoId = "todo_chat_${++chatTodoCounter}"
                text = body.text
                state = TodoState.TODO_STATE_ADDED
                revision = 1
                this.dealId = dealId
                acceptsInput = true
                due = todoDue {
                    state = if (body.dueDate.isEmpty()) TodoDueState.TODO_DUE_STATE_PENDING else TodoDueState.TODO_DUE_STATE_FIXED
                    source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                    dueDate = body.dueDate
                }
            }
            dealTodos.getOrPut(dealId) { mutableListOf() }.add(todo)
            com.toptomcruise.missy.v2.TodoMutationResult.newBuilder()
                .setReceipt(
                    Receipt.newBuilder().setMutation(body.mutation).setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED).setRevision(1),
                )
                .setTodo(todo)
                .build()
                .also { todoReceipts[clientId] = it }
        }
        if (dropNextTodoResponse) {
            dropNextTodoResponse = false
            throw ApiException.network(IOException("lost"))
        }
        return result
    }

    override suspend fun undoCreateTodo(todoId: String, bodyJson: String): com.toptomcruise.missy.v2.UndoCreateTodoResult {
        val body = com.toptomcruise.missy.v2.UndoCreateTodoRequest.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        todoUndoCalls += todoId to body.removeDeal
        if (offline) throw ApiException.network(IOException("offline"))
        todoUndoReceipts[todoId]?.let { return it }
        val todo = dealTodos.values.flatten().firstOrNull { it.todoId == todoId }
            ?: throw ApiException("not_found", 404, "找不到這張待辦")
        if (todo.revision != 1L || todo.state != TodoState.TODO_STATE_ADDED) {
            throw ApiException("conflict", 409, "這件待辦已經動過，不能復原")
        }
        val dismissed = todo.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).setRevision(2).build()
        replaceTodo(dismissed)
        val deal = serverDeals[todo.dealId]
        val removeDeal = body.removeDeal && deal != null && deal.revision == 1L && deal.notesRevision == 0L &&
            dealFacts[todo.dealId].orEmpty().isEmpty() && dealTodos[todo.dealId].orEmpty().none { it.todoId != todoId && it.todoId !in todoUndoReceipts } &&
            serverDrafts.values.none { it.dealId == todo.dealId }
        if (removeDeal) serverDeals.remove(todo.dealId)
        return com.toptomcruise.missy.v2.UndoCreateTodoResult.newBuilder()
            .setTodo(dismissed)
            .setRemovedDealId(if (removeDeal) todo.dealId else "")
            .build()
            .also { todoUndoReceipts[todoId] = it }
    }

    // ---- 票 #375：收回剛建的商機 ----

    val dealUndoCalls = mutableListOf<String>()
    private val undoneDeals = mutableSetOf<String>()

    override suspend fun undoCreateDeal(dealId: String) {
        dealUndoCalls += dealId
        if (offline) throw ApiException.network(IOException("offline"))
        if (dealId in undoneDeals) return
        val deal = serverDeals[dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
        val used = deal.revision != 1L || dealFacts[dealId].orEmpty().isNotEmpty() || dealTodos[dealId].orEmpty().isNotEmpty() ||
            serverDrafts.values.any { it.dealId == dealId } || deal.notesRevision > 0
        if (used) throw ApiException("conflict", 409, "這個商機已經用過，不能復原")
        serverDeals.remove(dealId)
        undoneDeals += dealId
    }

    // ---- 票 #395：改商機階段 ----

    data class DealStageCall(val dealId: String, val clientMutationId: String, val baseRevision: Long, val stage: DealStage)

    val dealStageCalls = mutableListOf<DealStageCall>()
    /** 雲端還沒部署這一版：沒有這個端點（`ApiClient` 會轉成這個錯誤）。 */
    var dealStageUnsupported = false
    /** 雲端已經改好但回應遺失。 */
    var dropNextDealStageResponse = false
    var dealStageGate: CompletableDeferred<Unit>? = null

    // ------------------------------------------------------------ 預期成交日（票 #412）

    data class ExpectedCloseCall(val dealId: String, val date: String?, val baseRevision: Long)

    /** 「改用」「略過」送出的那幾筆。 */
    data class CloseDecision(val dealId: String, val draftId: String, val adopt: Boolean, val baseRevision: Long)

    val closeDecisions = mutableListOf<CloseDecision>()

    /** date 為 null 的那幾筆是復原。 */
    val expectedCloseCalls = mutableListOf<ExpectedCloseCall>()
    val serverCloses = mutableMapOf<String, ExpectedClose>()
    private val previousCloses = mutableMapOf<String, ExpectedClose>()
    var expectedCloseUnsupported = false

    /** 照雲端：版本對不上不改；每次改動版本加一並留上一版。 */
    fun changedClose(dealId: String, next: ExpectedClose): ExpectedClose {
        val current = serverCloses[dealId] ?: ExpectedClose.getDefaultInstance()
        previousCloses[dealId] = current
        return next.toBuilder().setRevision(current.revision + 1).build().also { serverCloses[dealId] = it }
    }

    private fun closeResult(dealId: String, mutation: MutationRef, applied: Boolean): ExpectedCloseMutationResult {
        val status = if (applied) ReceiptStatus.RECEIPT_STATUS_APPLIED else ReceiptStatus.RECEIPT_STATUS_CONFLICT
        return ExpectedCloseMutationResult.newBuilder()
            .setReceipt(Receipt.newBuilder().setMutation(mutation).setStatus(status))
            .setExpectedClose(serverCloses[dealId] ?: ExpectedClose.getDefaultInstance())
            .build()
    }

    override suspend fun setExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult {
        val body = SetExpectedClose.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        expectedCloseCalls += ExpectedCloseCall(dealId, body.date, body.mutation.baseRevision)
        if (offline) throw ApiException.network(IOException("offline"))
        if (expectedCloseUnsupported) throw ApiException("unsupported_action", 400, "這個版本的雲端還不能改預期成交日")
        val applied = body.mutation.baseRevision == (serverCloses[dealId]?.revision ?: 0L)
        if (applied) {
            val current = serverCloses[dealId] ?: ExpectedClose.getDefaultInstance()
            // 同一天按在 Missy 估的上面＝就用這天：算你定的，依據留著。
            val next = if (body.date == current.date && current.origin == ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY) {
                current.toBuilder()
            } else {
                ExpectedClose.newBuilder().setDate(body.date)
            }
            if (body.date.isNotEmpty()) next.origin = ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN
            changedClose(dealId, next.build())
        }
        return closeResult(dealId, body.mutation, applied)
    }

    override suspend fun undoExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult {
        val body = UndoExpectedClose.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        expectedCloseCalls += ExpectedCloseCall(dealId, null, body.mutation.baseRevision)
        if (offline) throw ApiException.network(IOException("offline"))
        val previous = previousCloses[dealId]
        val applied = previous != null && body.mutation.baseRevision == serverCloses[dealId]?.revision
        if (applied) {
            changedClose(dealId, previous!!)
            previousCloses.remove(dealId)
        }
        return closeResult(dealId, body.mutation, applied)
    }

    override suspend fun decideExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult {
        val body = DecideExpectedCloseSuggestion.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        closeDecisions += CloseDecision(dealId, body.draftId, body.adopt, body.mutation.baseRevision)
        if (offline) throw ApiException.network(IOException("offline"))
        val current = serverCloses[dealId] ?: ExpectedClose.getDefaultInstance()
        val applied = body.mutation.baseRevision == current.revision &&
            current.hasSuggestion() && current.suggestion.basis.draftId == body.draftId
        if (applied) {
            val next = current.toBuilder().clearSuggestion()
            if (body.adopt) next.setDate(current.suggestion.date).setBasis(current.suggestion.basis)
            changedClose(dealId, next.build())
        }
        return closeResult(dealId, body.mutation, applied)
    }

    // ------------------------------------------------------------ 推進清單（票 #413）

    /** 別處勾的那些記在這一天（12 月 14 日）。 */
    private val SEEDED_PROGRESS_MS = 1_797_206_400_000L

    data class ProgressCall(val dealId: String, val itemId: String, val baseRevision: Long)

    val progressCalls = mutableListOf<ProgressCall>()
    /** 「忽略」送出的已完成項目。 */
    val dismissCalls = mutableListOf<List<String>>()
    val serverProgress = mutableMapOf<String, DealProgress>()
    var progressUnsupported = false
    /** 雲端記下了「忽略」，回應沒回到手機。 */
    var loseDismissResponse = false
    private val dismissReceipts = mutableMapOf<String, DealProgressMutationResult>()

    /** 照雲端：每一項自己帶版本，整個商機的版本跟著走。也給「另一台手機先改」用。 */
    fun changeProgress(
        dealId: String,
        itemId: String,
        recordedAtMs: Long = SEEDED_PROGRESS_MS,
        change: (DealProgressEntry.Builder) -> Unit,
    ) {
        val current = serverProgress[dealId] ?: DealProgress.getDefaultInstance()
        val entries = current.entriesList.associateBy { it.itemId }.toMutableMap()
        val before = entries[itemId]
        val next = DealProgressEntry.newBuilder().setItemId(itemId)
        change(next)
        entries[itemId] = next
            .setRevision((before?.revision ?: 0) + 1)
            .setRecordedAt(timestampFromEpochMillis(recordedAtMs))
            .build()
        serverProgress[dealId] = current.toBuilder()
            .setRevision(current.revision + 1)
            .clearEntries()
            .addAllEntries(entries.values)
            .build()
    }

    private fun progressResult(dealId: String, mutation: MutationRef, applied: Boolean): DealProgressMutationResult {
        val status = if (applied) ReceiptStatus.RECEIPT_STATUS_APPLIED else ReceiptStatus.RECEIPT_STATUS_CONFLICT
        return DealProgressMutationResult.newBuilder()
            .setReceipt(Receipt.newBuilder().setMutation(mutation).setStatus(status))
            .setProgress(serverProgress[dealId] ?: DealProgress.getDefaultInstance())
            .build()
    }

    override suspend fun setDealProgress(dealId: String, bodyJson: String): DealProgressMutationResult {
        val body = SetDealProgress.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        progressCalls += ProgressCall(dealId, body.itemId, body.mutation.baseRevision)
        if (offline) throw ApiException.network(IOException("offline"))
        if (progressUnsupported) throw ApiException("unsupported_action", 400, "這個版本的雲端還不能記推進清單")
        val before = serverProgress[dealId]?.entriesList?.firstOrNull { it.itemId == body.itemId }
        val applied = body.mutation.baseRevision == (before?.revision ?: 0L)
        if (applied) {
            // 照雲端：改備註、取消勾選、按復原都留原本的完成日期，只有重新勾才記今天。
            val keepsDate = before != null && body.hasCheck() && (before.done || body.check.restore)
            val recordedAtMs = if (keepsDate) before!!.recordedAt.seconds * 1000 else SEEDED_PROGRESS_MS + 9 * 86_400_000L
            changeProgress(dealId, body.itemId, recordedAtMs) { entry ->
                when (body.changeCase) {
                    SetDealProgress.ChangeCase.CHECK -> entry.setDone(body.check.done).setNote(if (body.check.done) body.check.note else "")
                    SetDealProgress.ChangeCase.TERM -> entry.setValue(body.term)
                    else -> Unit
                }
            }
        }
        return progressResult(dealId, body.mutation, applied)
    }

    /** 照雲端：建議跟著清單一起帶；會後草稿多一項就前進一版。 */
    fun suggestProgress(dealId: String, draftId: String, itemId: String, value: DealTermValue.Builder? = null, quote: String = "") {
        val current = serverProgress[dealId] ?: DealProgress.getDefaultInstance()
        val candidate = DealProgressCandidate.newBuilder()
            .setDraftId(draftId)
            .setItemId(itemId)
            .setQuote(quote)
            .setOccurredAt(timestampFromEpochMillis(SEEDED_PROGRESS_MS))
            .setState(DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING)
        value?.let(candidate::setValue)
        serverProgress[dealId] = current.toBuilder().setRevision(current.revision + 1).addCandidates(candidate).build()
    }

    /** 只認這裡用到的：確認看版本、不採用／留目前只改狀態、復原回待按。 */
    override suspend fun decideDealProgressCandidate(dealId: String, bodyJson: String): DealProgressMutationResult {
        val body = DecideDealProgressCandidate.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        if (offline) throw ApiException.network(IOException("offline"))
        val current = serverProgress.getValue(dealId)
        val candidate = current.candidatesList.first { it.draftId == body.draftId && it.itemId == body.itemId }
        val entry = current.entriesList.firstOrNull { it.itemId == body.itemId }
        val confirm = body.decision == DealProgressDecision.DEAL_PROGRESS_DECISION_CONFIRM
        if (confirm && body.mutation.baseRevision != (entry?.revision ?: 0L)) return progressResult(dealId, body.mutation, false)
        if (confirm) {
            changeProgress(dealId, body.itemId) { next ->
                if (candidate.hasValue()) next.setValue(candidate.value) else next.setDone(true)
            }
        }
        val state = when (body.decision) {
            DealProgressDecision.DEAL_PROGRESS_DECISION_CONFIRM -> DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_CONFIRMED
            DealProgressDecision.DEAL_PROGRESS_DECISION_REJECT -> DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_REJECTED
            DealProgressDecision.DEAL_PROGRESS_DECISION_KEEP -> DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_KEPT
            else -> DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING
        }
        val latest = serverProgress.getValue(dealId)
        serverProgress[dealId] = latest.toBuilder()
            .setRevision(latest.revision + 1)
            .setCandidates(latest.candidatesList.indexOf(candidate), candidate.toBuilder().setState(state))
            .build()
        return progressResult(dealId, body.mutation, true)
    }

    override suspend fun dismissDealStageSuggestion(dealId: String, bodyJson: String): DealProgressMutationResult {
        val body = DismissDealStageSuggestion.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        dismissCalls += body.completedItemIdsList.toList()
        if (offline) throw ApiException.network(IOException("offline"))
        // 照雲端：同一個操作編號回原本那份回執，不再寫。
        dismissReceipts[body.mutation.clientMutationId]?.let { return it }
        val current = serverProgress[dealId] ?: DealProgress.getDefaultInstance()
        serverProgress[dealId] = current.toBuilder()
            .setRevision(current.revision + 1)
            .clearDismissedItemIds()
            .addAllDismissedItemIds(body.completedItemIdsList)
            .build()
        val result = progressResult(dealId, body.mutation, true)
        dismissReceipts[body.mutation.clientMutationId] = result
        if (loseDismissResponse) {
            loseDismissResponse = false
            throw ApiException.network(IOException("回應遺失"))
        }
        return result
    }

    override suspend fun changeDealStage(dealId: String, bodyJson: String): DealMutationResult {
        val body = com.toptomcruise.missy.v2.ChangeDealStage.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        dealStageCalls += DealStageCall(dealId, clientId, body.mutation.baseRevision, body.stage)
        if (offline) throw ApiException.network(IOException("offline"))
        if (dealStageUnsupported) throw ApiException("unsupported_action", 400, "這個版本的雲端還不能改階段")
        dealStageGate?.await()
        val result = dealWriteReceipts[clientId] ?: run {
            val deal = serverDeals[dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
            if (body.mutation.baseRevision != deal.revision) {
                dealWriteResult(clientId, dealId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, deal)
            } else {
                val changed = if (deal.stage == body.stage) deal else changedStage(deal, body.stage)
                serverDeals[dealId] = changed
                for (draft in serverDrafts.values.filter { it.dealId == dealId }) {
                    val actions = draft.autoActionsList.map { action ->
                        if (action.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE) return@map action
                        when (action.state) {
                            DraftAutoState.DRAFT_AUTO_STATE_PENDING -> action.toBuilder().setState(DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED).build()
                            DraftAutoState.DRAFT_AUTO_STATE_APPLIED ->
                                action.toBuilder().setState(
                                    if (action.stage == body.stage.number) DraftAutoState.DRAFT_AUTO_STATE_SUPERSEDED else DraftAutoState.DRAFT_AUTO_STATE_KEPT,
                                ).build()
                            else -> action
                        }
                    }
                    serverDrafts[draft.draftId] = draft.toBuilder().clearAutoActions().addAllAutoActions(actions).build()
                }
                dealWriteResult(clientId, dealId, ReceiptStatus.RECEIPT_STATUS_APPLIED, changed)
            }.also { dealWriteReceipts[clientId] = it }
        }
        if (dropNextDealStageResponse) {
            dropNextDealStageResponse = false
            throw ApiException.network(IOException("lost"))
        }
        return result
    }

    /** 雲端改階段（含另一台手機先改）：版本加一、紀錄加一筆。 */
    fun changedStage(deal: Deal, stage: DealStage, atMs: Long = 1_797_206_400_000L): Deal = deal.toBuilder()
        .setStage(stage)
        .setRevision(deal.revision + 1)
        .addStageHistory(
            com.toptomcruise.missy.v2.DealStageChange.newBuilder()
                .setFromStage(if (deal.stage == DealStage.DEAL_STAGE_UNSPECIFIED) DealStage.DEAL_STAGE_PROSPECT else deal.stage)
                .setToStage(stage)
                .setChangedAt(timestampFromEpochMillis(atMs))
                .setActor(com.toptomcruise.missy.v2.DealStageActor.DEAL_STAGE_ACTOR_HUMAN),
        )
        .build()

    // ---- 票 #396：往來紀錄與品牌備註 ----

    /** 依商機放紀錄；新到舊的排序照雲端。 */
    val serverNotes = mutableMapOf<String, MutableList<com.toptomcruise.missy.v2.DealNote>>()
    /** 票 #433：讀信記下的往來，隨商機快照一起回。 */
    val serverMails = mutableMapOf<String, List<com.toptomcruise.missy.v2.MailRecord>>()
    /** 套用過的更新狀況，隨商機快照一起回。 */
    val appliedUpdates = mutableMapOf<String, MutableList<com.toptomcruise.missy.v2.DealUpdateSuggestion>>()
    /** 四個寫入收到的 client_mutation_id，依送到的順序。 */
    val noteWrites = mutableListOf<String>()
    var notesUnsupported = false
    var dropNextNoteResponse = false
    var noteGate: CompletableDeferred<Unit>? = null
    private val noteReceipts = mutableMapOf<String, com.toptomcruise.missy.v2.DealNoteMutationResult>()
    private var newNoteCounter = 0

    fun note(noteId: String, dealId: String, text: String, occurredOn: String, revision: Long = 1): com.toptomcruise.missy.v2.DealNote =
        com.toptomcruise.missy.v2.DealNote.newBuilder()
            .setNoteId(noteId).setDealId(dealId).setText(text).setOccurredOn(occurredOn).setRevision(revision)
            .setCreatedAt(timestampFromEpochMillis(1_797_206_400_000L))
            .build()

    /** 種一筆雲端上已經有的紀錄（或另一台手機的改動）。 */
    fun putNote(note: com.toptomcruise.missy.v2.DealNote) {
        val list = serverNotes.getOrPut(note.dealId) { mutableListOf() }
        list.removeAll { it.noteId == note.noteId }
        list += note
        touchNotes(note.dealId)
    }

    private fun sortedNotes(dealId: String) = serverNotes[dealId].orEmpty().sortedByDescending { it.occurredOn }

    private fun touchNotes(dealId: String) {
        val deal = serverDeals.getValue(dealId)
        serverDeals[dealId] = deal.toBuilder()
            .setNotesRevision(deal.notesRevision + 1)
            .setLastNoteOn(sortedNotes(dealId).firstOrNull()?.occurredOn.orEmpty())
            .build()
    }

    private fun noteWrite(
        clientId: String,
        entityId: String,
        change: () -> Pair<String, ReceiptStatus>,
    ): com.toptomcruise.missy.v2.DealNoteMutationResult {
        noteWrites += clientId
        if (offline) throw ApiException.network(IOException("offline"))
        if (notesUnsupported) throw ApiException("unsupported_action", 400, "這個版本的雲端還不能記往來")
        val result = noteReceipts[clientId] ?: run {
            val (dealId, status) = change()
            com.toptomcruise.missy.v2.DealNoteMutationResult.newBuilder()
                .setReceipt(buildReceipt(clientId, entityId, status, 1, 1))
                .setDeal(serverDeals.getValue(dealId))
                .addAllNotes(sortedNotes(dealId))
                .build()
                .also { noteReceipts[clientId] = it }
        }
        if (dropNextNoteResponse) {
            dropNextNoteResponse = false
            throw ApiException.network(IOException("lost"))
        }
        return result
    }

    private fun findNote(noteId: String) = serverNotes.values.flatten().firstOrNull { it.noteId == noteId }
        ?: throw ApiException("not_found", 404, "找不到這筆紀錄")

    override suspend fun createDealNote(dealId: String, bodyJson: String): com.toptomcruise.missy.v2.DealNoteMutationResult {
        val body = com.toptomcruise.missy.v2.CreateDealNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        noteGate?.await()
        return noteWrite(body.mutation.clientMutationId, dealId) {
            putNote(note("note_new_${++newNoteCounter}", dealId, body.text, body.occurredOn))
            dealId to ReceiptStatus.RECEIPT_STATUS_APPLIED
        }
    }

    override suspend fun editDealNote(noteId: String, bodyJson: String): com.toptomcruise.missy.v2.DealNoteMutationResult {
        val body = com.toptomcruise.missy.v2.EditDealNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        return noteWrite(body.mutation.clientMutationId, noteId) {
            val current = findNote(noteId)
            if (body.mutation.baseRevision != current.revision) {
                current.dealId to ReceiptStatus.RECEIPT_STATUS_CONFLICT
            } else {
                putNote(current.toBuilder().setText(body.text).setOccurredOn(body.occurredOn).setRevision(current.revision + 1).build())
                current.dealId to ReceiptStatus.RECEIPT_STATUS_APPLIED
            }
        }
    }

    override suspend fun deleteDealNote(noteId: String, bodyJson: String): com.toptomcruise.missy.v2.DealNoteMutationResult {
        val body = com.toptomcruise.missy.v2.DeleteDealNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        return noteWrite(body.mutation.clientMutationId, noteId) {
            val current = findNote(noteId)
            if (body.mutation.baseRevision != current.revision) {
                current.dealId to ReceiptStatus.RECEIPT_STATUS_CONFLICT
            } else {
                serverNotes.getValue(current.dealId).removeAll { it.noteId == noteId }
                touchNotes(current.dealId)
                current.dealId to ReceiptStatus.RECEIPT_STATUS_APPLIED
            }
        }
    }

    var brandNoteUnsupported = false

    /** 另一台手機改了品牌備註。 */
    fun changeBrandNoteExternally(brandId: String, note: String) {
        val brand = brands.getValue(brandId)
        brands[brandId] = brand.toBuilder().setNote(note).setRevision(brand.revision + 1).build()
    }

    override suspend fun setBrandNote(brandId: String, bodyJson: String): com.toptomcruise.missy.v2.BrandMutationResult {
        val body = com.toptomcruise.missy.v2.SetBrandNote.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        if (offline) throw ApiException.network(IOException("offline"))
        if (brandNoteUnsupported) throw ApiException("unsupported_action", 400, "這個版本的雲端還不能寫備註")
        val brand = brands[brandId] ?: throw ApiException("not_found", 404, "找不到這個品牌")
        val applied = body.mutation.baseRevision == brand.revision
        if (applied) changeBrandNoteExternally(brandId, body.note)
        val latest = brands.getValue(brandId)
        return com.toptomcruise.missy.v2.BrandMutationResult.newBuilder()
            .setReceipt(
                buildReceipt(
                    body.mutation.clientMutationId,
                    brandId,
                    if (applied) ReceiptStatus.RECEIPT_STATUS_APPLIED else ReceiptStatus.RECEIPT_STATUS_CONFLICT,
                    latest.revision,
                    latest.revision,
                ),
            )
            .setBrand(latest)
            .build()
    }

    private fun dealWriteResult(clientId: String, entityId: String, status: ReceiptStatus, deal: Deal): DealMutationResult =
        DealMutationResult.newBuilder()
            .setReceipt(buildReceipt(clientId, entityId, status, deal.revision, deal.revision))
            .setDeal(deal)
            .build()

    private fun autoActionsForDeal(dealId: String): List<DraftAutoAction> =
        serverDrafts.values.filter { it.dealId == dealId }.flatMap { it.autoActionsList }

    fun snapshot(dealId: String): DealSnapshot {
        val deal = serverDeals[dealId] ?: error("沒有這個商機 $dealId")
        val draftIds = serverDrafts.values.filter { draft ->
            draft.dealId == dealId && draft.assignmentStatus != DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
        }.map { it.draftId }
        // 同一個 brand_fact_id 只回一份（雲端就是以事實 id 去重）：先案子自己的，再草稿的。
        val facts = LinkedHashMap<String, BrandFact>()
        for (fact in dealFacts[dealId].orEmpty()) facts[fact.brandFactId] = fact
        for (id in draftIds) {
            for (fact in serverDrafts[id]!!.brandFactsList) facts[fact.brandFactId] = fact
        }
        val todos = mutableListOf<TodoCard>()
        todos += dealTodos[dealId].orEmpty()
        for (draft in serverDrafts.values) {
            todos += draft.todosList.filter { todo ->
                val undoneSuggestion = todo.state == TodoState.TODO_STATE_SUGGESTED &&
                    todo.autoState == TodoAutoState.TODO_AUTO_STATE_UNDONE
                !undoneSuggestion && (todo.dealId == dealId ||
                    (todo.dealId.isBlank() && draft.dealId == dealId &&
                        todo.autoState == TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED &&
                        draft.autoAssignmentState == DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED))
            }
        }
        return DealSnapshot.newBuilder()
            .setWorkspaceId(deal.workspaceId)
            .setDeal(deal)
            .addAllFacts(facts.values)
            .addAllTodos(todos)
            .addAllDraftIds(draftIds)
            .addAllMeddic(draftIds.flatMap { meddicOf(serverDrafts[it]!!) })
            .addAllNotes(sortedNotes(dealId))
            .addAllMails(serverMails[dealId].orEmpty())
            .addAllAppliedUpdates(appliedUpdates[dealId].orEmpty())
            .apply { serverCloses[dealId]?.let { expectedClose = it } }
            .apply { serverProgress[dealId]?.let { progress = it } }
            .addAllAutoActions(autoActionsForDeal(dealId))
            .build()
    }

    /** 跟真雲端一樣：依據照原草稿帶回，加上那一場的錄音、時間與待查現在的樣子。 */
    private val pendingAnswerTexts = mutableMapOf<String, String>()

    /** 回答待查照雲端那樣改草稿裡那一題（票 #412：記下是確認還是打字），其他動作照舊。 */
    private fun answerPending(mutation: PendingMutation): Receipt {
        if (offline) throw ApiException.network(IOException("offline"))
        val body = com.toptomcruise.missy.v2.PendingAnswer.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
        val draft = serverDrafts.values.first { draft -> draft.pendingList.any { it.pendingId == body.pendingId } }
        val index = draft.pendingList.indexOfFirst { it.pendingId == body.pendingId }
        val answered = draft.pendingList[index].toBuilder()
            .setStatus(com.toptomcruise.missy.v2.PendingStatus.PENDING_STATUS_ANSWERED)
            .setAnsweredWith(body.kind)
            .setRevision(draft.pendingList[index].revision + 1)
        serverDrafts[draft.draftId] = draft.toBuilder().setPending(index, answered).build()
        pendingAnswerTexts[body.pendingId] = body.text
        return Receipt.newBuilder()
            .setMutation(
                com.toptomcruise.missy.v2.MutationRef.newBuilder()
                    .setClientMutationId(mutation.clientMutationId)
                    .setEntityId(mutation.entityId),
            )
            .setStatus(ReceiptStatus.RECEIPT_STATUS_APPLIED)
            .setRevision(answered.revision)
            .build()
    }

    private fun meddicOf(draft: Draft): List<com.toptomcruise.missy.v2.DealMeddicEvidence> = draft.evidenceList.map { evidence ->
        val entry = com.toptomcruise.missy.v2.DealMeddicEvidence.newBuilder()
            .setEvidence(evidence)
            .setRecordingId(draft.recordingId)
            .setOccurredAt(draft.occurredAt)
        draft.pendingList.firstOrNull { it.pendingId == evidence.pendingId }?.let(entry::setPending)
        entry.answer = pendingAnswerTexts[evidence.pendingId].orEmpty()
        entry.build()
    }

    override suspend fun undoDraftAutoActions(draftId: String, bodyJson: String): UndoDraftAutoActionsResult {
        val body = UndoDraftAutoActions.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        val baseRevision = body.mutation.baseRevision
        undoAutoCalls += UndoAutoCall(draftId, clientId, baseRevision, body.scope, body.todoId, bodyJson, body.itemId)
        if (offline) throw ApiException.network(IOException("offline"))
        undoAutoReceipts[clientId]?.let { cached ->
            if (dropNextUndoAutoResponse) {
                dropNextUndoAutoResponse = false
                throw ApiException.network(IOException("response lost"))
            }
            return cached
        }
        val draft = serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")
        if (baseRevision != draft.revision) {
            val receipt = buildReceipt(clientId, draftId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, draft.revision, baseRevision, "revision")
            val result = UndoDraftAutoActionsResult.newBuilder().setReceipt(receipt).setDraft(draft).setKeptTodoCount(0).build()
            undoAutoReceipts[clientId] = result
            return result
        }
        if (body.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_TODO && draft.todosList.none { it.todoId == body.todoId }) {
            throw ApiException("not_found", 404, "找不到這張待辦")
        }
        var assignment = draft.autoAssignmentState
        var changed = false
        var kept = 0
        var conflict = false
        fun untouched(todo: TodoCard): Boolean =
            when (todo.autoState) {
                TodoAutoState.TODO_AUTO_STATE_ANSWERED -> todo.state == TodoState.TODO_STATE_ADDED && !todo.hasSnoozedUntil()
                TodoAutoState.TODO_AUTO_STATE_APPLIED ->
                    todo.state == TodoState.TODO_STATE_ADDED && todo.revision == 1L && !todo.hasSnoozedUntil()
                else -> false
            }
        val todos = draft.todosList.map { todo ->
            var next = todo
            when (body.scope) {
                DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_TODO -> if (todo.todoId == body.todoId) {
                    when {
                        (todo.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED || todo.autoState == TodoAutoState.TODO_AUTO_STATE_ANSWERED) && untouched(todo) -> {
                            next = todo.toBuilder()
                                .setState(TodoState.TODO_STATE_SUGGESTED)
                                .setAutoState(TodoAutoState.TODO_AUTO_STATE_UNDONE)
                                .apply { if (todo.autoState == TodoAutoState.TODO_AUTO_STATE_ANSWERED) setDealId("").setDealShortName("") }
                                .setRevision(todo.revision + 1).build()
                            changed = true
                        }
                        todo.autoState == TodoAutoState.TODO_AUTO_STATE_UNDONE || todo.autoState == TodoAutoState.TODO_AUTO_STATE_KEPT -> Unit
                        else -> conflict = true
                    }
                }
                DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT -> when {
                    todo.autoState == TodoAutoState.TODO_AUTO_STATE_ANSWERED -> kept += 1
                    todo.dealId.isNotBlank() && draft.dealId.isNotBlank() && todo.dealId != draft.dealId -> Unit
                    todo.autoState == TodoAutoState.TODO_AUTO_STATE_MODIFIED -> {
                        changed = true
                        kept += 1
                        next = todo.toBuilder().setAutoState(TodoAutoState.TODO_AUTO_STATE_KEPT).build()
                    }
                    todo.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED -> {
                        changed = true
                        if (untouched(todo)) {
                            next = todo.toBuilder()
                                .setState(TodoState.TODO_STATE_SUGGESTED)
                                .setAutoState(TodoAutoState.TODO_AUTO_STATE_UNDONE)
                                .setRevision(todo.revision + 1).build()
                        } else {
                            kept += 1
                            next = todo.toBuilder().setAutoState(TodoAutoState.TODO_AUTO_STATE_KEPT).build()
                        }
                    }
                }
                DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL -> when {
                    todo.autoState == TodoAutoState.TODO_AUTO_STATE_ANSWERED -> {
                        changed = true
                        kept += 1
                        next = todo.toBuilder().setAutoState(TodoAutoState.TODO_AUTO_STATE_KEPT).build()
                    }
                    todo.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED || todo.autoState == TodoAutoState.TODO_AUTO_STATE_MODIFIED -> {
                        changed = true
                        if (todo.autoState == TodoAutoState.TODO_AUTO_STATE_APPLIED && untouched(todo)) {
                            next = todo.toBuilder()
                                .setState(TodoState.TODO_STATE_SUGGESTED)
                                .setAutoState(TodoAutoState.TODO_AUTO_STATE_UNDONE)
                                .setRevision(todo.revision + 1).build()
                        } else {
                            kept += 1
                            next = todo.toBuilder().setAutoState(TodoAutoState.TODO_AUTO_STATE_KEPT).build()
                        }
                    }
                }
                else -> Unit
            }
            next
        }
        var actions = draft.autoActionsList.toMutableList()
        var fieldKept = 0
        fun undoFieldAction(action: DraftAutoAction, pendingAllowed: Boolean = false): DraftAutoAction {
            if (action.state == DraftAutoState.DRAFT_AUTO_STATE_UNDONE) return action
            if (action.state == DraftAutoState.DRAFT_AUTO_STATE_PENDING && !pendingAllowed) return action
            if (action.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED || action.state == DraftAutoState.DRAFT_AUTO_STATE_PENDING) {
                changed = true
                val dealId = draft.dealId
                if (action.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS) {
                    val current = serverProgress[dealId] ?: DealProgress.getDefaultInstance()
                    val entries = current.entriesList.filterNot { it.itemId == action.itemId }
                    val candidates = current.candidatesList.map { candidate ->
                        if (candidate.draftId == draftId && candidate.itemId == action.itemId) {
                            candidate.toBuilder()
                                .setState(DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING)
                                .setAutoState(DraftAutoState.DRAFT_AUTO_STATE_UNDONE)
                                .build()
                        } else candidate
                    }
                    serverProgress[dealId] = current.toBuilder()
                        .setRevision(current.revision + 1)
                        .clearEntries().addAllEntries(entries)
                        .clearCandidates().addAllCandidates(candidates)
                        .build()
                } else if (action.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE && action.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) {
                    serverDeals[dealId]?.let { deal ->
                        serverDeals[dealId] = deal.toBuilder().setStage(DealStage.DEAL_STAGE_PROSPECT).setRevision(deal.revision + 1).clearStageHistory().build()
                    }
                } else if (action.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE && action.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) {
                    val current = serverCloses[dealId] ?: ExpectedClose.getDefaultInstance()
                    changedClose(dealId, ExpectedClose.newBuilder().setRevision(current.revision).build())
                }
                return action.toBuilder().setState(DraftAutoState.DRAFT_AUTO_STATE_UNDONE).build()
            }
            if (action.state == DraftAutoState.DRAFT_AUTO_STATE_KEPT) fieldKept += 1
            return action
        }
        when (body.scope) {
            DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT -> when (draft.autoAssignmentState) {
                DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED -> {
                    assignment = DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE
                    changed = true
                    actions = actions.map { undoFieldAction(it) }.toMutableList()
                }
                DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE -> Unit
                else -> conflict = true
            }
            DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL -> {
                if (draft.autoAssignmentState == DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED) {
                    assignment = DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNDONE
                    changed = true
                }
                actions = actions.map { undoFieldAction(it) }.toMutableList()
            }
            DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS -> {
                val target = actions.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS && it.itemId == body.itemId }
                if (target == null) conflict = true
                else if (target.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED || target.state == DraftAutoState.DRAFT_AUTO_STATE_PENDING) {
                    actions = actions.map { if (it == target) undoFieldAction(it) else it }.toMutableList()
                } else if (target.state == DraftAutoState.DRAFT_AUTO_STATE_KEPT) conflict = true
            }
            DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_STAGE -> {
                val target = actions.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_STAGE }
                if (target != null) actions = actions.map { if (it == target) undoFieldAction(it, pendingAllowed = true) else it }.toMutableList()
            }
            DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_EXPECTED_CLOSE -> {
                val target = actions.firstOrNull { it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE }
                if (target == null) conflict = true
                else if (target.state == DraftAutoState.DRAFT_AUTO_STATE_KEPT) conflict = true
                else actions = actions.map { if (it == target) undoFieldAction(it) else it }.toMutableList()
            }
            DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_TODO -> Unit
            else -> throw ApiException("bad_request", 400, "要指定復原哪一項")
        }
        if (conflict) {
            val receipt = buildReceipt(clientId, draftId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, draft.revision, baseRevision, "auto_state")
            val result = UndoDraftAutoActionsResult.newBuilder().setReceipt(receipt).setDraft(draft).setKeptTodoCount(0).build()
            undoAutoReceipts[clientId] = result
            return result
        }
        // 票 #577：模型歸入的既有品牌，沒有要保留的內容就退回未歸；回應仍帶原商機現況。
        val detach = (body.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL ||
            body.scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT) &&
            draft.brandAssignmentStatus == com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED &&
            draft.brandAssignmentSource == com.toptomcruise.missy.v2.DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_MODEL &&
            kept + fieldKept == 0
        if (detach) changed = true
        val nextRevision = if (changed) draft.revision + 1 else draft.revision
        val updated = draft.toBuilder()
            .setAutoAssignmentState(assignment)
            .clearTodos().addAllTodos(if (detach) todos.map { it.toBuilder().setDealId("").setDealShortName("").build() } else todos)
            .clearAutoActions().addAllAutoActions(actions)
            .setRevision(nextRevision)
            .apply {
                if (detach) {
                    setBrandId("brand_unassigned_$draftId").setBrandDisplayName("").clearBrandAssignmentSource()
                    setBrandAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
                    setDealId("").setDealShortName("")
                    setAssignmentStatus(com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED)
                }
            }
            .build()
        serverDrafts[draftId] = updated
        val dealId = draft.dealId
        val receipt = buildReceipt(clientId, draftId, ReceiptStatus.RECEIPT_STATUS_APPLIED, nextRevision, baseRevision)
        val result = UndoDraftAutoActionsResult.newBuilder()
            .setReceipt(receipt)
            .setDraft(updated)
            .setKeptTodoCount(kept)
            .setKeptCount(kept + fieldKept)
            .apply {
                serverDeals[dealId]?.let { setDeal(it) }
                serverProgress[dealId]?.let { setProgress(it) }
                serverCloses[dealId]?.let { setExpectedClose(it) }
                addAllAutoActions(actions)
            }
            .build()
        undoAutoReceipts[clientId] = result
        if (dropNextUndoAutoResponse) {
            dropNextUndoAutoResponse = false
            throw ApiException.network(IOException("response lost"))
        }
        return result
    }

    override suspend fun assignDraftTodoDeal(draftId: String, bodyJson: String): AssignDraftTodoDealResult {
        val body = AssignDraftTodoDeal.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        val baseRevision = body.mutation.baseRevision
        assignTodoDealCalls += AssignTodoDealCall(draftId, clientId, baseRevision, body.todoId, body.dealId, bodyJson)
        if (offline) throw ApiException.network(IOException("offline"))
        assignTodoDealReceipts[clientId]?.let { cached ->
            if (dropNextAssignTodoDealResponse) {
                dropNextAssignTodoDealResponse = false
                throw ApiException.network(IOException("response lost"))
            }
            return cached
        }
        val draft = serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")
        if (baseRevision != draft.revision) {
            val receipt = buildReceipt(clientId, draftId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, draft.revision, baseRevision, "revision")
            val result = AssignDraftTodoDealResult.newBuilder().setReceipt(receipt).setDraft(draft).build()
            assignTodoDealReceipts[clientId] = result
            return result
        }
        val index = draft.todosList.indexOfFirst { it.todoId == body.todoId }
        if (index < 0) throw ApiException("not_found", 404, "找不到這張待辦")
        val deal = serverDeals[body.dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
        if (deal.brandId != draft.brandId) throw ApiException("bad_request", 400, "這個商機不屬於這份草稿的品牌")
        val todo = draft.todosList[index]
        if (todo.state != TodoState.TODO_STATE_SUGGESTED) {
            val receipt = buildReceipt(clientId, draftId, ReceiptStatus.RECEIPT_STATUS_CONFLICT, draft.revision, baseRevision, "state")
            val result = AssignDraftTodoDealResult.newBuilder().setReceipt(receipt).setDraft(draft).build()
            assignTodoDealReceipts[clientId] = result
            return result
        }
        val nextRevision = draft.revision + 1
        val answered = todo.toBuilder()
            .setState(TodoState.TODO_STATE_ADDED)
            .setAutoState(TodoAutoState.TODO_AUTO_STATE_ANSWERED)
            .setDealId(deal.dealId)
            .setDealShortName(deal.shortName)
            .build()
        val updated = draft.toBuilder().setTodos(index, answered).setRevision(nextRevision).build()
        serverDrafts[draftId] = updated
        val receipt = buildReceipt(clientId, draftId, ReceiptStatus.RECEIPT_STATUS_APPLIED, nextRevision, baseRevision)
        val result = AssignDraftTodoDealResult.newBuilder().setReceipt(receipt).setDraft(updated).build()
        assignTodoDealReceipts[clientId] = result
        assignTodoDealGate?.await()
        if (dropNextAssignTodoDealResponse) {
            dropNextAssignTodoDealResponse = false
            throw ApiException.network(IOException("response lost"))
        }
        return result
    }

    override suspend fun getDraft(draftId: String): Draft =
        serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")

    override suspend fun listBrands(): BrandList {
        if (offline) throw ApiException.network(IOException("offline"))
        return BrandList.newBuilder().setWorkspaceId("ws_test").addAllBrands(brands.values).build()
    }

    override suspend fun createBrand(requestId: String, displayName: String): Brand {
        brandCreateCalls += BrandCreateCall(requestId, displayName)
        brandCreateFailures.removeFirstOrNull()?.let { throw it }
        brandCreateRequests[requestId]?.let { return it }
        if (offline) throw ApiException.network(IOException("offline"))
        val created = com.toptomcruise.missy.v2.brand {
            brandId = "brand_created_${++newBrandCounter}"
            this.displayName = displayName.trim()
            revision = 1
            createdAt = timestampFromEpochMillis(1)
            updatedAt = timestampFromEpochMillis(1)
        }
        brandCreateRequests[requestId] = created
        brands[created.brandId] = created
        return created
    }

    val brandCreateFailures = mutableListOf<ApiException>()

    /** 慢網路：連案子清單都還沒回來（剛登入，票 #337）。 */
    var dealListGate: CompletableDeferred<Unit>? = null

    /** 清單讀不到（上游暫時失敗），其他照常。 */
    var dealListFails = false

    override suspend fun listDeals(brandId: String): DealList {
        if (offline) throw ApiException.network(IOException("offline"))
        if (dealListFails) throw ApiException("upstream_unavailable", 503, "暫時連不上")
        dealListGate?.await()
        return DealList.newBuilder()
            .setWorkspaceId("ws_test")
            .setBrandId(brandId)
            .addAllDeals(serverDeals.values.filter { it.brandId == brandId })
            .build()
    }

    override suspend fun workspaceDeals(): WorkspaceDeals {
        if (offline) throw ApiException.network(IOException("offline"))
        val ordered = dealOrder.mapNotNull { serverDeals[it] } +
            serverDeals.values.filter { it.dealId !in dealOrder }
        return WorkspaceDeals.newBuilder()
            .setWorkspaceId("ws_test")
            .addAllDeals(ordered)
            .build()
    }

    /** 慢網路：案子清單早就到了，案子快照（事實與待辦）還卡在路上（票 #335）。 */
    var snapshotGate: CompletableDeferred<Unit>? = null

    /** 快照照當下的雲端算好了，回應卡在路上：比之後的寫入早出發、晚回來（票 #450）。 */
    var snapshotReplyGate: CompletableDeferred<Unit>? = null
    var onSnapshotComputed: (() -> Unit)? = null

    override suspend fun dealSnapshot(dealId: String): DealSnapshot {
        if (offline) throw ApiException.network(IOException("offline"))
        snapshotGate?.await()
        if (dealId !in serverDeals) throw ApiException("not_found", 404, "找不到這個商機")
        val result = snapshot(dealId)
        onSnapshotComputed?.invoke()
        snapshotReplyGate?.await()
        return result
    }

    /** 雲端套用了，但回應在網路途中掉了（歸案那一條）：照樣生效，這一台收不到。 */
    var dropNextAssignResponse = false

    /** 上游暫時失敗（503）：可重試，雲端沒有套用。 */
    var assignUnavailable = false

    override suspend fun assignDraft(draftId: String, bodyJson: String): DealMutationResult {
        val body = AssignDraft.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        val baseRevision = body.mutation.baseRevision
        assignCalls += AssignCall(draftId, clientId, baseRevision, bodyJson)
        if (assignUnavailable) throw ApiException("upstream_unavailable", 503, "忙碌中")
        receipts[clientId]?.let { cached ->
            returnGate?.await()
            return cached
        }
        if (offline) throw ApiException.network(IOException("offline"))
        val draft = serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")
        if (baseRevision != draft.revision) {
            val receipt = buildReceipt(
                clientId = clientId,
                draftId = draftId,
                status = ReceiptStatus.RECEIPT_STATUS_CONFLICT,
                revision = draft.revision,
                baseRevision = baseRevision,
                conflictField = "deal_id",
            )
            val result = DealMutationResult.newBuilder().apply {
                setReceipt(receipt)
                serverDeals[draft.dealId]?.let { setDeal(it) }
            }.build()
            receipts[clientId] = result
            onAssignComputed?.invoke()
            returnGate?.await()
            return result
        }
        val brandId = draft.brandId.ifBlank { throw ApiException("bad_request", 400, "草稿沒有品牌") }
        val targetDeal: Deal = when (body.target) {
            DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL -> {
                val found = serverDeals[body.dealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
                if (found.brandId != brandId) throw ApiException("bad_request", 400, "這個商機不屬於這個品牌")
                found
            }
            DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL -> {
                val name = body.shortName.trim()
                if (name.isEmpty()) throw ApiException("bad_request", 400, "短名稱不可空白")
                if (body.brandId != brandId) throw ApiException("bad_request", 400, "新案必須是這個品牌")
                val id = "deal_new_" + (++newDealCounter)
                Deal.newBuilder()
                    .setWorkspaceId(draft.workspaceId)
                    .setDealId(id)
                    .setBrandId(brandId)
                    .setBrandDisplayName(draft.brandDisplayName)
                    .setShortName(name)
                    .setRevision(1)
                    .setCreatedAt(timestampFromEpochMillis(1))
                    .setUpdatedAt(timestampFromEpochMillis(1))
                    .build()
                    .also {
                        serverDeals[id] = it
                        dealFacts[id] = mutableListOf()
                        dealTodos[id] = mutableListOf()
                    }
            }
            else -> throw ApiException("bad_request", 400, "未知的歸入商機方式")
        }
        val nextRevision = draft.revision + 1
        val wasUnassigned = draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
        val movedTodos = draft.todosList.map { todo ->
            val unresolved = draft.autoAssignmentState == DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED &&
                todo.dealId.isBlank() && todo.state == TodoState.TODO_STATE_SUGGESTED &&
                todo.autoState == TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED
            val ownDeal = todo.dealId.isNotBlank() && draft.dealId.isNotBlank() && todo.dealId != draft.dealId
            val nextDealId = when {
                unresolved -> ""
                ownDeal -> todo.dealId
                else -> targetDeal.dealId
            }
            val nextShortName = when {
                unresolved -> ""
                ownDeal -> serverDeals[todo.dealId]?.shortName ?: todo.dealShortName
                else -> targetDeal.shortName
            }
            todo.toBuilder()
                .setDealId(nextDealId)
                .setDealShortName(nextShortName)
                .apply {
                    if (!unresolved && !ownDeal && wasUnassigned && todo.state == TodoState.TODO_STATE_SUGGESTED && todo.autoState == TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED) {
                        setState(TodoState.TODO_STATE_ADDED).setAutoState(TodoAutoState.TODO_AUTO_STATE_APPLIED)
                    }
                }
                .build()
        }
        serverDrafts[draftId] = draft.toBuilder()
            .setRevision(nextRevision)
            .setDealId(targetDeal.dealId)
            .setAssignmentStatus(DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED)
            .setDealShortName(targetDeal.shortName)
            .apply {
                if (draft.autoAssignmentState == DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED) {
                    setAutoAssignmentState(DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_SUPERSEDED)
                }
            }
            .clearTodos().addAllTodos(movedTodos)
            .build()
        val receipt = buildReceipt(
            clientId = clientId,
            draftId = draftId,
            status = ReceiptStatus.RECEIPT_STATUS_APPLIED,
            revision = nextRevision,
            baseRevision = baseRevision,
        )
        val result = DealMutationResult.newBuilder()
            .setReceipt(receipt)
            .setDeal(targetDeal)
            .build()
        receipts[clientId] = result
        if (clientId !in appliedAssignments) appliedAssignments += clientId
        onAssignComputed?.invoke()
        if (dropNextAssignResponse) {
            dropNextAssignResponse = false
            throw ApiException.network(IOException("response lost"))
        }
        returnGate?.await()
        return result
    }

    /**
     * 跨品牌選案與 4 秒後的復原都走這一條：`restore_deal_id` 是「這次一併歸到的案子」。
     * 案子必須屬於選定的品牌；版號對不上就回 CONFLICT 並帶雲端現況；
     * 同一個 client_mutation_id 重送回同一包（只生效一次）。
     */
    override suspend fun assignDraftBrand(draftId: String, bodyJson: String): BrandAssignmentResult {
        val body = AssignDraftBrand.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        val baseRevision = body.mutation.baseRevision
        brandAssignCalls += BrandAssignCall(draftId, clientId, baseRevision, bodyJson)
        brandAssignFailures.removeFirstOrNull()?.let { failure -> throw failure }
        brandReceipts[clientId]?.let { cached ->
            if (dropNextBrandAssignmentResponse) {
                dropNextBrandAssignmentResponse = false
                throw ApiException.network(IOException("response lost"))
            }
            return cached
        }
        if (offline) throw ApiException.network(IOException("offline"))
        val draft = serverDrafts[draftId] ?: throw ApiException("not_found", 404, "找不到草稿")
        val isNewBrand = body.target == BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_NEW_BRAND
        if (!isNewBrand && body.target != BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND) {
            throw ApiException("bad_request", 400, "未知的改選品牌方式")
        }
        if (isNewBrand && body.restoreDealId.isNotBlank()) {
            throw ApiException("bad_request", 400, "新品牌沒有商機可以還原")
        }
        if (baseRevision != draft.revision) {
            val result = BrandAssignmentResult.newBuilder()
                .setReceipt(
                    buildReceipt(
                        clientId = clientId,
                        draftId = draftId,
                        status = ReceiptStatus.RECEIPT_STATUS_CONFLICT,
                        revision = draft.revision,
                        baseRevision = baseRevision,
                        conflictField = "brand_id",
                    ),
                )
                .setBrand(
                    com.toptomcruise.missy.v2.brand {
                        brandId = draft.brandId
                        displayName = draft.brandDisplayName
                        revision = draft.revision
                        createdAt = timestampFromEpochMillis(1)
                        updatedAt = timestampFromEpochMillis(1)
                    },
                )
                .setPreviousBrandId(draft.brandId)
                .setPreviousDealId(draft.dealId)
                .build()
            brandReceipts[clientId] = result
            return result
        }
        // 照真雲端：「restore_deal_id 空白＝案子退回未歸」，只有帶案子才是已歸到那一案。
        val targetDeal = if (isNewBrand || body.restoreDealId.isBlank()) {
            null
        } else {
            serverDeals[body.restoreDealId] ?: throw ApiException("not_found", 404, "找不到這個商機")
        }
        if (targetDeal != null && targetDeal.brandId != body.brandId) {
            throw ApiException("bad_request", 400, "這個商機不屬於這個品牌")
        }
        val newBrand = if (isNewBrand) {
            val name = normalizedBrandName(body.displayName)
            val brandId = "brand_new_${++newBrandCounter}"
            com.toptomcruise.missy.v2.brand {
                this.brandId = brandId
                displayName = name
                revision = 1
                createdAt = timestampFromEpochMillis(1)
                updatedAt = timestampFromEpochMillis(1)
            }.also { brands[it.brandId] = it }
        } else {
            null
        }
        val targetBrandId = newBrand?.brandId ?: targetDeal?.brandId ?: body.brandId
        val targetBrandName = newBrand?.displayName ?: targetDeal?.brandDisplayName
            ?: serverDeals.values.firstOrNull { it.brandId == targetBrandId }?.brandDisplayName
            ?: brands[targetBrandId]?.displayName
            ?: draft.brandDisplayName
        val previousBrandId = draft.brandId
        val previousDealId = draft.dealId
        val nextRevision = draft.revision + 1
        val assigned = targetDeal != null
        val movedFacts = if (targetBrandId != draft.brandId) {
            draft.brandFactsList.map { it.toBuilder().setBrandId(targetBrandId).build() }
        } else {
            draft.brandFactsList
        }
        val updatedDraft = draft.toBuilder()
            .setBrandId(targetBrandId)
            .setBrandDisplayName(targetBrandName)
            .setBrandAssignmentStatus(
                if (targetBrandId in unlistedBrandIds) {
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
                } else {
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
                },
            )
            .setBrandAssignmentSource(DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN)
            .setDealId(targetDeal?.dealId.orEmpty())
            .setDealShortName(targetDeal?.shortName.orEmpty())
            .setAssignmentStatus(
                if (assigned) {
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
                } else {
                    DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
                },
            )
            .setAssignmentSource(
                if (assigned) {
                    DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN
                } else {
                    DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED
                },
            )
            .setSuggestedDealShortName("")
            .setRevision(nextRevision)
        if (movedFacts !== draft.brandFactsList) {
            updatedDraft.clearBrandFacts().addAllBrandFacts(movedFacts)
        }
        updatedDraft.clearLetters().addAllLetters(draft.lettersList.map(refitLetter))
        serverDrafts[draftId] = updatedDraft.build()
        val result = BrandAssignmentResult.newBuilder()
            .setReceipt(
                buildReceipt(
                    clientId = clientId,
                    draftId = draftId,
                    status = ReceiptStatus.RECEIPT_STATUS_APPLIED,
                    revision = nextRevision,
                    baseRevision = baseRevision,
                ),
            )
            .setBrand(
                newBrand ?: com.toptomcruise.missy.v2.brand {
                    brandId = targetBrandId
                    displayName = targetBrandName
                    revision = 1
                    createdAt = timestampFromEpochMillis(1)
                    updatedAt = timestampFromEpochMillis(1)
                },
            )
            .setPreviousBrandId(previousBrandId)
            .setPreviousDealId(previousDealId)
            .build()
        brandReceipts[clientId] = result
        if (clientId !in appliedBrandAssignments) appliedBrandAssignments += clientId
        brandAssignGate?.await()
        if (dropNextBrandAssignmentResponse) {
            dropNextBrandAssignmentResponse = false
            throw ApiException.network(IOException("response lost"))
        }
        return result
    }

    private fun normalizedBrandName(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) throw ApiException("bad_request", 400, "品牌名稱不可空白")
        if (trimmed.codePointCount(0, trimmed.length) > 40) throw ApiException("bad_request", 400, "品牌名稱最多 40 字")
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) {
            throw ApiException("bad_request", 400, "品牌名稱不可含換行或其他控制字元")
        }
        return trimmed
    }

    // ---------------------------------------------------------------- 案情事實（票 #58）

    data class FactCall(
        val factId: String,
        val clientMutationId: String,
        val baseRevision: Long,
        val bodyJson: String,
    )

    val factCalls = mutableListOf<FactCall>()
    val appliedFacts = mutableListOf<String>()
    /** 接下來這幾次事實動作要先拋的錯（重試、被拒）；用完就回到正常行為。 */
    val factFailures = mutableListOf<ApiException>()
    private val factReceipts = mutableMapOf<String, BrandFactMutationResult>()

    /** 雲端套用了，但回應在網路途中掉了：照樣生效，這一台收不到。 */
    var dropNextFactResponse = false

    /** 種一筆舊資料（沒有 state）：呼叫端自己組，升級時要當已確認。 */
    fun seedLegacyFact(dealId: String, fact: BrandFact) {
        dealFacts.getOrPut(dealId) { mutableListOf() } += fact
    }

    /**
     * `POST /v1/facts/{id}/actions`：以「最後要的狀態」判斷，已經到了就回成功且什麼都不改
     * （版號不動）；真的要改且 base 過時才回 CONFLICT。同一個 client_mutation_id 只生效一次。
     */
    override suspend fun factAction(brandFactId: String, bodyJson: String): BrandFactMutationResult {
        val body = BrandFactAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
        val clientId = body.mutation.clientMutationId
        val baseRevision = body.mutation.baseRevision
        factCalls += FactCall(brandFactId, clientId, baseRevision, bodyJson)
        factFailures.removeFirstOrNull()?.let { failure -> throw failure }
        factReceipts[clientId]?.let { cached ->
            if (dropNextFactResponse) {
                dropNextFactResponse = false
                throw ApiException.network(IOException("response lost"))
            }
            return cached
        }
        if (offline) throw ApiException.network(IOException("offline"))
        val current = lookupFact(brandFactId) ?: throw ApiException("not_found", 404, "找不到這筆事實")
        val state = effectiveState(current)
        val wantsChange = when (body.kind) {
            BrandFactActionKind.BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED -> state != BrandFactState.BRAND_FACT_STATE_CONFIRMED
            BrandFactActionKind.BRAND_FACT_ACTION_KIND_SNOOZE -> state != BrandFactState.BRAND_FACT_STATE_CONFIRMED
            else -> throw ApiException("bad_request", 400, "未知的事實動作")
        }
        if (!wantsChange) return store(clientId, brandFactId, baseRevision, current, changed = false)
        if (baseRevision != current.revision) {
            val conflict = BrandFactMutationResult.newBuilder()
                .setReceipt(
                    buildReceipt(
                        clientId = clientId,
                        draftId = brandFactId,
                        status = ReceiptStatus.RECEIPT_STATUS_CONFLICT,
                        revision = current.revision,
                        baseRevision = baseRevision,
                        conflictField = "revision",
                    ),
                )
                .setFact(current)
                .build()
            factReceipts[clientId] = conflict
            return conflict
        }
        val updated = if (body.kind == BrandFactActionKind.BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED) {
            current.toBuilder()
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .setConfirmedAt(timestampFromEpochMillis(1_767_000_000_000))
                .setRevision(current.revision + 1)
                .clearLaterUntil()
                .build()
        } else {
            current.toBuilder()
                .setLaterUntil(body.laterUntil)
                .setRevision(current.revision + 1)
                .build()
        }
        replaceFact(updated)
        return store(clientId, brandFactId, baseRevision, updated, changed = true)
    }

    private fun store(
        clientId: String,
        factId: String,
        baseRevision: Long,
        fact: BrandFact,
        changed: Boolean,
    ): BrandFactMutationResult {
        val result = BrandFactMutationResult.newBuilder()
            .setReceipt(
                buildReceipt(
                    clientId = clientId,
                    draftId = factId,
                    status = ReceiptStatus.RECEIPT_STATUS_APPLIED,
                    revision = fact.revision,
                    baseRevision = baseRevision,
                ),
            )
            .setFact(fact)
            .build()
        factReceipts[clientId] = result
        if (changed && clientId !in appliedFacts) appliedFacts += clientId
        if (dropNextFactResponse) {
            dropNextFactResponse = false
            throw ApiException.network(IOException("response lost"))
        }
        return result
    }

    private fun effectiveState(fact: BrandFact): BrandFactState =
        if (fact.state == BrandFactState.BRAND_FACT_STATE_UNSPECIFIED) {
            BrandFactState.BRAND_FACT_STATE_CONFIRMED
        } else {
            fact.state
        }

    fun lookupFact(factId: String): BrandFact? {
        dealFacts.values.forEach { list -> list.firstOrNull { it.brandFactId == factId }?.let { return it } }
        serverDrafts.values.forEach { draft -> draft.brandFactsList.firstOrNull { it.brandFactId == factId }?.let { return it } }
        return null
    }

    /** 另一台手機先改了這一筆：伺服器版號前進，內容照傳進來的。 */
    fun advanceFactExternally(fact: BrandFact) {
        replaceFact(fact)
    }

    private fun replaceFact(fact: BrandFact) {
        for (list in dealFacts.values) {
            val index = list.indexOfFirst { it.brandFactId == fact.brandFactId }
            if (index >= 0) list[index] = fact
        }
        for ((draftId, draft) in serverDrafts.entries.toList()) {
            val index = draft.brandFactsList.indexOfFirst { it.brandFactId == fact.brandFactId }
            if (index >= 0) serverDrafts[draftId] = draft.toBuilder().setBrandFacts(index, fact).build()
        }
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
    dealId: String,
    dealShortName: String,
    status: DraftAssignmentStatus,
    suggestedShortName: String = "",
    conclusion: String = "先從兩家旗艦店導入",
    todoList: List<TodoCard> = emptyList(),
    factList: List<BrandFact> = emptyList(),
    revision: Long = 1,
    brandId: String = "",
    brandDisplayName: String = "",
): Draft = draft {
    workspaceId = "ws_test"
    this.draftId = draftId
    recordingId = "rec_$draftId"
    this.revision = revision
    state = com.toptomcruise.missy.v2.DraftState.DRAFT_STATE_READY
    this.brandId = brandId
    this.brandDisplayName = brandDisplayName
    this.dealId = dealId
    this.dealShortName = dealShortName
    assignmentStatus = status
    assignmentSource = if (status == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED) {
        DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_MODEL
    } else {
        DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_UNSPECIFIED
    }
    this.suggestedDealShortName = suggestedShortName
    summary = summary {
        this.conclusion = conclusion
        points.add(
            summaryPoint {
                text = "第一個月看客單決定五店"
            },
        )
    }
    framework = meddicFramework {
        name = "MEDDIC"
    }
    todoList.forEach { todos.add(it) }
    factList.forEach { brandFacts.add(it) }
}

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

/** 商機頁第一次讀取時，進度條以下只畫骨架（票 #413）：要看或要按內容的測試，開頁後先等讀完。 */
internal fun ComposeTestRule.waitForDealLoaded() =
    waitUntil(10_000) { onAllNodes(hasTestTag("deal-data-loading")).fetchSemanticsNodes().isEmpty() }
