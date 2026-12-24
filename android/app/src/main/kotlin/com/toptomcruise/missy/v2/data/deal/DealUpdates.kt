package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.ApplyDealUpdateRequest
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.CreateDealUpdateRequest
import com.toptomcruise.missy.v2.DealUpdateApplyResult
import com.toptomcruise.missy.v2.DealUpdateApplySkipReason
import com.toptomcruise.missy.v2.DealUpdateItem
import com.toptomcruise.missy.v2.DealUpdateStatus
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineActionRecord
import com.toptomcruise.missy.v2.data.draft.OnlineSendOutcome
import com.toptomcruise.missy.v2.data.draft.OnlineSendResult
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.retryOnlineAction
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import java.security.MessageDigest

/** 更新狀況送出失敗的分類；畫面只翻成白話，不帶原文或建議內容。 */
enum class DealUpdateFailure { NETWORK, TIMEOUT, UPSTREAM, EXPIRED, REJECTED, QUOTA, OTHER }

sealed interface DealUpdateSubmitResult {
    data class Suggested(val suggestion: DealUpdateSuggestion) : DealUpdateSubmitResult
    data object NoSuggestion : DealUpdateSubmitResult
    data class Failed(val failure: DealUpdateFailure) : DealUpdateSubmitResult
}

/**
 * 送出編號綁定那一段文字（票 #224；#61 規則）：同一段重試／回應遺失重送拿到同一個編號，
 * 改字一定換編號；過期或已成功一次之後由畫面把 epoch 加一，同一段文字再送就是新的編號。
 */
internal fun dealUpdateRequestId(
    workspaceId: String,
    dealId: String,
    text: String,
    epoch: Int = 0,
    session: String = "",
): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest("$workspaceId\n$dealId\n$text\n$epoch\n$session".toByteArray(Charsets.UTF_8))
    val hex = digest.take(16).joinToString("") { byte ->
        (byte.toInt() and 0xFF).toString(16).padStart(2, '0')
    }
    return "cm_su_$hex"
}

enum class DealUpdateOverlayKind { ADD_FACT, REPLACE_FACT, CLOSE_TODO, ADD_TODO, ANSWER_PENDING, UPDATE_TODO, REVISE_LETTER, RENAME_BRAND, SET_EXPECTED_CLOSE, SET_PROGRESS }

/** 尚未送出成功、先照使用者動作顯示的建議項目（送出前不改本機資料）。 */
data class DealUpdateOverlayItem(
    val suggestionId: String,
    val index: Int,
    val kind: DealUpdateOverlayKind,
    val targetId: String,
    val text: String,
    val quote: String,
    val baseRevision: Long,
    val timeMs: Long,
    val dueDate: String = "",
)

/** 套用中的項目與上次沒套用的清單一起讀出來，畫面不會拿到不同時點的兩份（票 #328）。 */
data class DealUpdateOverlay(
    val pending: List<DealUpdateOverlayItem>,
    val freshClosedTodoIds: Set<String>,
    val skipped: List<DealUpdateSkippedItem>,
)

data class DealUpdateSkippedItem(
    val kind: DealUpdateOverlayKind,
    val targetId: String,
    val quote: String,
    val reason: DealUpdateApplySkipReason,
)

data class StatusApplyUndo(val dealId: String, val suggestionId: String)
data class StatusApplyFlush(val earliestDueInMs: Long? = null)
enum class StatusApplyRetry { APPLIED, STILL_FAILED, REJECTED, GONE }

/** 一筆按完成後的套用：4 秒復原窗內只存在記憶體與畫面，過了才送 #223 的 apply。 */
data class StatusApplyAction(
    override val clientMutationId: String,
    val suggestionId: String,
    val dealId: String,
    val workspaceId: String,
    val suggestion: DealUpdateSuggestion,
    override val phase: OnlineActionPhase,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    override val needsRefresh: Boolean = false,
    override val retried: Boolean = false,
    /** 推進清單（票 #413）：只有列出的那幾項會套用。 */
    val progressIndexes: List<Int> = emptyList(),
) : OnlineActionRecord<StatusApplyAction> {
    override val entityId: String get() = suggestionId
    override val draftId: String get() = dealId
    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): StatusApplyAction = copy(
        phase = phase,
        rejection = rejection,
        needsRefresh = needsRefresh,
        retried = retried,
        notBefore = notBefore,
    )

    val showsTarget: Boolean
        get() = phase == OnlineActionPhase.WAITING_UNDO || phase == OnlineActionPhase.SENDING ||
            phase == OnlineActionPhase.WAITING_RETRY
    val closeTargets: List<String>
        get() = suggestion.itemsList.mapNotNull { if (it.hasCloseTodo()) it.closeTodo.todoId else null }
}

