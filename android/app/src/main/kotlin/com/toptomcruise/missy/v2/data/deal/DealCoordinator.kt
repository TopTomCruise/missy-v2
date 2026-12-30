package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.AssignDraft
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandAssignmentResult
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactAction
import com.toptomcruise.missy.v2.BrandFactActionKind
import com.toptomcruise.missy.v2.BrandFactMutationResult
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.ChangeDealStage
import com.toptomcruise.missy.v2.CreateDeal
import com.toptomcruise.missy.v2.CreateTodoRequest
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.UndoCreateTodoRequest
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAssignmentTarget
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.RenameDeal
import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.brief.MorningBriefCoordinator
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.draft.draftRefreshKey
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineSendOutcome
import com.toptomcruise.missy.v2.data.draft.OnlineSendResult
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.retryOnlineAction
import com.toptomcruise.missy.v2.data.draft.sendOnlineAction
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.laterUntilOrNull
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.ZoneId
import java.util.UUID

/**
 * 歸案與案子快取的唯一資料入口。契約型別全部用 contract/gen/kotlin 的生成碼
 * （Deal／DealList／DealSnapshot／AssignDraft／DealMutationResult／Draft）。
 *
 * 確認、改選、開新案與復原都走同一個 AssignDraft 佇列列（MutationRoute.DRAFT_ASSIGN）：
 * 先在同一個本機交易寫歸屬、草稿版號與佇列，立刻可看；送出、重試、離線與冪等沿用 MutationSender。
 * 4 秒復原送反向的 AssignDraft（contract/deal.proto），不是把已送出的列從雲端抽掉。
 */
class DealCoordinator(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val scheduleFlush: (Long) -> Unit = {},
    private val ids: ClientIds = ClientIds.Uuid,
    private val onNotice: (String) -> Unit = {},
) {
    /** App 內的到期試送（[com.toptomcruise.missy.v2.data.draft.InAppFlush]）；系統排程 [scheduleFlush] 照舊一起排。 */
    var onScheduled: (Long) -> Unit = {}

    /** 票 #578：換品牌生效了（舊名、新名、要不要學聽錯字）。 */
    var onBrandMoved: (draftId: String, from: String, to: String, learn: Boolean) -> Unit = { _, _, _, _ -> }

    private fun scheduleSend(delayMs: Long) {
        scheduleFlush(delayMs)
        onScheduled(delayMs)
    }

    /** 票 #431／#444：首頁「今天先追」與匯入「近期有機會」。 */
    val brief = MorningBriefCoordinator(vault, api, clock, ids, ::scheduleSend, ::createTodo)
    val opportunities = com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCoordinator(vault, api, clock, ids, ::scheduleSend, ::changeDealStage, ::createTodo)

    // ---------------------------------------------------------------- 品牌頁新增與改名（票 #367）

    /** 只走連網；同一個 [clientMutationId] 重送拿回同一案，不會多建。 */
    /** [reuseUnnamed]＝品牌下有沒人動過名字的「未命名商機」就改它的名字，不另開（票 #375）。 */
    suspend fun createDeal(
        workspaceId: String,
        brandId: String,
        name: String,
        clientMutationId: String,
        reuseUnnamed: Boolean = false,
    ): DealWriteResult {
        val body = CreateDeal.newBuilder()
            .setMutation(dealMutation(workspaceId, clientMutationId, brandId, 0))
            .setBrandId(brandId)
            .setShortName(name)
            .setReuseUnnamed(reuseUnnamed)
            .build()
        return writeDeal(workspaceId, DealWriteResult.CREATE_FAILED) { api.createDeal(brandId, ProtoJson.write(body)) }
    }

    /**
     * 票 #443：匯入名單開的商機，檔案寫了哪一階就從那一階開始（null＝沒寫，雲端記潛在）。
     * 雲端沒收下就丟例外；同一個 [clientMutationId] 重送拿回同一案。
     */
    suspend fun createImportedDeal(
        workspaceId: String,
        brandId: String,
        name: String,
        stage: DealPhase?,
        clientMutationId: String,
        imported: Boolean = true,
    ): Deal {
        val body = CreateDeal.newBuilder()
            .setMutation(dealMutation(workspaceId, clientMutationId, brandId, 0))
            .setBrandId(brandId)
            .setShortName(name)
            .setImported(imported)
        stage?.let { body.setStage(it.toProto()) }
        val result = api.createDeal(brandId, ProtoJson.write(body.build()))
        if (result.receipt.status != ReceiptStatus.RECEIPT_STATUS_APPLIED || result.deal.dealId.isBlank()) {
            throw ApiException("upstream_unavailable", 502, "雲端沒有收下這個商機")
        }
        val deal = result.deal.toBuilder().setWorkspaceId(result.deal.workspaceId.ifBlank { workspaceId }).build()
        vault.transaction {
            vault.saveDeal(deal)
            if (vault.dealSnapshot(deal.dealId) == null) {
                vault.saveDealSnapshot(DealSnapshot.newBuilder().setWorkspaceId(deal.workspaceId).setDeal(deal).build())
            }
        }
        return deal
    }

    /** 版本對不上時雲端不改，回它現在的樣子。 */
    suspend fun renameDeal(
        workspaceId: String,
        dealId: String,
        name: String,
        baseRevision: Long,
        clientMutationId: String,
    ): DealWriteResult {
        val body = RenameDeal.newBuilder()
            .setMutation(dealMutation(workspaceId, clientMutationId, dealId, baseRevision))
            .setShortName(name)
            .build()
        return writeDeal(workspaceId, DealWriteResult.RENAME_FAILED) { api.renameDeal(dealId, ProtoJson.write(body)) }
    }

    /** 只改階段（票 #395）；版本對不上時雲端不改，回它現在的樣子。 */
    suspend fun changeDealStage(
        workspaceId: String,
        dealId: String,
        stage: DealPhase,
        baseRevision: Long,
        clientMutationId: String,
    ): DealWriteResult {
        val body = ChangeDealStage.newBuilder()
            .setMutation(dealMutation(workspaceId, clientMutationId, dealId, baseRevision))
            .setStage(stage.toProto())
            .build()
        // 雲端還沒部署這一版時照它的話說，不寫成「再試一次」。
        var unsupported: String? = null
        val result = writeDeal(workspaceId, DealWriteResult.STAGE_FAILED) {
            try {
                api.changeDealStage(dealId, ProtoJson.write(body))
            } catch (failure: ApiException) {
                if (failure.code == "unsupported_action") unsupported = failure.message
                throw failure
            }
        }
        return unsupported?.let { DealWriteResult.Failed(it) } ?: result
    }

    fun expectedCloseWrites(workspaceId: String) = ExpectedCloseWrites(vault, api, workspaceId)

    fun progressWrites(workspaceId: String) = DealProgressWrites(vault, api, workspaceId)

    /** 收回剛建立的商機（票 #375）；雲端說用過了會丟 409，本機一筆都不動。 */
    suspend fun undoCreateDeal(dealId: String) {
        api.undoCreateDeal(dealId)
        vault.transaction {
            vault.deleteDeal(dealId)
            vault.deleteDealSnapshot(dealId)
            opportunities.forgetDeal(dealId)
        }
    }

    /**
     * 票 #375：在商機上加一件沒有草稿的待辦。寫進商機快照，首頁、單件頁與商機頁讀的是同一份。
     * 雲端沒收下就丟例外，本機一筆都不寫。
     */
    suspend fun createTodo(
        workspaceId: String,
        dealId: String,
        text: String,
        dueDate: String,
        clientMutationId: String,
        imported: Boolean = false,
    ): TodoCard {
        val body = CreateTodoRequest.newBuilder()
            .setMutation(dealMutation(workspaceId, clientMutationId, dealId, 0))
            .setText(text)
            .setDueDate(dueDate)
            .setImported(imported)
            .build()
        val result = api.createTodo(dealId, ProtoJson.write(body))
        val todo = result.todo
        if (result.receipt.status != ReceiptStatus.RECEIPT_STATUS_APPLIED || todo.todoId.isBlank()) {
            throw ApiException("upstream_unavailable", 502, "雲端沒有收下這件待辦")
        }
        vault.transaction {
            // 改的是原始那一列：讀出來的快照濾掉了私人通話，存回去 4 秒復原就找不回來。
            val row = vault.dealSnapshotRow(dealId)
            val snapshot = row?.let { DealSnapshot.newBuilder().also { into -> ProtoJson.parseInto(it.payload_json, into) }.build() }
                ?: vault.deal(dealId)?.let { DealSnapshot.newBuilder().setWorkspaceId(it.workspaceId).setDeal(it).build() }
            when {
                snapshot == null -> vault.saveTodo(todo)
                // 重送拿到同一張回執時，快照裡那一筆可能已經比較新。
                snapshot.todosList.none { it.todoId == todo.todoId } ->
                    vault.saveDealSnapshot(snapshot.toBuilder().addTodos(todo).build(), row?.fetched_at ?: clock.nowMs())
            }
        }
        return todo
    }

    /** 收回剛加的待辦；雲端說動過了會丟 409。[removeDeal]＝順手開的商機沒人動過就一起收掉。 */
    suspend fun undoCreateTodo(todoId: String, removeDeal: Boolean) {
        val body = UndoCreateTodoRequest.newBuilder().setRemoveDeal(removeDeal).build()
        val result = api.undoCreateTodo(todoId, ProtoJson.write(body))
        vault.transaction {
            vault.saveTodo(result.todo)
            vault.saveSnapshotTodo(result.todo)
            if (result.removedDealId.isNotBlank()) {
                vault.deleteDeal(result.removedDealId)
                vault.deleteDealSnapshot(result.removedDealId)
            }
        }
    }

    private fun dealMutation(workspaceId: String, clientMutationId: String, entityId: String, baseRevision: Long): MutationRef =
        MutationRef.newBuilder()
            .setWorkspaceId(workspaceId)
            .setClientMutationId(clientMutationId)
            .setEntityId(entityId)
            .setBaseRevision(baseRevision)
            .build()

    private suspend fun writeDeal(workspaceId: String, failed: String, send: suspend () -> DealMutationResult): DealWriteResult {
        val result = try {
            send()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return DealWriteResult.Failed(failed)
        }
        val status = result.receipt.status
        val applied = status == ReceiptStatus.RECEIPT_STATUS_APPLIED
        if (result.deal.dealId.isBlank() || !applied && status != ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            return DealWriteResult.Failed(failed)
        }
        val deal = result.deal.toBuilder().setWorkspaceId(result.deal.workspaceId.ifBlank { workspaceId }).build()
        vault.transaction {
            vault.saveDeal(deal)
            // 剛建好的商機沒有事實與待辦：存一份空快照，商機頁才不會一直寫「還沒讀到」。
            if (deal.revision == 1L && vault.dealSnapshot(deal.dealId) == null) {
                vault.saveDealSnapshot(DealSnapshot.newBuilder().setWorkspaceId(deal.workspaceId).setDeal(deal).build())
            }
        }
        return if (applied) DealWriteResult.Saved(deal) else DealWriteResult.Conflict(deal)
    }

    // ---------------------------------------------------------------- 更新狀況（票 #224）

    private val updates = DealUpdates(vault, api, clock, ids, ::bumpUpdates, ::scheduleSend, onNotice)
    private val _updateRevision = MutableStateFlow(0L)

    /** 更新狀況的記憶體狀態（建議、送出中、套用）變了要讓案子頁重畫。 */
    val updateRevision: StateFlow<Long> = _updateRevision.asStateFlow()

    private fun bumpUpdates() {
        _updateRevision.update { it + 1 }
    }

    fun dealUpdateSuggestions(dealId: String): List<DealUpdateSuggestion> = updates.suggestions(dealId)

    fun visibleDealUpdateSuggestions(dealId: String): List<DealUpdateSuggestion> = updates.visibleSuggestions(dealId)

    suspend fun refreshDealUpdates(dealId: String): Boolean = updates.refresh(dealId)

    suspend fun submitDealUpdate(dealId: String, text: String, requestId: String): DealUpdateSubmitResult =
        updates.submit(dealId, text, requestId)

    fun dealUpdateOverlay(dealId: String): DealUpdateOverlay = updates.overlay(dealId)

    fun startOnlineStatusApply(suggestionId: String, onlineNow: Boolean, progressIndexes: List<Int> = emptyList()): String? =
        updates.startApply(suggestionId, onlineNow, progressIndexes)

    fun statusApplyActive(suggestionId: String): Boolean = updates.applyActive(suggestionId)

    fun hasActiveStatusApply(dealId: String): Boolean = updates.hasActiveApply(dealId)

    fun statusApplySync(suggestionId: String): MutationSyncUi? = updates.applySync(suggestionId)

    fun undoOnlineStatusApply(clientMutationId: String): StatusApplyUndo? = updates.undoApply(clientMutationId)

    fun discardOnlineStatusApply(clientMutationId: String): Boolean = updates.discardApply(clientMutationId)

    fun hasStatusApply(clientMutationId: String): Boolean = updates.hasApply(clientMutationId)

    suspend fun retryOnlineStatusApply(clientMutationId: String): StatusApplyRetry = updates.retryApply(clientMutationId)

    suspend fun flushOnlineStatusApplies(): StatusApplyFlush = updates.flushApplies()

    fun finishStatusStamp(todoId: String): Boolean = updates.consumeStamp(todoId)

    fun statusUpdateSkipped(dealId: String): List<DealUpdateSkippedItem> = updates.skipped(dealId)

    // ---------------------------------------------------------------- 歸案（連網送出，票 #111）

    /** 一份草稿同時只有一筆在路上的歸案；4 秒復原窗與送出都在共用引擎（票 #113）。 */
    private val assignments = OnlineActionEngine<OnlineDealAssignment>(
        clock = clock,
        schedule = ::scheduleSend,
        onChanged = ::bumpAssignments,
    )
    private val _assignmentRevision = MutableStateFlow(0L)

    /** 畫面的失效訊號：歸案開始、送出中、成功或被拒都要重畫。 */
    val assignmentRevision: StateFlow<Long> = _assignmentRevision.asStateFlow()

    private fun bumpAssignments() {
        _assignmentRevision.bumpRevision()
    }

    /** 這一場現在等復原、送出中或等重試的歸案；沒有就是 null。 */
    fun onlineAssignment(draftId: String): OnlineDealAssignment? = assignments.current(draftId)

    fun onlineAssignmentById(clientMutationId: String): OnlineDealAssignment? = assignments.byId(clientMutationId)

    /** 這一筆歸案還在等重試（畫面上亮著「重試」）。跟資料層「再送一次收不收」共用同一個答案。 */
    fun isAssignmentRetry(clientMutationId: String): Boolean =
        onlineAssignmentById(clientMutationId)?.phase == OnlineActionPhase.FAILED

    /** 還沒有結果的歸案（送出中或等復原）。 */
    fun hasAssignmentInFlight(draftId: String): Boolean = assignments.inFlight(draftId).isNotEmpty()

    /** 失敗等重試、而且不是要回去對雲端內容的那一種。 */
    fun hasAssignmentWaitingRetry(draftId: String): Boolean = assignments.heldByRefresh(draftId).isNotEmpty()

    /** 這一刻到期、還沒送的歸案（送出前先留補拉記號用）。 */
    fun dueAssignmentDraftIds(): List<String> = assignments.due(clock.nowMs()).map { it.draftId }.distinct()

    /**
     * 這張歸案卡現在能按哪些動作。畫面所有入口與 [startOnlineAssignment] 都只問這一個答案。
     * 沒網路、還有升級前的舊列要送、或已有一筆在路上（含等重試）就全部不亮。
     */
    fun assignmentAvailability(draftId: String, onlineNow: Boolean): DealAssignmentAvailability =
        assignmentPlan(draftId, onlineNow)?.availability ?: DealAssignmentAvailability.None

    /**
     * 按下確認、改選或開新案。收不收完全由 [assignmentAvailability] 決定，
     * 這裡只負責在通過之後記在記憶體並排 4 秒後的送出。
     */
    fun startOnlineAssignment(
        draftId: String,
        kind: DealAssignKind,
        dealId: String = "",
        shortName: String = "",
        onlineNow: Boolean,
    ): String? {
        val action = vault.transactionResult {
            assignments.locked {
                val plan = assignmentPlan(draftId, onlineNow) ?: return@locked null
                if (!plan.availability.allows(kind, shortName)) return@locked null
                val draft = plan.draft
                val normalized = DealShortNameRules.normalized(shortName)
                val target: Pair<String, String> = when (kind) {
                    DealAssignKind.CONFIRM -> {
                        if (draft.dealId.isBlank()) return@locked null
                        draft.dealId to draft.dealShortName
                    }
                    DealAssignKind.PICK -> {
                        if (dealId.isBlank() || dealId.startsWith("local_")) return@locked null
                        val row = vault.dealRow(dealId) ?: return@locked null
                        if (row.pending == 1L) return@locked null
                        val deal = vault.deal(dealId) ?: return@locked null
                        if (draft.brandId.isNotBlank() && deal.brandId.isNotBlank() && deal.brandId != draft.brandId) {
                            return@locked null
                        }
                        deal.dealId to deal.shortName
                    }
                    DealAssignKind.NEW -> {
                        if (draft.brandId.isBlank()) return@locked null
                        "" to normalized
                    }
                }
                val started = OnlineDealAssignment(
                    clientMutationId = ids.nextClientMutationId(),
                    draftId = draftId,
                    workspaceId = draft.workspaceId.ifBlank { vault.draftRow(draftId)?.workspace_id.orEmpty() },
                    kind = kind,
                    targetDealId = target.first,
                    targetShortName = target.second,
                    brandId = draft.brandId,
                    brandDisplayName = draft.brandDisplayName,
                    previousDealId = draft.dealId,
                    previousDealShortName = draft.dealShortName,
                    previousStatus = draft.assignmentStatus,
                    phase = OnlineActionPhase.WAITING_UNDO,
                    notBefore = clock.nowMs() + UndoWindow.WINDOW_MS,
                )
                assignments.start(started)
                synchronized(crossLock) { failedNewBrands.remove(draftId) }
                // 這一刻輸入框裡的那一版名字記在這一筆名下：之後只有它送出成功才清得掉，
                // 送出途中新打的字是下一筆（與信稿 clearLetterDraftFor 同一套 owner key 形狀）。
                claimDealNewName(started)
                started
            }
        } ?: return null
        return action.clientMutationId
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送；已經開始送或已有結果就回 false。 */
    fun undoOnlineAssignment(clientMutationId: String): Boolean {
        val undone = assignments.undo(clientMutationId)
        if (undone != null) releaseDealNewNameClaim(undone)
        return undone != null
    }

    /**
     * 放棄一筆被拒的歸案（畫面按叉）：這一筆不要再送，本機資料本來就沒被改過。
     * 只有「失敗、畫面亮著」的這一筆能放棄；送出中的要等回執。
     */
    fun dismissOnlineAssignment(clientMutationId: String): OnlineDealAssignment? =
        assignments.discard(clientMutationId)?.also { releaseDealNewNameClaim(it) }

    /** 同一次讀取同時回答「能不能做」與「要用哪一份草稿送」；畫面與 start 共用這一份。 */
    private data class AssignmentPlan(
        val draft: Draft,
        val availability: DealAssignmentAvailability,
    )

    private fun assignmentPlan(draftId: String, onlineNow: Boolean): AssignmentPlan? {
        if (!onlineNow) return null
        // 升級前留在佇列的舊列照原順序送完，不從新的路插隊；送錯順序會讓這一場卡在舊歸案。
        if (vault.legacyWritesForSyncEntity(draftId).any {
                it.route == MutationRoute.DRAFT_ASSIGN && it.status == LegacyWriteStatus.PENDING
            }
        ) {
            return null
        }
        // 一份草稿同時只跑一筆（含等重試）：先處理那一筆，才不會兩筆互蓋。
        if (assignments.current(draftId) != null) return null
        // 跨品牌選案在路上或等重試時也不能同時歸案：兩條都會改同一份草稿的歸屬。
        val cross = synchronized(crossLock) { crossActions.values.firstOrNull { it.draftId == draftId } }
        if (cross != null && cross.phase != CrossBrandPhase.APPLIED) return null
        val draft = runCatching { vault.draft(draftId) }.getOrNull() ?: return null
        return AssignmentPlan(
            draft = draft,
            availability = DealAssignmentAvailability(
                // 確認只給系統先猜、而且猜得到案子的那一張卡。
                confirm = draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED && draft.dealId.isNotBlank() && draft.autoAssignmentState != com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED,
                pick = true,
                // 開新案要有品牌：新案一定掛在這個品牌底下。
                create = draft.brandId.isNotBlank(),
            ),
        )
    }

    /**
     * 把 4 秒窗已經過了的歸案送出去。每一輪只送當下到期的那幾筆；
     * 回傳還要等多久與成功／被拒的清單，呼叫端拿去補拉。
     */
    suspend fun flushOnlineAssignments(): OnlineAssignmentFlush {
        val due = assignments.due(clock.nowMs()).map { it.clientMutationId }
        val applied = mutableListOf<OnlineDealAssignment>()
        val rejected = mutableListOf<OnlineDealAssignment>()
        val refreshDraftIds = linkedSetOf<String>()
        for (clientMutationId in due) {
            val action = assignments.byId(clientMutationId) ?: continue
            // 等復原或等雲端說「還在處理」的時間到了，都可以送。
            if (action.phase != OnlineActionPhase.WAITING_UNDO && action.phase != OnlineActionPhase.WAITING_RETRY) continue
            if (!assignments.beginSend(clientMutationId)) continue
            when (sendAssignment(action).outcome) {
                OnlineSendOutcome.APPLIED -> {
                    applied += action
                    refreshDraftIds += action.draftId
                }
                // 同一個 id 重試仍被拒：到此為止，卡片回到雲端內容（補拉記號留著）。
                OnlineSendOutcome.FINALIZED -> refreshDraftIds += action.draftId
                // 雲端說這一筆還在處理：不是被拒絕，下一個時間點已經排好了，這一輪不再動它。
                OnlineSendOutcome.RETRY_LATER -> Unit
                OnlineSendOutcome.FAILED -> {
                    val failed = assignments.byId(clientMutationId)
                        ?.takeIf { it.phase == OnlineActionPhase.FAILED }
                    if (failed != null) {
                        rejected += failed
                        // 另一台先改了：以雲端為準，並像舊佇列那條路一樣告訴業務（不是安靜換一張卡）。
                        if (failed.rejection == MutationRejection.VERSION_CONFLICT) {
                            applyAssignmentConflict(failed.draftId)
                        }
                        if (failed.needsRefresh) refreshDraftIds += failed.draftId
                    }
                }
            }
        }
        return OnlineAssignmentFlush(assignments.earliestDueInMs(), applied, rejected, refreshDraftIds)
    }

    /**
     * 使用者按重試：同一個 client_mutation_id 再送一次（雲端已有冪等，回應遺失也不會生效兩次）。
     * 明確拒絕（4xx）不換 id：同一個 id 只會拿回同一張拒絕，這次動作就到這裡。
     */
    suspend fun retryOnlineAssignment(clientMutationId: String): DealAssignmentRetry {
        val action = onlineAssignmentById(clientMutationId)
            ?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return DealAssignmentRetry.GONE
        // 補拉與記號由資料入口（MissyRepository）負責：這裡只管送出與收尾。
        val sent = retryOnlineAction(
            online = assignments,
            clientMutationId = clientMutationId,
            markRefreshNeeded = {},
            refreshIfMarkedAndIdle = {},
            mustRestart = { false },
            resendSameId = { current -> sendAssignment(current) },
            restart = { false },
        )
        if (sent) return DealAssignmentRetry.APPLIED
        val left = onlineAssignmentById(clientMutationId)
        return if (left == null || left.needsRefresh) DealAssignmentRetry.REJECTED else DealAssignmentRetry.STILL_FAILED
    }

    /**
     * 送出一次；成功才把回執寫回本機草稿與案子，失敗只回原狀、留重試（本機資料從頭到尾沒被改過）。
     * base 用這一刻的已確認版號：這一份草稿上別的連網動作剛好先落地時，不會拿舊版硬撞。
     */
    private suspend fun sendAssignment(action: OnlineDealAssignment): OnlineSendResult {
        val draft = runCatching { vault.draft(action.draftId) }.getOrNull()
            ?: run {
                assignments.forget(action)
                return OnlineSendResult(OnlineSendOutcome.FAILED)
            }
        val isNew = action.kind == DealAssignKind.NEW
        val body = AssignDraft.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(draft.workspaceId.ifBlank { action.workspaceId })
                    .setClientMutationId(action.clientMutationId)
                    .setEntityId(action.draftId)
                    .setBaseRevision(draft.revision)
                    .build(),
            )
            .setTarget(
                if (isNew) {
                    DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL
                } else {
                    DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL
                },
            )
            .setDealId(if (isNew) "" else action.targetDealId)
            .setBrandId(if (isNew) draft.brandId.ifBlank { action.brandId } else "")
            .setShortName(if (isNew) action.targetShortName else "")
            .build()
        var dealResult: DealMutationResult? = null
        val sent = sendOnlineAction(action, assignments) {
            api.assignDraft(action.draftId, ProtoJson.write(body)).also { dealResult = it }.receipt
        }
        if (sent.outcome != OnlineSendOutcome.APPLIED) return sent
        val result = dealResult
        if (result == null) {
            // 雲端說收下卻沒有回執：當成斷線，回原狀等重試（同一個 id 重送只會有一筆）。
            assignments.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        }
        applyAssignmentReceipt(action, result)
        assignments.forget(action)
        return sent
    }

    /** 回執寫回本機：案子快取、草稿歸屬與版號、「原本猜的案子」一起在同一個交易換掉。 */
    private fun applyAssignmentReceipt(action: OnlineDealAssignment, result: DealMutationResult) {
        val returned = if (result.hasDeal()) result.deal else null
        val receipt = result.receipt
        synchronized(crossLock) { failedNewBrands.remove(action.draftId) }
        vault.transaction {
            val draft = runCatching { vault.draft(action.draftId) }.getOrNull() ?: return@transaction
            if (returned != null) {
                val saved = if (returned.workspaceId.isBlank()) {
                    returned.toBuilder().setWorkspaceId(draft.workspaceId).build()
                } else {
                    returned
                }
                vault.saveDeal(saved, pending = false)
            }
            val dealId = returned?.dealId ?: action.targetDealId
            val shortName = returned?.shortName ?: action.targetShortName
            val brandId = returned?.brandId?.takeIf { it.isNotBlank() } ?: draft.brandId
            val brandDisplayName = returned?.brandDisplayName?.takeIf { it.isNotBlank() } ?: draft.brandDisplayName
            // 比本機還舊的回執（另一筆先落地）不能把較新的歸案寫回去。
            if (receipt.revision >= draft.revision) {
                vault.updateDraftDeal(
                    draftId = action.draftId,
                    dealId = dealId,
                    dealShortName = shortName,
                    assignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                    assignmentSource = draft.assignmentSource,
                    revision = receipt.revision,
                    suggestedShortName = "",
                    brandId = brandId.takeIf { it.isNotBlank() },
                    brandDisplayName = brandDisplayName.takeIf { it.isNotBlank() },
                )
            }
            // 換了案子才留「原本猜的案子」；確認同一案不另外記一筆。
            if (dealId.isNotBlank() && dealId != action.previousDealId) {
                vault.setSetting(
                    "deal_last:${action.draftId}",
                    DealLastEvent(
                        clientMutationId = action.clientMutationId,
                        fromDealId = action.previousDealId,
                        fromShortName = action.previousDealShortName,
                        fromStatus = action.previousStatus,
                        toDealId = dealId,
                        toShortName = shortName,
                        createdAtMs = clock.nowMs(),
                        draftId = action.draftId,
                    ).toJson(),
                )
            }
            // 打的名字已經用在雲端那一案：只清「這一筆擁有的那一版」。
            // 送出途中使用者又打了別的名字，名分已經收回，回執不可以把它清掉。
            clearDealNewNameFor(action)
        }
    }

    /** 開新案打到一半的字：只存在本機，斷網或 App 被殺再開都還在。 */
    fun newDealName(draftId: String): String = vault.setting(dealNewNameKey(draftId)).orEmpty()

    fun rememberNewDealName(draftId: String, name: String) {
        vault.transaction {
            if (name.isBlank()) {
                vault.clearSetting(dealNewNameKey(draftId))
                vault.clearSetting(dealNewNameOwnerKey(draftId))
            } else {
                vault.setSetting(dealNewNameKey(draftId), name)
                // 新打的字不屬於任何已經在路上的那一筆：那一筆成功或放棄時都不能把它清掉。
                vault.clearSetting(dealNewNameOwnerKey(draftId))
            }
        }
    }

    /** 按下開新案的那一刻，把輸入框那一版記在這一筆名下（內容要對得上才記）。 */
    private fun claimDealNewName(action: OnlineDealAssignment) {
        if (action.kind != DealAssignKind.NEW) return
        val current = vault.setting(dealNewNameKey(action.draftId)) ?: return
        if (DealShortNameRules.normalized(current) != action.targetShortName) return
        vault.setSetting(dealNewNameOwnerKey(action.draftId), action.clientMutationId)
    }

    /** 雲端收下：只清這一筆擁有的那一版，之後新打的字留著。 */
    private fun clearDealNewNameFor(action: OnlineDealAssignment) {
        if (action.kind != DealAssignKind.NEW) return
        if (vault.setting(dealNewNameOwnerKey(action.draftId)) != action.clientMutationId) return
        vault.clearSetting(dealNewNameKey(action.draftId))
        vault.clearSetting(dealNewNameOwnerKey(action.draftId))
    }

    /** 復原或放棄：字還在使用者手上，只把名分收回來，內容不動（下一次送出可以再認領）。 */
    private fun releaseDealNewNameClaim(action: OnlineDealAssignment) {
        if (action.kind != DealAssignKind.NEW) return
        if (vault.setting(dealNewNameOwnerKey(action.draftId)) != action.clientMutationId) return
        vault.clearSetting(dealNewNameOwnerKey(action.draftId))
    }

    private fun dealNewNameOwnerKey(draftId: String) = "deal_new_name_owner:$draftId"

    // ---------------------------------------------------------------- 跨品牌選案（連網送出）

    private val crossLock = Any()
    /** 一份草稿同時只有一筆跨品牌選案（含送出後還留著的那一筆，4 秒後才按復原要用）。 */
    private val crossActions = CallBrandFailedStore.load(vault)
    /** 本次新增品牌失敗時留下的名字與原因：只存在記憶體，換帳號跟著 Coordinator 消失。 */
    private data class FailedNewBrand(val name: String, val error: String)
    private val failedNewBrands = LinkedHashMap<String, FailedNewBrand>()

    fun clearFailedNewBrands() {
        val changed = synchronized(crossLock) {
            if (failedNewBrands.isEmpty()) {
                false
            } else {
                failedNewBrands.clear()
                true
            }
        }
        if (changed) bumpCross()
    }

    private val _crossRevision = MutableStateFlow(0L)

    /** 畫面的失效訊號：跨品牌選案開始、送出中、成功或被拒都要重畫。 */
    val crossRevision: StateFlow<Long> = _crossRevision.asStateFlow()

    private fun bumpCross() {
        _crossRevision.bumpRevision()
    }

    /**
     * 這一場現在的跨品牌選案（含送出後等復原的那一筆）；沒有就是 null。
     * 本機已確認版號比選案當時新（使用者或別台之後改過歸案／內容）就再也送不過：
     * 順手把那一筆收掉，畫面才不會亮著一按就沒反應，也蓋不掉較新的改動。
     */
    fun crossBrandActionById(clientMutationId: String): CrossBrandAssignment? =
        synchronized(crossLock) { crossActions[clientMutationId] }

    fun crossBrandAction(draftId: String): CrossBrandAssignment? {
        val revision = runCatching { vault.draft(draftId)?.revision }.getOrNull()
        val (result, prunedDraftId) = synchronized(crossLock) {
            val current = crossActions.values.firstOrNull { it.draftId == draftId } ?: return null
            // 送出中的交給回執決定（砍掉會讓已經套用的結果寫不回來）。
            val prunable = current.phase == CrossBrandPhase.WAITING_UNDO || current.phase == CrossBrandPhase.FAILED
            if (prunable && revision != null && revision > current.selectionBase) {
                crossActions.remove(current.clientMutationId); failedNewBrands.remove(draftId); null to draftId
            } else {
                current to null
            }
        }
        if (prunedDraftId != null) CallBrandFailedStore.clear(vault, prunedDraftId)
        return result
    }

    private fun isCrossBrandStale(action: CrossBrandAssignment): Boolean {
        val revision = runCatching { vault.draft(action.draftId)?.revision }.getOrNull() ?: return false
        return revision > action.selectionBase
    }

    /** 較新的歸案／改動到了：舊的這一筆收掉（連重試一起），蓋不掉新的；[keep] 是剛套用的那一筆。 */
    private fun forgetStaleCrossBrand(draftId: String, revision: Long, keep: String? = null) {
        val dropped = synchronized(crossLock) {
            val stale = crossActions.values.filter {
                it.draftId == draftId && it.clientMutationId != keep &&
                    it.phase != CrossBrandPhase.APPLIED && revision > it.selectionBase
            }
            stale.forEach { crossActions.remove(it.clientMutationId) }
            if (stale.isNotEmpty()) failedNewBrands.remove(draftId)
            stale.map { it.clientMutationId }
        }
        if (dropped.isNotEmpty()) bumpCross()
    }

    /**
     * 這一筆跨品牌選案還在等重試（畫面上亮著「再送一次」）。
     * 跟資料層的「再送一次收不收」共用同一個答案：斷網時不收。
     */
    fun isCrossBrandRetry(clientMutationId: String): Boolean = synchronized(crossLock) {
        crossActions[clientMutationId]?.phase == CrossBrandPhase.FAILED
    }

    /**
     * 從打的字開始建立新品牌：名稱先驗（UI 與資料層同一套規則），成立只記在記憶體等 4 秒復原窗，
     * 窗內復原就不送任何請求，所以雲端不會留下空品牌；同一次連按或慢網路重按都回同一個請求編號。
     */
    fun startNewBrand(draftId: String, rawName: String): NewBrandStart {
        val normalized = when (val checked = BrandNameRules.normalize(rawName)) {
            is BrandNameResult.Ok -> checked.name
            is BrandNameResult.Invalid -> return NewBrandStart.Invalid(BrandNameRules.errorMessage(checked.problem))
        }
        val draft = currentDraft(draftId) ?: return NewBrandStart.Failed("找不到這份草稿")
        if (assignments.current(draftId) != null) {
            return NewBrandStart.Failed("這份草稿正在歸入商機，等一下再試")
        }
        val now = clock.nowMs()
        val workspaceId = draft.workspaceId.ifBlank { vault.draftRow(draftId)?.workspace_id.orEmpty() }
        var scheduleDelay: Long? = null
        var clearFailure = false
        val outcome = synchronized(crossLock) {
            val current = crossActions.values.firstOrNull { it.draftId == draftId }
            if (current != null && current.newBrand && current.phase != CrossBrandPhase.APPLIED &&
                BrandNameRules.sameName(current.targetBrandDisplayName, normalized)
            ) {
                when (current.phase) {
                    CrossBrandPhase.WAITING_UNDO, CrossBrandPhase.SENDING ->
                        return@synchronized NewBrandStart.Started(current.clientMutationId, current.targetBrandDisplayName)
                    CrossBrandPhase.FAILED -> {
                        // 同一個請求編號重送：網路回來或按重試都拿回同一張回執，不會建第二個品牌。
                        crossActions[current.clientMutationId] = current.copy(
                            phase = CrossBrandPhase.WAITING_UNDO,
                            notBefore = now + UndoWindow.WINDOW_MS,
                            rejection = null,
                            failureMessage = null,
                            retried = false,
                        )
                        clearFailure = true
                        scheduleDelay = UndoWindow.WINDOW_MS
                        return@synchronized NewBrandStart.Started(current.clientMutationId, current.targetBrandDisplayName)
                    }
                    CrossBrandPhase.APPLIED -> Unit
                }
            }
            if (current != null && current.phase == CrossBrandPhase.SENDING) {
                return@synchronized NewBrandStart.Failed("還在送出，等一下再試")
            }
            if (current != null) crossActions.remove(current.clientMutationId)
            val action = CrossBrandAssignment(
                clientMutationId = ids.nextClientMutationId(),
                draftId = draftId,
                workspaceId = workspaceId,
                targetBrandId = "",
                targetBrandDisplayName = normalized,
                targetDealId = "",
                targetDealShortName = "",
                previousBrandId = draft.brandId,
                previousBrandDisplayName = draft.brandDisplayName,
                previousDealId = draft.dealId,
                previousDealShortName = draft.dealShortName,
                previousRevision = draft.revision,
                selectionBase = draft.revision,
                notBefore = now + UndoWindow.WINDOW_MS,
                phase = CrossBrandPhase.WAITING_UNDO,
                newBrand = true,
            )
            crossActions[action.clientMutationId] = action
            clearFailure = true
            scheduleDelay = UndoWindow.WINDOW_MS
            NewBrandStart.Started(action.clientMutationId, normalized)
        }
        if (clearFailure || scheduleDelay != null) {
            if (clearFailure) synchronized(crossLock) { failedNewBrands.remove(draftId) }
            CallBrandFailedStore.clear(vault, draftId); bumpCross()
            scheduleDelay?.let { delayMs -> scheduleSend(delayMs) }
        }
        return outcome
    }

    fun newBrandDraftName(draftId: String): String = synchronized(crossLock) { failedNewBrands[draftId]?.name.orEmpty() }

    fun newBrandDraftError(draftId: String): String? = synchronized(crossLock) { failedNewBrands[draftId]?.error }

    /** 選了別的品牌的案子（或品牌本身）：品牌、案子、待辦與事實一起搬過去；等到 4 秒後才送出。 */
    fun startCrossBrand(
        draftId: String, brandId: String, dealId: String, allowSameBrand: Boolean = false,
        allowUncachedDeal: Boolean = false, dealShortName: String = "", learnTerms: Boolean = true,
    ): String? {
        if (brandId.isBlank()) return null
        val dealRow = if (dealId.isNotBlank()) vault.dealRow(dealId) else null
        if (dealRow?.pending == 1L) return null
        if (dealId.isNotBlank() && dealRow == null && !allowUncachedDeal) return null
        val deal = if (dealId.isNotBlank()) vault.deal(dealId) else null
        if (deal != null && deal.brandId != brandId) return null
        val draft = currentDraft(draftId) ?: return null
        if (draft.brandId.isBlank() || (!allowSameBrand && draft.brandId == brandId)) return null
        val now = clock.nowMs()
        // 歸案是「交易 → crossLock」，所以這裡不能拿著 crossLock 讀資料庫（票 #322）。
        val workspaceId = draft.workspaceId.ifBlank { vault.draftRow(draftId)?.workspace_id.orEmpty() }
        val brandDisplayName = deal?.brandDisplayName?.takeIf { it.isNotBlank() } ?: vault.brandNameOf(brandId).orEmpty()
        val action = synchronized(crossLock) {
            val current = crossActions.values.firstOrNull { it.draftId == draftId }
            // 已經在送出路上：不能再排第二筆（畫面上那一筆也還沒回來）。
            if (current != null && current.phase == CrossBrandPhase.SENDING) return null
            CrossBrandAssignment(
                clientMutationId = ids.nextClientMutationId(),
                draftId = draftId,
                workspaceId = workspaceId,
                targetBrandId = brandId,
                targetBrandDisplayName = brandDisplayName,
                targetDealId = deal?.dealId ?: if (allowUncachedDeal) dealId else "",
                targetDealShortName = deal?.shortName?.takeIf { it.isNotBlank() } ?: dealShortName,
                previousBrandId = draft.brandId,
                previousBrandDisplayName = draft.brandDisplayName,
                previousDealId = draft.dealId,
                previousDealShortName = draft.dealShortName,
                previousRevision = draft.revision,
                selectionBase = draft.revision,
                notBefore = now + UndoWindow.WINDOW_MS,
                phase = CrossBrandPhase.WAITING_UNDO,
                restoreOnUndo = CallBrandFailedStore.previousForUndo(current, brandId, deal?.dealId ?: if (allowUncachedDeal) dealId else ""),
                learnTerms = learnTerms,
            ).also {
                if (current != null) crossActions.remove(current.clientMutationId)
                failedNewBrands.remove(draftId)
                crossActions[it.clientMutationId] = it
            }
        }
        CallBrandFailedStore.clear(vault, draftId); bumpCross()
        scheduleSend(UndoWindow.WINDOW_MS)
        return action.clientMutationId
    }

    /**
     * 4 秒內按復原：整件事沒發生過，什麼都不送。
     * 4 秒後才按：雲端已經搬過去了，送反向的同一筆指令（舊品牌、舊案）把整場還原。
     */
    fun undoCrossBrand(clientMutationId: String): Boolean {
        val current = synchronized(crossLock) { crossActions[clientMutationId] } ?: return false
        return when (current.phase) {
            // 還在等復原（也包含「4 秒到了但 Worker 還沒送出」）：整件事沒發生過，什麼都不送。
            CrossBrandPhase.WAITING_UNDO -> {
                val restored = current.restoreOnUndo?.copy(notBefore = clock.nowMs() + UndoWindow.WINDOW_MS)
                synchronized(crossLock) {
                    crossActions.remove(clientMutationId)
                    if (restored != null) crossActions[restored.clientMutationId] = restored
                    if (current.newBrand) failedNewBrands.remove(current.draftId)
                }
                bumpCross(); if (restored != null) scheduleSend(UndoWindow.WINDOW_MS); true
            }
            CrossBrandPhase.APPLIED -> {
                // 新品牌已經在雲端建立了，雲端沒有刪品牌端點；送出後不再送反向指令留下空品牌。
                if (current.newBrand) return false
                synchronized(crossLock) { crossActions.remove(clientMutationId) }
                val reverse = startReverse(current)
                bumpCross()
                reverse != null
            }
            else -> false
        }
    }

    /** 送出後才按復原：反向指令立刻送（不再等第二個 4 秒窗）。 */
    private fun startReverse(sent: CrossBrandAssignment): String? {
        val draft = currentDraft(sent.draftId) ?: return null
        val reverse = CrossBrandAssignment(
            clientMutationId = ids.nextClientMutationId(),
            draftId = sent.draftId,
            workspaceId = sent.workspaceId,
            targetBrandId = sent.previousBrandId,
            targetBrandDisplayName = sent.previousBrandDisplayName.ifBlank { draft.brandDisplayName },
            targetDealId = sent.previousDealId,
            targetDealShortName = sent.previousDealShortName,
            previousBrandId = draft.brandId,
            previousBrandDisplayName = draft.brandDisplayName,
            previousDealId = draft.dealId,
            previousDealShortName = draft.dealShortName,
            previousRevision = draft.revision,
            selectionBase = draft.revision,
            notBefore = clock.nowMs(),
            phase = CrossBrandPhase.WAITING_UNDO,
            learnTerms = false,
        )
        synchronized(crossLock) {
            val existing = crossActions.values.firstOrNull { it.draftId == sent.draftId }
            if (existing != null) crossActions.remove(existing.clientMutationId)
            crossActions[reverse.clientMutationId] = reverse
        }
        scheduleSend(0)
        return reverse.clientMutationId
    }

    /** 離開 App（票 #364）：歸案、跨品牌選案、事實與更新狀況還在復原窗的動作立刻到期，回傳它們的 id。 */
    fun expireUndoWindows(): List<String> {
        val cross = synchronized(crossLock) {
            val now = clock.nowMs()
            crossActions.values
                .filter { it.phase == CrossBrandPhase.WAITING_UNDO }
                .map { current ->
                    crossActions[current.clientMutationId] = current.copy(notBefore = now)
                    current.clientMutationId
                }
        }
        if (cross.isNotEmpty()) bumpCross()
        return cross +
            brief.expireUndoWindows() +
            opportunities.expireUndoWindows() +
            assignments.expireUndoWindows() +
            factActions.expireUndoWindows() +
            updates.expireUndoWindows()
    }

    /**
     * 把 4 秒窗已經過了（或是復原的反向指令）的跨品牌選案送出去。
     * 回傳還要等多久（null＝沒有在等復原的），呼叫端拿去排下一次。
     */
    suspend fun flushCrossBrandAssignments(): Long? {
        val now = clock.nowMs()
        val due = synchronized(crossLock) {
            crossActions.values
                .filter { it.phase == CrossBrandPhase.WAITING_UNDO && it.notBefore <= now }
                .map { it.clientMutationId }
        }
        for (clientMutationId in due) {
            val action = synchronized(crossLock) { crossActions[clientMutationId] } ?: continue
            if (action.phase != CrossBrandPhase.WAITING_UNDO) continue
            // 4 秒窗內使用者（或別台）已改成別的歸案：這一筆一定送不過，也不該蓋掉新的。
            if (isCrossBrandStale(action)) {
                forgetCross(action)
                continue
            }
            if (!markCrossSending(clientMutationId)) continue
            bumpCross()
            sendCrossBrand(action)
        }
        return synchronized(crossLock) {
            crossActions.values
                .filter { it.phase == CrossBrandPhase.WAITING_UNDO }
                .minOfOrNull { it.notBefore - clock.nowMs() }
                ?.coerceAtLeast(0)
        }
    }

    /**
     * 使用者按重試：同一個 client_mutation_id、**同一個 base**（選案當時的版號）再送一次。
     * base 不跟著當下版號跑，之後的改動就擋得住這一筆；被擋下或雲端不收時回 [CrossBrandRetry]，
     * 畫面照它說白話（不再有「按了沒反應」）。
     */
    suspend fun retryCrossBrand(clientMutationId: String): CrossBrandRetry {
        val action = synchronized(crossLock) { crossActions[clientMutationId] } ?: return CrossBrandRetry.GONE
        if (action.phase != CrossBrandPhase.FAILED) return CrossBrandRetry.GONE
        if (isCrossBrandStale(action)) {
            forgetCross(action)
            onNotice("這次跨品牌歸入商機已被較新的改動取代，草稿維持現在的商機")
            return CrossBrandRetry.STALE
        }
        if (!markCrossSending(clientMutationId, retried = true)) return CrossBrandRetry.GONE
        bumpCross()
        return when (sendCrossBrand(action.copy(retried = true))) {
            CrossBrandSend.APPLIED -> CrossBrandRetry.APPLIED
            CrossBrandSend.RETRYABLE_FAILED -> CrossBrandRetry.STILL_FAILED
            CrossBrandSend.REJECTED -> CrossBrandRetry.REJECTED
            CrossBrandSend.CONFLICT -> CrossBrandRetry.STALE
        }
    }

    /**
     * 使用者按放棄：這一筆不要再送，畫面回到原本的歸案（本機資料本來就沒被改過）。
     * 只有「失敗、畫面亮著」的這一筆能放棄；送出中的要等回執（砍掉會讓已套用的結果寫不回來），
     * 等復原的用自己的復原。畫面上看得到放棄 ⇔ 這裡收得下。
     */
    fun dismissCrossBrand(clientMutationId: String): Boolean {
        val removed = synchronized(crossLock) {
            val current = crossActions[clientMutationId] ?: return false
            if (current.phase != CrossBrandPhase.FAILED) return false
            crossActions.remove(clientMutationId)
            if (current.newBrand) failedNewBrands.remove(current.draftId)
            current
        }
        CallBrandFailedStore.clear(vault, removed.draftId); bumpCross(); return true
    }

    private fun markCrossSending(clientMutationId: String, retried: Boolean = false): Boolean = synchronized(crossLock) {
        val current = crossActions[clientMutationId] ?: return false
        if (current.phase != CrossBrandPhase.WAITING_UNDO && current.phase != CrossBrandPhase.FAILED) return false
        crossActions[clientMutationId] = current.copy(
            phase = CrossBrandPhase.SENDING,
            rejection = null,
            retried = retried,
            failureMessage = if (retried) null else current.failureMessage,
        )
        true
    }

    private fun markCrossFailed(clientMutationId: String, rejection: MutationRejection, failureMessage: String? = null) {
        val updated = synchronized(crossLock) {
            val current = crossActions[clientMutationId] ?: return
            current.copy(phase = CrossBrandPhase.FAILED, rejection = rejection, failureMessage = failureMessage ?: current.failureMessage)
                .also { crossActions[clientMutationId] = it }
        }
        CallBrandFailedStore.saveIfCall(vault, updated); bumpCross()
    }

    private fun newBrandErrorText(error: ApiException): String = when {
        error.code == ApiException.CODE_NETWORK -> NewBrandStart.NO_NETWORK
        error.isUnauthorized || error.code == "workspace_mismatch" -> "這個帳號現在不能新增品牌，重新登入後再試"
        error.isQuota -> "今天的用量到上限，明天再試"
        error.retryable -> "新增品牌沒有成功，請再試一次"
        error.message.isNotBlank() -> error.message
        else -> "新增品牌沒有成功，請再試一次"
    }

    private fun recordNewBrandFailure(action: CrossBrandAssignment, message: String) {
        synchronized(crossLock) {
            failedNewBrands[action.draftId] = FailedNewBrand(action.targetBrandDisplayName, message)
        }
        bumpCross()
        onNotice(message)
    }

    private fun forgetCross(action: CrossBrandAssignment) {
        synchronized(crossLock) {
            if (crossActions[action.clientMutationId]?.clientMutationId == action.clientMutationId) crossActions.remove(action.clientMutationId)
            if (action.newBrand) failedNewBrands.remove(action.draftId)
        }
        CallBrandFailedStore.clear(vault, action.draftId); bumpCross()
    }

    private enum class CrossBrandSend { APPLIED, RETRYABLE_FAILED, REJECTED, CONFLICT }

    /**
     * 送出一次；成功才把回執寫回本機，失敗只回原狀、留重試（本機資料從頭到尾沒被改過）。
     * base 固定用選案當時的版號：之後的改動（同裝置或別台）一定讓這一筆被擋下。
     */
    private suspend fun sendCrossBrand(action: CrossBrandAssignment): CrossBrandSend {
        val body = AssignDraftBrand.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(action.workspaceId)
                    .setClientMutationId(action.clientMutationId)
                    .setEntityId(action.draftId)
                    .setBaseRevision(action.selectionBase)
                    .build(),
            )
            .setTarget(
                if (action.newBrand) {
                    BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_NEW_BRAND
                } else {
                    BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND
                },
            )
            .setBrandId(if (action.newBrand) "" else action.targetBrandId)
            .setDisplayName(if (action.newBrand) action.targetBrandDisplayName else "")
            .setRestoreDealId(if (action.newBrand) "" else action.targetDealId)
            .build()
        val result = try {
            api.assignDraftBrand(action.draftId, ProtoJson.write(body))
        } catch (cancelled: CancellationException) {
            // 跟共用引擎同一條（票 #105）：雲端可能已經收下，不能停在「送出中」；回原狀、同一個 id 重試。
            val message = if (action.newBrand) "新增品牌沒有成功，請再試一次" else null
            markCrossFailed(action.clientMutationId, MutationRejection.OTHER, message)
            if (message != null) {
                synchronized(crossLock) {
                    failedNewBrands[action.draftId] = FailedNewBrand(action.targetBrandDisplayName, message)
                }
                bumpCross()
            }
            throw cancelled
        } catch (error: ApiException) {
            if (error.isUnauthorized) {
                val message = if (action.newBrand) newBrandErrorText(error) else null
                markCrossFailed(action.clientMutationId, MutationRejection.FORBIDDEN, message)
                if (action.newBrand) {
                    synchronized(crossLock) { failedNewBrands[action.draftId] = FailedNewBrand(action.targetBrandDisplayName, message!!) }
                }
                throw error
            }
            val message = if (action.newBrand) newBrandErrorText(error) else null
            // 同一個 id 重試還是同一個內容拒絕（404、400…）：再按一百次也不會過，
            // 收掉這一筆、回原狀，畫面才有結果可說（不會停在按了沒反應的重試）。
            // 新品牌要保留打的字與原因，讓業務改名字或重試，不直接丟掉。
            if (action.retried && !error.retryable && !action.newBrand) {
                forgetCross(action)
                return CrossBrandSend.REJECTED
            }
            // 斷線或 5xx：留重試，畫面回原狀。
            markCrossFailed(
                action.clientMutationId,
                if (error.retryable) MutationRejection.OTHER else MutationRejection.of(error.code),
                message,
            )
            if (action.newBrand) recordNewBrandFailure(action, message ?: "新增品牌沒有成功，請再試一次")
            return if (error.retryable) CrossBrandSend.RETRYABLE_FAILED else CrossBrandSend.REJECTED
        } catch (_: Exception) {
            val message = if (action.newBrand) "新增品牌沒有成功，請再試一次" else null
            markCrossFailed(action.clientMutationId, MutationRejection.OTHER, message)
            if (action.newBrand) recordNewBrandFailure(action, message!!)
            return CrossBrandSend.RETRYABLE_FAILED
        }
        if (result.receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            // base 已經是選案當時的版號：會衝突就是之後有人（或這台）先改了，較新的為準。
            if (action.newBrand) {
                val message = "這份草稿在別處改過，這次沒有新增品牌"
                markCrossFailed(action.clientMutationId, MutationRejection.VERSION_CONFLICT, message)
                synchronized(crossLock) {
                    failedNewBrands[action.draftId] = FailedNewBrand(action.targetBrandDisplayName, message)
                }
                onCrossConflict(action, messageOverride = message)
                return CrossBrandSend.CONFLICT
            }
            onCrossConflict(action)
            return CrossBrandSend.CONFLICT
        }
        applyCrossReceipt(action, result)
        return CrossBrandSend.APPLIED
    }

    private fun applyCrossReceipt(action: CrossBrandAssignment, result: BrandAssignmentResult) {
        val receipt = result.receipt
        val brandId = result.brand.brandId.ifBlank { action.targetBrandId }
        val brandName = result.brand.displayName.ifBlank { action.targetBrandDisplayName }
        synchronized(crossLock) { failedNewBrands.remove(action.draftId) }
        // 回執的舊值才是雲端真正的現況（也許和手機記的不一樣），4 秒後的復原用它。
        val previousBrandId = result.previousBrandId.ifBlank { action.previousBrandId }
        val previousDealId = if (result.hasBrand()) result.previousDealId else action.previousDealId
        val previousDealShortName = if (previousDealId == action.previousDealId) {
            action.previousDealShortName
        } else {
            vault.deal(previousDealId)?.shortName.orEmpty()
        }
        vault.transaction {
            val cached = vault.deal(action.targetDealId)
            if (cached != null && cached.brandDisplayName != brandName) {
                vault.saveDeal(cached.toBuilder().setBrandDisplayName(brandName).build())
            }
            // 回執的狀態就是雲端現在的狀態：有案子是已歸到，沒有案子（例如復原到原本未歸）
            // 就是未歸案；照它寫，不一律寫 CONFIRMED，也不在這裡另外看字串猜。
            val placement = action.placement
            vault.updateDraftDeal(
                draftId = action.draftId,
                dealId = placement.dealId,
                dealShortName = placement.dealShortName,
                assignmentStatus = placement.status,
                assignmentSource = placement.source,
                revision = receipt.revision,
                suggestedShortName = "",
                brandId = brandId,
                brandDisplayName = brandName,
                brandAssignmentStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
                brandAssignmentSource = DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_HUMAN,
            )
            // 雲端同時重算了信稿收件人（票 #314）：整份重抓，手機不能還寄給原品牌的人。
            vault.setSetting(draftRefreshKey(action.draftId), "1")
        }
        if (brandId != previousBrandId) {
            val previousName = if (previousBrandId == action.previousBrandId) action.previousBrandDisplayName else vault.brandNameOf(previousBrandId).orEmpty()
            onBrandMoved(action.draftId, previousName, brandName, action.learnTerms)
        }
        // 這一筆之後，同一份草稿上更舊的跨品牌選案都不會成立了。
        forgetStaleCrossBrand(action.draftId, receipt.revision, keep = action.clientMutationId)
        synchronized(crossLock) {
            val current = crossActions[action.clientMutationId] ?: return
            crossActions[action.clientMutationId] = current.copy(
                phase = CrossBrandPhase.APPLIED,
                previousBrandId = previousBrandId,
                previousDealId = previousDealId,
                previousDealShortName = previousDealShortName,
                previousRevision = receipt.revision,
            )
        }
        CallBrandFailedStore.clear(vault, action.draftId); bumpCross()
    }

    /** 另一台先改了：這一筆不覆蓋它。畫面回原狀，再以雲端最新為準（不留在重試）。 */
    private suspend fun onCrossConflict(action: CrossBrandAssignment, messageOverride: String? = null) {
        val server: Draft? = try {
            api.getDraft(action.draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        synchronized(crossLock) { crossActions.remove(action.clientMutationId) }
        // 別台改過品牌時信稿收件人也跟著變了（票 #314）；下面只寫歸屬，其餘靠重抓。
        vault.setSetting(draftRefreshKey(action.draftId), "1")
        if (server != null) {
            vault.transaction {
                vault.updateDraftDeal(
                    draftId = action.draftId,
                    dealId = server.dealId,
                    dealShortName = server.dealShortName,
                    assignmentStatus = server.assignmentStatus,
                    assignmentSource = server.assignmentSource,
                    revision = server.revision,
                    suggestedShortName = server.suggestedDealShortName,
                    brandId = server.brandId,
                    brandDisplayName = server.brandDisplayName,
                    brandAssignmentStatus = server.brandAssignmentStatus,
                    brandAssignmentSource = server.brandAssignmentSource,
                    autoAssignmentState = server.autoAssignmentState,
                )
                vault.clearSetting("deal_last:${action.draftId}")
            }
        }
        bumpCross()
        val label = server?.dealShortName.orEmpty()
        onNotice(
            messageOverride ?: if (label.isBlank()) {
                "這份草稿已在別台改過，已用雲端的最新內容"
            } else {
                "這份草稿已在別台改過，已用雲端最新的〈$label〉"
            },
        )
    }

    // ---------------------------------------------------------------- 讀取

    fun snoozeUntilMs(draftId: String): Long? =
        vault.setting(snoozeKey(draftId))?.toLongOrNull()?.takeIf { it > clock.nowMs() }

    fun snooze(draftId: String) {
        vault.setSetting(snoozeKey(draftId), HomeDraftRules.snoozeUntilMs(clock.nowMs(), zone()).toString())
    }

    fun unsnooze(draftId: String) {
        vault.clearSetting(snoozeKey(draftId))
    }

    private fun currentDraft(draftId: String): Draft? = runCatching { vault.draft(draftId) }.getOrNull()

    private fun parseAssign(json: String): AssignDraft? = runCatching {
        AssignDraft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }.getOrNull()

    // ---------------------------------------------------------------- 回執與衝突

    /** 送出成功：刪列、更新案子快取與草稿版號；後面的歸案列 preimage 一起前進。 */
    fun applyReceipt(mutation: LegacyWrite, result: DealMutationResult) {
        val draftId = mutation.entityId
        vault.transaction {
            val receipt = result.receipt
            val body = parseAssign(mutation.bodyJson)
            val remaining = vault.legacyWritesForSyncEntity(draftId).filter {
                it.clientMutationId != mutation.clientMutationId &&
                    it.route == MutationRoute.DRAFT_ASSIGN && it.status == LegacyWriteStatus.PENDING
            }
            val draft = currentDraft(draftId)
            val localEvent = DealLastEvent.parse(vault.setting("deal_undo:${mutation.clientMutationId}"))
            val desired = vault.setting("deal_after_status:${mutation.clientMutationId}")
                ?.let { raw -> runCatching { DraftAssignmentStatus.valueOf(raw) }.getOrNull() }
                ?: DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            vault.clearSetting("deal_after_status:${mutation.clientMutationId}")
            val returned = if (result.hasDeal()) result.deal else null
            if (returned != null) {
                val saved = if (returned.workspaceId.isBlank()) {
                    returned.toBuilder().setWorkspaceId(draft?.workspaceId.orEmpty()).build()
                } else {
                    returned
                }
                vault.saveDeal(saved, pending = false)
                if (body?.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL) {
                    val returnedBrand = returned.brandId.ifBlank { draft?.brandId.orEmpty() }
                    // 新案回執換掉本機暫存案：同品牌同短名稱的等待中暫存列不再留著。
                    val replacedLocalId = localEvent?.toDealId?.takeIf { it.startsWith("local_") }
                        ?: draft?.dealId?.takeIf { it.startsWith("local_") }
                    for (pendingId in vault.pendingDealIds()) {
                        val pendingDeal = vault.deal(pendingId) ?: continue
                        if (pendingId != returned.dealId && (pendingId == replacedLocalId ||
                                (pendingDeal.brandId == returnedBrand && pendingDeal.shortName == returned.shortName))
                        ) {
                            vault.deleteDeal(pendingId)
                        }
                    }
                    if (replacedLocalId != null && replacedLocalId != returned.dealId) {
                        vault.deleteDeal(replacedLocalId)
                        replaceLocalDealReferences(draftId, replacedLocalId, returned.dealId)
                    }
                }
            }
            val targetDealId = returned?.dealId ?: draft?.dealId.orEmpty()
            val targetShort = returned?.shortName ?: draft?.dealShortName.orEmpty()
            val brandId = returned?.brandId?.takeIf { it.isNotBlank() }
                ?: draft?.brandId.orEmpty()
            if (remaining.isEmpty() && draft != null) {
                vault.updateDraftDeal(
                    draftId = draftId,
                    dealId = targetDealId,
                    dealShortName = targetShort,
                    assignmentStatus = desired,
                    assignmentSource = draft.assignmentSource,
                    revision = receipt.revision,
                    brandId = returned?.brandId?.takeIf { it.isNotBlank() },
                    brandDisplayName = returned?.brandDisplayName?.takeIf { it.isNotBlank() },
                )
                // 最近一次改選的目標若是本地暫存案，換成伺服器回的新案 id。
                DealLastEvent.parse(vault.setting("deal_last:$draftId"))?.let { event ->
                    if (event.clientMutationId == mutation.clientMutationId && event.toDealId != targetDealId) {
                        vault.setSetting("deal_last:$draftId", event.copy(toDealId = targetDealId).toJson())
                    }
                }
                DealLastEvent.parse(vault.setting("deal_undo:${mutation.clientMutationId}"))?.let { event ->
                    if (event.toDealId != targetDealId) {
                        vault.setSetting("deal_undo:${mutation.clientMutationId}", event.copy(toDealId = targetDealId).toJson())
                    }
                }
            } else {
                vault.updateDraftRevision(draftId, receipt.revision + remaining.size)
            }
            vault.deleteLegacyWrite(mutation.clientMutationId)
            vault.clearSetting("deal_undo:${mutation.clientMutationId}")
            val serverState = AssignmentState(
                dealId = targetDealId,
                brandId = brandId,
                shortName = targetShort,
                status = desired,
                revision = receipt.revision,
            ).toJson()
            for (row in remaining) vault.updateLegacyWritePreImage(row.clientMutationId, serverState)
        }
        // 較新的歸案已經寫進本機：還沒送出的跨品牌選案再也送不過，收掉（連重試一起）。
        forgetStaleCrossBrand(draftId, currentDraft(draftId)?.revision ?: 0L)
    }

    /**
     * 雲端回衝突（另一台先改了）：以雲端為準補拉最新草稿與歸屬，覆蓋本機、清掉所有等待中的歸案列。
     * 補拉遇到暫時網路失敗時保留 PENDING 讓 MutationSender 退避重試；永久失敗才回滾到 preimage。
     */
    suspend fun onConflict(mutation: LegacyWrite, result: DealMutationResult) {
        val draftId = mutation.entityId
        val serverDraft: Draft = try {
            api.getDraft(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (!error.retryable) {
                vault.transaction { rollbackPendingAssignmentsLocked(draftId, mutation.clientMutationId) }
                onNotice("這次歸入商機沒有成功，請再試一次")
            }
            return
        } catch (_: Exception) {
            return
        }
        vault.transaction {
            clearPendingAssignmentsLocked(draftId)
            applyServerAssignmentLocked(draftId, serverDraft, result)
        }
        onNotice(conflictNotice(serverDraft))
    }

    /**
     * 連網送出的歸案回衝突（票 #111）：本機沒有任何等待中的列，直接以雲端那一版換掉，
     * 並把「原本猜的案子」收掉；通知文字跟舊佇列同一句。
     */
    private suspend fun applyAssignmentConflict(draftId: String) {
        val serverDraft: Draft = try {
            api.getDraft(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return
        }
        vault.transaction {
            applyServerAssignmentLocked(draftId, serverDraft, result = null)
        }
        onNotice(conflictNotice(serverDraft))
    }

    private fun conflictNotice(serverDraft: Draft): String {
        val label = serverDraft.dealShortName
        return if (label.isBlank()) {
            "這份草稿已在別台改過，已用雲端的最新內容"
        } else {
            "這份草稿已在別台改過，已用雲端最新的〈$label〉"
        }
    }

    /** 以雲端那一版換掉本機的歸屬與案子快取；呼叫端負責交易與等待中列。 */
    private fun applyServerAssignmentLocked(draftId: String, serverDraft: Draft, result: DealMutationResult?) {
        val current = currentDraft(draftId)
        val workspaceId = current?.workspaceId?.takeIf { it.isNotBlank() }
            ?: vault.draftRow(draftId)?.workspace_id ?: serverDraft.workspaceId
        vault.updateDraftDeal(
            draftId = draftId,
            dealId = serverDraft.dealId,
            dealShortName = serverDraft.dealShortName,
            assignmentStatus = serverDraft.assignmentStatus,
            assignmentSource = serverDraft.assignmentSource,
            revision = serverDraft.revision,
            suggestedShortName = serverDraft.suggestedDealShortName,
            brandId = serverDraft.brandId,
            brandDisplayName = serverDraft.brandDisplayName,
            autoAssignmentState = serverDraft.autoAssignmentState,
        )
        val deal = result?.takeIf { it.hasDeal() }?.deal
        if (deal != null) {
            val saved = if (deal.workspaceId.isBlank()) deal.toBuilder().setWorkspaceId(workspaceId).build() else deal
            vault.saveDeal(saved, pending = false)
        }
        vault.clearSetting("deal_last:$draftId")
    }
    /**
     * 雲端明確拒絕（404／409／400）：先補拉雲端草稿還原正確歸屬；補拉失敗就回滾這批 pending
     * 歸案列的 preimage、清掉本機暫存案與 deal_last，且不留下無人能處理的 REJECTED 列。
     */
    suspend fun onRejected(mutation: LegacyWrite, serverRevision: Long) {
        val draftId = mutation.entityId
        val serverDraft: Draft? = try {
            api.getDraft(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        if (serverDraft != null) {
            vault.transaction {
                clearPendingAssignmentsLocked(draftId)
                vault.updateDraftDeal(
                    draftId = draftId,
                    dealId = serverDraft.dealId,
                    dealShortName = serverDraft.dealShortName,
                    assignmentStatus = serverDraft.assignmentStatus,
                    assignmentSource = serverDraft.assignmentSource,
                    revision = serverDraft.revision,
                    suggestedShortName = serverDraft.suggestedDealShortName,
                    brandId = serverDraft.brandId,
                    brandDisplayName = serverDraft.brandDisplayName,
                    autoAssignmentState = serverDraft.autoAssignmentState,
                )
                vault.clearSetting("deal_last:$draftId")
            }
        } else {
            vault.transaction { rollbackPendingAssignmentsLocked(draftId, mutation.clientMutationId) }
        }
        onNotice("這次歸入商機沒有成功，請再試一次")
    }

    /** 新案回執把本機 local_ id 換成雲端 deal id 時，所有事件裡的舊 id 一起換掉，不留 local_ 殘影。 */
    private fun replaceLocalDealReferences(draftId: String, localId: String, serverId: String) {
        fun replace(event: DealLastEvent): DealLastEvent = event.copy(
            fromDealId = if (event.fromDealId == localId) serverId else event.fromDealId,
            toDealId = if (event.toDealId == localId) serverId else event.toDealId,
        )
        DealLastEvent.parse(vault.setting("deal_last:$draftId"))?.let { event ->
            val next = replace(event)
            if (next != event) vault.setSetting("deal_last:$draftId", next.toJson())
        }
        for (row in vault.legacyWritesForSyncEntity(draftId)) {
            val key = "deal_undo:${row.clientMutationId}"
            val event = DealLastEvent.parse(vault.setting(key)) ?: continue
            val next = replace(event)
            if (next != event) vault.setSetting(key, next.toJson())
        }
    }

    /**
     * 清掉該草稿所有 DRAFT_ASSIGN 列與它們的暫時狀態；本機 pending／local_ 案一起刪除。
     * 必須在 transaction 內呼叫。
     */
    private fun clearPendingAssignmentsLocked(draftId: String) {
        val rows = vault.legacyWritesForSyncEntity(draftId).filter { it.route == MutationRoute.DRAFT_ASSIGN }
        val localCandidates = mutableSetOf<String>()
        val current = currentDraft(draftId)
        if (current != null && (current.dealId.startsWith("local_") || vault.dealRow(current.dealId)?.pending == 1L)) {
            localCandidates += current.dealId
        }
        for (row in rows) {
            vault.clearSetting("deal_after_status:${row.clientMutationId}")
            val event = DealLastEvent.parse(vault.setting("deal_undo:${row.clientMutationId}"))
            vault.clearSetting("deal_undo:${row.clientMutationId}")
            val body = parseAssign(row.bodyJson)
            if (body?.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL) {
                event?.toDealId?.let { if (it.isNotBlank()) localCandidates += it }
            }
            event?.toDealId?.takeIf { it.startsWith("local_") }?.let { localCandidates += it }
            vault.deleteLegacyWrite(row.clientMutationId)
        }
        for (id in localCandidates) {
            if (id.isNotBlank() && (id.startsWith("local_") || vault.dealRow(id)?.pending == 1L)) {
                vault.deleteDeal(id)
            }
        }
    }

    /** 補拉失敗：回滾到這批 pending 歸案列最早的 preimage，清掉暫存案與 deal_last。必須在 transaction 內呼叫。 */
    private fun rollbackPendingAssignmentsLocked(draftId: String, clientMutationId: String) {
        val rows = vault.legacyWritesForSyncEntity(draftId).filter { it.route == MutationRoute.DRAFT_ASSIGN }
        val target = rows.firstOrNull { it.status == LegacyWriteStatus.PENDING }
            ?: rows.firstOrNull { it.clientMutationId == clientMutationId }
        val pre = target?.let { AssignmentState.parse(it.preImageJson) }
        val draft = currentDraft(draftId)
        clearPendingAssignmentsLocked(draftId)
        if (pre != null && draft != null) {
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = pre.dealId,
                dealShortName = pre.shortName,
                assignmentStatus = pre.status,
                assignmentSource = draft.assignmentSource,
                revision = pre.revision,
            )
        }
        vault.clearSetting("deal_last:$draftId")
    }

    // ---------------------------------------------------------------- 案子清單與快照

    /**
     * 補拉這個帳號所有品牌的案子（歸案清單分組用）。順序照雲端回來的品牌與案子建立順序存，
     * 畫面才不必自己猜「哪一個品牌先建」。別的帳號的案子不會進來（雲端只看得到自己的）。
     */
    suspend fun refreshAllDeals(): Boolean {
        return try {
            val list = api.workspaceDeals()
            vault.transaction {
                val fallbackWorkspace = vault.allDrafts().firstOrNull()?.workspace_id.orEmpty()
                list.dealsList.forEachIndexed { index, deal ->
                    val saved = if (deal.workspaceId.isBlank()) {
                        deal.toBuilder().setWorkspaceId(fallbackWorkspace).build()
                    } else {
                        deal
                    }
                    vault.saveDeal(saved, pending = false, sortOrder = index.toLong())
                }
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    /** 票 #419：只補一案（對話查到、手機還沒有的那一筆）；讀不到就丟給呼叫端。false＝這一案還在送出，沒有讀。 */
    suspend fun refreshDeal(dealId: String): Boolean {
        if (dealId in vault.pendingDealIds()) return false
        val snapshot = api.dealSnapshot(dealId)
        vault.transaction {
            vault.saveDeal(snapshot.deal, pending = false)
            vault.saveDealSnapshot(snapshot)
        }
        return true
    }

    suspend fun refreshDeals(brandId: String): Boolean {
        if (brandId.isBlank()) return false
        return try {
            val list = api.listDeals(brandId)
            vault.transaction {
                val fallbackWorkspace = vault.allDrafts().firstOrNull()?.workspace_id.orEmpty()
                for (deal in list.dealsList) {
                    val saved = if (deal.workspaceId.isBlank()) {
                        deal.toBuilder().setWorkspaceId(fallbackWorkspace).build()
                    } else {
                        deal
                    }
                    vault.saveDeal(saved, pending = false)
                }
            }
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: ApiException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    // 票 #337：「還沒讀到」分三種記：正在讀的品牌（計次，可能同時有兩處在讀）、清單讀不到的品牌、快照讀不到的案子。
    private data class SnapshotReads(
        val reading: Map<String, Int> = emptyMap(),
        val unreadBrands: Set<String> = emptySet(),
        val unreadDeals: Set<String> = emptySet(),
    )

    private val _reads = MutableStateFlow(SnapshotReads())

    /** 讀取狀態一變，品牌頁就要重畫。 */
    val snapshotReads: StateFlow<Any> = _reads.asStateFlow()

    /** 呼叫當下就算「正在讀」，讀完呼叫回傳值收掉；品牌頁的第一份畫面才不會先寫成沒有。 */
    fun markReading(brandId: String): () -> Unit {
        _reads.update { it.copy(reading = it.reading + (brandId to (it.reading[brandId] ?: 0) + 1)) }
        return {
            _reads.update {
                val left = (it.reading[brandId] ?: 1) - 1
                it.copy(reading = if (left > 0) it.reading + (brandId to left) else it.reading - brandId)
            }
        }
    }

    /** 這個品牌的案子清單：讀取中、讀不到，或就是本機這一份。 */
    fun brandDataState(brandId: String): DealDataState = when {
        brandId in _reads.value.reading -> DealDataState.LOADING
        brandId in _reads.value.unreadBrands -> DealDataState.UNREAD
        else -> DealDataState.READY
    }

    /** 本機有快照就是讀到了；沒有的話看有沒有人正在讀、或讀過沒讀到。沒人讀、也沒失敗（剛開的新案）照本機寫。 */
    fun dataState(brandId: String, dealId: String): DealDataState = when {
        vault.dealSnapshot(dealId) != null -> DealDataState.READY
        // 只在本機的新案沒有雲端資料可等。
        dealId.startsWith("local_") || dealId in vault.pendingDealIds() -> DealDataState.READY
        brandId !in _reads.value.reading && dealId in _reads.value.unreadDeals -> DealDataState.UNREAD
        else -> brandDataState(brandId)
    }

    suspend fun refreshBrand(brandId: String): Boolean {
        val done = markReading(brandId)
        try {
            val cached = vault.dealsForBrand(brandId).map { it.dealId }.toSet()
            _reads.update { it.copy(unreadBrands = it.unreadBrands - brandId, unreadDeals = it.unreadDeals - cached) }
            if (!refreshDeals(brandId)) {
                _reads.update { it.copy(unreadBrands = it.unreadBrands + brandId) }
                return false
            }
            val pending = vault.pendingDealIds()
            for (deal in vault.dealsForBrand(brandId)) {
                if (deal.dealId in pending) continue
                try {
                    val snapshot = api.dealSnapshot(deal.dealId)
                    vault.saveDealSnapshot(snapshot)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // 單一案子的快照讀不到不影響其他案子；下次進品牌頁再補。
                    _reads.update { it.copy(unreadDeals = it.unreadDeals + deal.dealId) }
                }
            }
            return true
        } finally {
            done()
        }
    }

    // ---------------------------------------------------------------- 案情事實（連網送出，票 #58）

    /** 一筆事實同時只有一筆在路上的動作；4 秒復原窗與送出都在共用引擎。 */
    private val factActions = OnlineActionEngine<OnlineFactAction>(
        clock = clock,
        schedule = ::scheduleSend,
        onChanged = ::bumpFacts,
    )
    private val _factRevision = MutableStateFlow(0L)

    /** 事實動作的失效訊號：開始、送出、成功或被拒都要讓品牌頁重畫。 */
    val factRevision: StateFlow<Long> = _factRevision.asStateFlow()

    private fun bumpFacts() {
        _factRevision.bumpRevision()
    }

    fun onlineFactAction(factId: String): OnlineFactAction? = factActions.current(factId)

    fun onlineFactActionById(clientMutationId: String): OnlineFactAction? = factActions.byId(clientMutationId)

    /** 這筆事實目前的本機版本：先找案子快照，再找本機草稿的那一份。 */
    fun localFact(factId: String): BrandFact? {
        for (snapshot in vault.allDealSnapshots()) {
            snapshot.factsList.firstOrNull { it.brandFactId == factId }?.let { return it }
        }
        for (row in vault.allDrafts()) {
            val draft = runCatching { vault.draft(row.draft_id) }.getOrNull() ?: continue
            draft.brandFactsList.firstOrNull { it.brandFactId == factId }?.let { return it }
        }
        return null
    }

    /**
     * 畫面上的那一份：等復原、送出中與等雲端處理完先照使用者的動作顯示；
     * 被拒就回到原本的（雲端）內容。資料庫在回執回來之前不動。
     */
    fun displayFact(source: BrandFact): BrandFact {
        val action = factActions.current(source.brandFactId) ?: return source
        if (!action.showsTarget) return source
        return when (action.kind) {
            FactActionKind.PROMOTE -> source.toBuilder()
                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                .clearLaterUntil()
                .build()
            FactActionKind.SNOOZE -> action.laterUntilMs?.let { until ->
                source.toBuilder().setLaterUntil(timestampFromEpochMillis(until)).build()
            } ?: source
        }
    }

    /** 事實的確認層級：缺欄位（舊 payload）一律當已確認，跟雲端升級同一個語意。 */
    private fun factState(fact: BrandFact): BrandFactState =
        if (fact.state == BrandFactState.BRAND_FACT_STATE_UNSPECIFIED) {
            BrandFactState.BRAND_FACT_STATE_CONFIRMED
        } else {
            fact.state
        }

    /**
     * 這張希望卡現在能不能按。沒網路、已確認、還沒到再問的時間，或這一筆已經有動作在路上
     * （含失敗等重試）就都不亮。事實本身一直留在案情裡，稍後只延後提問。
     */
    fun factAvailability(factId: String, onlineNow: Boolean, nowMs: Long = clock.nowMs()): FactActionAvailability {
        if (!onlineNow) return FactActionAvailability.None
        val current = factActions.current(factId)
        if (current != null) return FactActionAvailability.None
        val fact = localFact(factId) ?: return FactActionAvailability.None
        if (factState(fact) != BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE) return FactActionAvailability.None
        val asksNow = fact.laterUntilOrNull?.let { it.toEpochMs() <= nowMs } ?: true
        if (!asksNow) return FactActionAvailability.None
        return FactActionAvailability(promote = true, snooze = true)
    }

    /** 按下改成已確認或稍後：收不收完全由 [factAvailability] 決定。 */
    fun startOnlineFactAction(
        factId: String,
        kind: FactActionKind,
        laterUntilMs: Long? = null,
        onlineNow: Boolean,
    ): String? {
        if (kind == FactActionKind.SNOOZE) requireNotNull(laterUntilMs) { "稍後需要真實的喚回時間" }
        val now = clock.nowMs()
        val action = vault.transactionResult {
            factActions.locked {
                val fact = localFact(factId)
                if (fact == null || !factAvailability(factId, onlineNow, now).allows(kind)) return@locked null
                val started = OnlineFactAction(
                    clientMutationId = ids.nextClientMutationId(),
                    factId = factId,
                    dealId = fact.dealId,
                    draftId = fact.source?.draftId.orEmpty(),
                    kind = kind,
                    laterUntilMs = if (kind == FactActionKind.SNOOZE) laterUntilMs else null,
                    phase = OnlineActionPhase.WAITING_UNDO,
                    notBefore = now + UndoWindow.WINDOW_MS,
                )
                factActions.start(started)
                started
            }
        } ?: return null
        return action.clientMutationId
    }

    /** 4 秒內按復原：整件事沒發生過，什麼都不送。 */
    fun undoOnlineFactAction(clientMutationId: String): Boolean = factActions.undo(clientMutationId) != null

    /** 放棄一筆被拒的事實動作（畫面按叉）：本機資料本來就沒被改過。 */
    fun discardOnlineFactAction(clientMutationId: String): Boolean = factActions.discard(clientMutationId) != null

    /**
     * 把 4 秒窗已經過了的事實動作送出去。回傳還要等多久與成功／被拒的清單，
     * 呼叫端（資料入口）拿被拒的案子補拉，以雲端為準。
     */
    suspend fun flushOnlineFactActions(): OnlineFactFlush {
        val due = factActions.due(clock.nowMs()).map { it.clientMutationId }
        val applied = mutableListOf<OnlineFactAction>()
        val rejected = mutableListOf<OnlineFactAction>()
        val refreshDealIds = linkedSetOf<String>()
        for (clientMutationId in due) {
            val action = factActions.byId(clientMutationId) ?: continue
            if (action.phase != OnlineActionPhase.WAITING_UNDO && action.phase != OnlineActionPhase.WAITING_RETRY) continue
            if (!factActions.beginSend(clientMutationId)) continue
            when (sendFactAction(action).outcome) {
                OnlineSendOutcome.APPLIED -> applied += action
                // 同一個 id 重試仍被拒：到此為止，畫面回到雲端內容（要補拉）。
                OnlineSendOutcome.FINALIZED -> if (action.dealId.isNotBlank()) refreshDealIds += action.dealId
                // 雲端說這一筆還在處理：下一個時間點已經排好了。
                OnlineSendOutcome.RETRY_LATER -> Unit
                OnlineSendOutcome.FAILED -> {
                    val failed = factActions.byId(clientMutationId)?.takeIf { it.phase == OnlineActionPhase.FAILED }
                    if (failed != null) {
                        rejected += failed
                        if (failed.needsRefresh && failed.dealId.isNotBlank()) refreshDealIds += failed.dealId
                    }
                }
            }
        }
        return OnlineFactFlush(factActions.earliestDueInMs(), applied, rejected, refreshDealIds)
    }

    /** 使用者按重試：同一個 client_mutation_id 再送一次，雲端只會生效一次。 */
    suspend fun retryOnlineFactAction(clientMutationId: String): FactRetry {
        factActions.byId(clientMutationId)
            ?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return FactRetry.GONE
        val sent = retryOnlineAction(
            online = factActions,
            clientMutationId = clientMutationId,
            markRefreshNeeded = {},
            refreshIfMarkedAndIdle = {},
            mustRestart = { false },
            resendSameId = { current -> sendFactAction(current) },
            restart = { false },
        )
        if (sent) return FactRetry.APPLIED
        val left = factActions.byId(clientMutationId)
        return if (left == null || left.needsRefresh) FactRetry.REJECTED else FactRetry.STILL_FAILED
    }

    /**
     * 送出一次；雲端收下才把那一筆事實寫回本機（確認時間與新版本都以回執為準）。
     * base 用這一刻的本機版號：動作以「最後要的狀態」判斷，雲端已經到了就不算衝突。
     */
    private suspend fun sendFactAction(action: OnlineFactAction): OnlineSendResult {
        val fact = localFact(action.factId)
        if (fact == null) {
            factActions.forget(action)
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        }
        val builder = BrandFactAction.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(fact.workspaceId)
                    .setClientMutationId(action.clientMutationId)
                    .setEntityId(action.factId)
                    .setBaseRevision(fact.revision),
            )
            .setKind(
                if (action.kind == FactActionKind.PROMOTE) {
                    BrandFactActionKind.BRAND_FACT_ACTION_KIND_PROMOTE_TO_CONFIRMED
                } else {
                    BrandFactActionKind.BRAND_FACT_ACTION_KIND_SNOOZE
                },
            )
        if (action.kind == FactActionKind.SNOOZE) {
            action.laterUntilMs?.let { builder.setLaterUntil(timestampFromEpochMillis(it)) }
        }
        var result: BrandFactMutationResult? = null
        val sent = sendOnlineAction(action, factActions) {
            api.factAction(action.factId, ProtoJson.write(builder.build())).also { result = it }.receipt
        }
        if (sent.outcome != OnlineSendOutcome.APPLIED) return sent
        val applied = result
        if (applied == null) {
            // 雲端說收下卻沒有回執：當成斷線，回原狀等重試（同一個 id 重送只會生效一次）。
            factActions.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        }
        vault.saveBrandFactEverywhere(applied.fact)
        factActions.forget(action)
        return sent
    }

    private fun snoozeKey(draftId: String) = "deal_snooze:$draftId"

    companion object {
        const val MAX_SHORT_NAME_CHARS = DealShortNameRules.MAX_CHARS
    }
}