/**
 * 更新狀況的資料入口（票 #224）：只存在記憶體、不寫離線佇列，也不先動案情。
 * 建立建議與清單補拉都走雲端；同一段文字的並行送出共用同一個請求與結果。
 */
internal class DealUpdates(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val ids: ClientIds,
    private val onChanged: () -> Unit,
    private val schedule: (Long) -> Unit = {},
    private val onNotice: (String) -> Unit = {},
) {
    private val lock = Any()
    private val suggestionsByDeal = LinkedHashMap<String, MutableList<DealUpdateSuggestion>>()
    private val inFlightCreates = HashMap<String, CompletableDeferred<DealUpdateSubmitResult>>()
    /** 每次建立／清掉建議或發清單補拉都 +1：慢回來的舊清單不可蓋掉較新的建議。 */
    private val generations = HashMap<String, Long>()
    private val applyActions = OnlineActionEngine<StatusApplyAction>(clock, schedule, onChanged)
    private val freshClosedTodoIds = LinkedHashSet<String>()
    private val skippedByDeal = LinkedHashMap<String, List<DealUpdateSkippedItem>>()

    fun suggestions(dealId: String): List<DealUpdateSuggestion> =
        synchronized(lock) { suggestionsByDeal[dealId]?.toList().orEmpty() }

    fun visibleSuggestions(dealId: String): List<DealUpdateSuggestion> =
        suggestions(dealId).filter { applyActions.current(it.suggestionId)?.showsTarget != true }

    fun applyActive(suggestionId: String): Boolean = applyActions.current(suggestionId)?.showsTarget == true

    fun hasActiveApply(dealId: String): Boolean = applyActions.all(dealId).any { it.showsTarget }

    fun applySync(suggestionId: String): MutationSyncUi? {
        val action = applyActions.current(suggestionId) ?: return null
        return when (action.phase) {
            OnlineActionPhase.WAITING_UNDO -> null
            OnlineActionPhase.SENDING, OnlineActionPhase.WAITING_RETRY ->
                MutationSyncUi(MutationSyncState.WAITING, onlineAction = true)
            OnlineActionPhase.FAILED -> MutationSyncUi(
                state = MutationSyncState.REJECTED,
                clientMutationId = action.clientMutationId,
                rejection = action.rejection,
                onlineAction = true,
            )
        }
    }

    fun hasApply(clientMutationId: String): Boolean = applyActions.byId(clientMutationId) != null

    fun skipped(dealId: String): List<DealUpdateSkippedItem> = synchronized(lock) { skippedByDeal[dealId].orEmpty() }

    fun overlay(dealId: String): DealUpdateOverlay = applyActions.locked {
        val skippedNow = skipped(dealId)
        val fresh = synchronized(lock) { freshClosedTodoIds.toSet() }
        val pending = mutableListOf<DealUpdateOverlayItem>()
        for (action in applyActions.all(dealId).filter { it.showsTarget }) {
            val timeMs = if (action.suggestion.hasCreatedAt()) action.suggestion.createdAt.toEpochMs() else clock.nowMs()
            action.suggestion.itemsList.forEachIndexed { index, item ->
                when {
                    item.hasAddFact() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.ADD_FACT, "",
                        item.addFact.text, item.addFact.quote, 0, timeMs,
                    )
                    item.hasReplaceFact() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.REPLACE_FACT, item.replaceFact.factId,
                        item.replaceFact.text, item.replaceFact.quote, item.replaceFact.baseRevision, timeMs,
                    )
                    item.hasCloseTodo() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.CLOSE_TODO, item.closeTodo.todoId,
                        "", item.closeTodo.quote, item.closeTodo.baseRevision, timeMs,
                    )
                    item.hasAddTodo() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.ADD_TODO, "",
                        item.addTodo.text, item.addTodo.quote, 0, timeMs, item.addTodo.dueDate,
                    )
                    item.hasAnswerPending() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.ANSWER_PENDING, item.answerPending.pendingId,
                        item.answerPending.answer, item.answerPending.quote, 0, timeMs,
                    )
                    item.hasUpdateTodo() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.UPDATE_TODO, item.updateTodo.todoId,
                        item.updateTodo.text, item.updateTodo.quote, 0, timeMs, item.updateTodo.dueDate,
                    )
                    item.hasReviseLetter() -> Unit
                    item.hasRenameBrand() -> Unit
                    // 推進清單等雲端回來才改，畫面不先顯示。
                    item.hasSetProgress() -> Unit
                    item.hasSetExpectedClose() -> pending += DealUpdateOverlayItem(
                        action.suggestionId, index, DealUpdateOverlayKind.SET_EXPECTED_CLOSE, "",
                        item.setExpectedClose.date, item.setExpectedClose.quote, item.setExpectedClose.baseRevision, timeMs,
                    )
                }
            }
        }
        DealUpdateOverlay(pending, fresh, skippedNow)
    }

    fun startApply(suggestionId: String, onlineNow: Boolean, progressIndexes: List<Int> = emptyList()): String? {
        if (!onlineNow) return null
        val found = synchronized(lock) {
            suggestionsByDeal.entries.firstOrNull { (_, list) -> list.any { it.suggestionId == suggestionId } }
        } ?: return null
        // 先讀資料庫再進引擎鎖（票 #322）；這個值只拿來填欄位，不影響收不收。
        val cachedWorkspaceId = vault.deal(found.key)?.workspaceId.orEmpty()
        val action = applyActions.locked {
            if (applyActions.current(suggestionId) != null) return@locked null
            val suggestion = found.value.first { it.suggestionId == suggestionId }
            val workspaceId = suggestion.workspaceId.ifBlank { cachedWorkspaceId }
            val started = StatusApplyAction(
                clientMutationId = ids.nextClientMutationId(),
                suggestionId = suggestionId,
                dealId = found.key,
                workspaceId = workspaceId,
                suggestion = suggestion,
                phase = OnlineActionPhase.WAITING_UNDO,
                notBefore = clock.nowMs() + UndoWindow.WINDOW_MS,
                progressIndexes = progressIndexes,
            )
            applyActions.start(started)
            synchronized(lock) {
                freshClosedTodoIds += started.closeTargets
                skippedByDeal.remove(found.key)
            }
            started
        } ?: return null
        onChanged()
        return action.clientMutationId
    }

    fun undoApply(clientMutationId: String): StatusApplyUndo? {
        val undone = applyActions.undo(clientMutationId) ?: return null
        synchronized(lock) { freshClosedTodoIds.removeAll(undone.closeTargets.toSet()) }
        onChanged()
        return StatusApplyUndo(undone.dealId, undone.suggestionId)
    }

    fun discardApply(clientMutationId: String): Boolean {
        val discarded = applyActions.discard(clientMutationId) ?: return false
        synchronized(lock) { freshClosedTodoIds.removeAll(discarded.closeTargets.toSet()) }
        onChanged()
        return true
    }

    fun consumeStamp(todoId: String): Boolean {
        val removed = synchronized(lock) { freshClosedTodoIds.remove(todoId) }
        if (removed) onChanged()
        return removed
    }

    suspend fun retryApply(clientMutationId: String): StatusApplyRetry {
        applyActions.byId(clientMutationId)?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return StatusApplyRetry.GONE
        val sent = retryOnlineAction(
            online = applyActions,
            clientMutationId = clientMutationId,
            markRefreshNeeded = {},
            refreshIfMarkedAndIdle = {},
            mustRestart = { false },
            resendSameId = { current -> sendApply(current.patched(retried = true)) },
            restart = { false },
            onSending = { action -> synchronized(lock) { freshClosedTodoIds += action.closeTargets } },
        )
        if (sent) return StatusApplyRetry.APPLIED
        val left = applyActions.byId(clientMutationId)
        return if (left == null) StatusApplyRetry.REJECTED else StatusApplyRetry.STILL_FAILED
    }

    fun expireUndoWindows(): List<String> = applyActions.expireUndoWindows()

    suspend fun flushApplies(): StatusApplyFlush {
        val due = applyActions.due(clock.nowMs()).map { it.clientMutationId }
        for (clientMutationId in due) {
            val action = applyActions.byId(clientMutationId) ?: continue
            if (action.phase != OnlineActionPhase.WAITING_UNDO && action.phase != OnlineActionPhase.WAITING_RETRY) continue
            if (!applyActions.beginSend(clientMutationId)) continue
            sendApply(action)
        }
        return StatusApplyFlush(applyActions.earliestDueInMs())
    }

    private suspend fun sendApply(action: StatusApplyAction): OnlineSendResult {
        val mutation = MutationRef.newBuilder()
            .setWorkspaceId(action.workspaceId)
            .setClientMutationId(action.clientMutationId)
            .setEntityId(action.suggestionId)
            .setBaseRevision(0)
            .build()
        val body = ProtoJson.write(
            ApplyDealUpdateRequest.newBuilder().setMutation(mutation).addAllProgressIndexes(action.progressIndexes).build(),
        )
        var result: DealUpdateApplyResult? = null
        val receipt = try {
            api.applyDealUpdate(action.dealId, action.suggestionId, body).also { result = it }.receipt
        } catch (cancelled: CancellationException) {
            applyActions.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            throw cancelled
        } catch (error: ApiException) {
            if (error.isUnauthorized) {
                applyActions.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
                throw error
            }
            if (error.code == "expired" || error.status == 410) {
                forgetSuggestion(action.dealId, action.suggestionId)
                synchronized(lock) { freshClosedTodoIds.removeAll(action.closeTargets.toSet()) }
                applyActions.forget(action)
                onNotice("這筆更新已過期，請重新送出")
                onChanged()
                return OnlineSendResult(OnlineSendOutcome.FINALIZED)
            }
            if (error.isProcessing) {
                val settled = applyActions.retryLater(action.clientMutationId, error.retryAfterMs)
                return if (settled?.phase == OnlineActionPhase.FAILED) {
                    OnlineSendResult(OnlineSendOutcome.FAILED)
                } else {
                    OnlineSendResult(OnlineSendOutcome.RETRY_LATER)
                }
            }
            if (action.retried && !error.retryable) {
                applyActions.forget(action)
                return OnlineSendResult(OnlineSendOutcome.FINALIZED)
            }
            applyActions.fail(
                action.clientMutationId,
                if (error.retryable) MutationRejection.OTHER else MutationRejection.of(error.code),
                needsRefresh = !error.retryable,
            )
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        } catch (_: Exception) {
            applyActions.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        }
        val applied = result
        if (receipt == null || applied == null) {
            applyActions.fail(action.clientMutationId, MutationRejection.OTHER, needsRefresh = false)
            return OnlineSendResult(OnlineSendOutcome.FAILED)
        }
        vault.applyDealUpdateResult(action.dealId, applied)
        forgetSuggestion(action.dealId, action.suggestionId)
        val appliedClose = applied.itemsList.filter { it.applied }.mapNotNull { itemResult ->
            itemOf(itemResult, action)?.takeIf { it.hasCloseTodo() }?.closeTodo?.todoId
        }.toSet()
        // 寫「沒套用」清單與撤掉套用中項目是同一步，overlay() 只會看到前或後（票 #328）。
        applyActions.locked {
            synchronized(lock) {
                // 蓋過 800ms 章並收成收據後，套用成功回來不可再把已套用的項目塞回 freshClosedTodoIds 重蓋第二次章；
                // 只清掉這次沒套用的目標，有套用的留在原狀（還沒被 consumeStamp 消費的就繼續蓋到 800ms）。
                freshClosedTodoIds.removeAll(action.closeTargets.toSet() - appliedClose)
                skippedByDeal[action.dealId] = applied.itemsList.mapNotNull { itemResult ->
                    // 自己選「留目前」的不算沒套用。
                    if (itemResult.applied || itemResult.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_NOT_CHOSEN) {
                        return@mapNotNull null
                    }
                    val item = itemOf(itemResult, action) ?: return@mapNotNull null
                    val kind: DealUpdateOverlayKind
                    val targetId: String
                    val quote: String
                    when {
                        item.hasReplaceFact() -> {
                            kind = DealUpdateOverlayKind.REPLACE_FACT
                            targetId = item.replaceFact.factId
                            quote = item.replaceFact.quote
                        }
                        item.hasCloseTodo() -> {
                            kind = DealUpdateOverlayKind.CLOSE_TODO
                            targetId = item.closeTodo.todoId
                            quote = item.closeTodo.quote
                        }
                        item.hasAddTodo() -> {
                            kind = DealUpdateOverlayKind.ADD_TODO
                            targetId = ""
                            quote = item.addTodo.quote
                        }
                        item.hasAnswerPending() -> {
                            kind = DealUpdateOverlayKind.ANSWER_PENDING
                            targetId = item.answerPending.pendingId
                            quote = item.answerPending.quote
                        }
                        item.hasUpdateTodo() -> {
                            kind = DealUpdateOverlayKind.UPDATE_TODO
                            targetId = item.updateTodo.todoId
                            quote = item.updateTodo.quote
                        }
                        item.hasReviseLetter() -> {
                            kind = DealUpdateOverlayKind.REVISE_LETTER
                            targetId = item.reviseLetter.letterId
                            quote = item.reviseLetter.quote
                        }
                        item.hasRenameBrand() -> {
                            kind = DealUpdateOverlayKind.RENAME_BRAND
                            targetId = item.renameBrand.brandId
                            quote = item.renameBrand.quote
                        }
                        item.hasSetExpectedClose() -> {
                            kind = DealUpdateOverlayKind.SET_EXPECTED_CLOSE
                            targetId = ""
                            quote = item.setExpectedClose.quote
                        }
                        item.hasSetProgress() -> {
                            kind = DealUpdateOverlayKind.SET_PROGRESS
                            targetId = item.setProgress.itemId
                            quote = item.setProgress.quote
                        }
                        else -> {
                            kind = DealUpdateOverlayKind.ADD_FACT
                            targetId = ""
                            quote = item.addFact.quote
                        }
                    }
                    DealUpdateSkippedItem(kind, targetId, quote, itemResult.reason)
                }
            }
            applyActions.forget(action)
        }
        onChanged()
        return OnlineSendResult(OnlineSendOutcome.APPLIED, receipt)
    }

    private fun itemOf(
        result: com.toptomcruise.missy.v2.DealUpdateApplyItemResult,
        action: StatusApplyAction,
    ): DealUpdateItem? = if (result.hasItem()) result.item else action.suggestion.itemsList.getOrNull(result.index)

    private fun forgetSuggestion(dealId: String, suggestionId: String) {
        synchronized(lock) {
            suggestionsByDeal[dealId]?.removeAll { it.suggestionId == suggestionId }
            generations[dealId] = (generations[dealId] ?: 0L) + 1
        }
    }

    suspend fun submit(dealId: String, text: String, requestId: String): DealUpdateSubmitResult {
        val (pending, owner) = synchronized(lock) {
            val existing = inFlightCreates[requestId]
            if (existing != null) {
                existing to false
            } else {
                CompletableDeferred<DealUpdateSubmitResult>().also { inFlightCreates[requestId] = it } to true
            }
        }
        if (!owner) return pending.await()
        val result = try {
            callCreate(dealId, text, requestId)
        } catch (cancelled: CancellationException) {
            synchronized(lock) { inFlightCreates.remove(requestId) }
            pending.cancel(cancelled)
            throw cancelled
        } catch (_: Throwable) {
            DealUpdateSubmitResult.Failed(DealUpdateFailure.OTHER)
        }
        synchronized(lock) { inFlightCreates.remove(requestId) }
        pending.complete(result)
        return result
    }

    private suspend fun callCreate(dealId: String, text: String, requestId: String): DealUpdateSubmitResult {
        val body = ProtoJson.write(
            CreateDealUpdateRequest.newBuilder()
                .setText(text)
                .setClientMutationId(requestId)
                .build(),
        )
        return try {
            val suggestion = api.createDealUpdate(dealId, body)
            if (suggestion.status == DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING && suggestion.itemsCount > 0) {
                synchronized(lock) {
                    val list = suggestionsByDeal.getOrPut(dealId) { mutableListOf() }
                    list.removeAll { it.suggestionId == suggestion.suggestionId }
                    list.add(0, suggestion)
                    skippedByDeal.remove(dealId)
                    generations[dealId] = (generations[dealId] ?: 0L) + 1
                }
                onChanged()
                DealUpdateSubmitResult.Suggested(suggestion)
            } else {
                DealUpdateSubmitResult.NoSuggestion
            }
        } catch (error: ApiException) {
            DealUpdateSubmitResult.Failed(failureOf(error))
        }
    }

    private fun failureOf(error: ApiException): DealUpdateFailure = when {
        error.code == "expired" || error.status == 410 -> DealUpdateFailure.EXPIRED
        error.isTimeout -> DealUpdateFailure.TIMEOUT
        error.code == ApiException.CODE_NETWORK || error.status == 0 -> DealUpdateFailure.NETWORK
        error.isQuota -> DealUpdateFailure.QUOTA
        error.status == 400 -> DealUpdateFailure.REJECTED
        error.status >= 500 || error.code == "upstream_unavailable" || error.code == "internal" -> DealUpdateFailure.UPSTREAM
        else -> DealUpdateFailure.OTHER
    }

    suspend fun refresh(dealId: String): Boolean = try {
        val generation = synchronized(lock) {
            val next = (generations[dealId] ?: 0L) + 1
            generations[dealId] = next
            next
        }
        val list = api.listDealUpdates(dealId)
        val pending = list.suggestionsList.filter {
            it.status == DealUpdateStatus.DEAL_UPDATE_STATUS_PENDING && it.itemsCount > 0
        }
        val applied = synchronized(lock) {
            if (generations[dealId] != generation) {
                false
            } else {
                suggestionsByDeal[dealId] = pending.toMutableList()
                true
            }
        }
        if (applied) onChanged()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }
}
