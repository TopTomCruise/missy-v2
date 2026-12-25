package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.GenerateImportOpportunitiesRequest
import com.toptomcruise.missy.v2.ImportOpportunity
import com.toptomcruise.missy.v2.ImportOpportunityAction
import com.toptomcruise.missy.v2.ImportOpportunityActionKind
import com.toptomcruise.missy.v2.ImportOpportunityList
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.SuppressionReason
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineActionRecord
import com.toptomcruise.missy.v2.data.draft.OnlineSendOutcome
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.sendOnlineAction
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex

/** 票 #444：右滑採用、左滑稍後、按鈕移除。 */
enum class OpportunityActionKind { ADOPT, SNOOZE, REMOVE }

data class OpportunityAction(
    override val clientMutationId: String,
    val item: ImportOpportunity,
    val workspaceId: String,
    val kind: OpportunityActionKind,
    val removalReason: SuppressionReason? = null,
    override val phase: OnlineActionPhase = OnlineActionPhase.WAITING_UNDO,
    override val notBefore: Long,
    override val rejection: MutationRejection? = null,
    override val needsRefresh: Boolean = false,
    override val retried: Boolean = false,
) : OnlineActionRecord<OpportunityAction> {
    override val entityId: String get() = item.opportunityId
    override val draftId: String get() = ""

    override fun patched(
        phase: OnlineActionPhase,
        rejection: MutationRejection?,
        needsRefresh: Boolean,
        retried: Boolean,
        notBefore: Long,
    ): OpportunityAction = copy(phase = phase, rejection = rejection, needsRefresh = needsRefresh, retried = retried, notBefore = notBefore)
}

/** 畫面上一張「近期有機會」建議卡。 */
data class ImportOpportunityCardUi(
    val opportunityId: String,
    val dealId: String,
    val brandId: String,
    val brandName: String,
    val dealName: String,
    val suggestedStage: DealPhase,
    val nextStep: String,
    val dueDate: String,
    val quote: String,
    val failedId: String? = null,
)

/** 匯入完成後整理建議的進度。 */
sealed interface OpportunityLoadState {
    data object Idle : OpportunityLoadState
    data object Loading : OpportunityLoadState
    data object Ready : OpportunityLoadState
    data class Failed(val message: String) : OpportunityLoadState
}

/**
 * 票 #444：匯入名單完成後的「近期有機會」建議。
 * 採用走既有的改階段與加待辦端點，不另做一套；
 * 右滑／左滑／移除都跟「今天先追」一樣經過 4 秒復原窗與 OnlineActionEngine。
 */
class ImportOpportunityCoordinator(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock,
    private val ids: ClientIds,
    schedule: (Long) -> Unit,
    private val changeStage: suspend (workspaceId: String, dealId: String, stage: DealPhase, baseRevision: Long, clientMutationId: String) -> DealWriteResult,
    private val addTodo: suspend (workspaceId: String, dealId: String, text: String, dueDate: String, clientMutationId: String) -> Unit,
) {
    private val changes = MutableStateFlow(0L)
    val revision: StateFlow<Long> = changes.asStateFlow()

    private val _loadState = MutableStateFlow<OpportunityLoadState>(OpportunityLoadState.Idle)
    val loadState: StateFlow<OpportunityLoadState> = _loadState.asStateFlow()

    private val engine = OnlineActionEngine<OpportunityAction>(clock, schedule, ::changed)
    private val fetching = Mutex()

    @Volatile
    private var fetchedAtMs: Long? = null

    @Volatile
    private var lastRequest: GenerateImportOpportunitiesRequest? = null

    private fun changed() {
        changes.update { it + 1 }
    }

    fun stale(): Boolean = fetchedAtMs.let { it == null || clock.nowMs() - it >= REFRESH_AFTER_MS }

    /** 匯入完成後請雲端替這次的商機整理建議；失敗不影響匯入本身完成。 */
    suspend fun generate(request: GenerateImportOpportunitiesRequest): Boolean {
        lastRequest = request
        _loadState.value = OpportunityLoadState.Loading
        return try {
            val list = api.generateImportOpportunities(request)
            store(list)
            fetchedAtMs = clock.nowMs()
            _loadState.value = OpportunityLoadState.Ready
            true
        } catch (cancelled: CancellationException) {
            _loadState.value = OpportunityLoadState.Idle
            throw cancelled
        } catch (_: Exception) {
            _loadState.value = OpportunityLoadState.Failed(RETRY_LATER)
            false
        }
    }

    suspend fun retryGenerate(): Boolean = lastRequest?.let { generate(it) } ?: false

    fun clearLoadState() {
        _loadState.value = OpportunityLoadState.Idle
    }

    suspend fun refresh() {
        if (!fetching.tryLock()) return
        try {
            fetchedAtMs = clock.nowMs()
            store(api.importOpportunities())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 下次過了間隔再試
        } finally {
            fetching.unlock()
        }
    }

    private fun store(list: ImportOpportunityList) {
        val clean = list.toBuilder().clearItems()
            .addAllItems(list.itemsList.filterNot { MASK_TOKEN.containsMatchIn(it.quote) || MASK_TOKEN.containsMatchIn(it.nextStep) })
            .build()
        val json = ProtoJson.write(clean)
        if (json == vault.setting(KEY)) return
        vault.setSetting(KEY, json)
        changed()
    }

    /** 商機被復原收回：立刻拿掉它底下的建議卡，不等 5 分鐘重新整理。 */
    fun forgetDeal(dealId: String) {
        val list = cached() ?: return
        val kept = list.itemsList.filterNot { it.dealId == dealId }
        if (kept.size == list.itemsCount) return
        fetchedAtMs = null
        store(list.toBuilder().clearItems().addAllItems(kept).build())
    }

    private fun cached(): ImportOpportunityList? {
        val json = vault.setting(KEY) ?: return null
        return runCatching {
            ImportOpportunityList.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
        }.getOrNull()
    }

    /** 過期、商機已結束、已經在今天先追的品牌、以及正在送出的卡片都不顯示。 */
    fun snapshot(briefBrandIds: Set<String>): List<ImportOpportunityCardUi> {
        val list = cached() ?: return emptyList()
        val nowMs = clock.nowMs()
        val seenBrands = briefBrandIds.toMutableSet()
        return list.itemsList.mapNotNull { item ->
            val action = engine.current(item.opportunityId)
            val failed = action?.phase == OnlineActionPhase.FAILED
            if (action != null && !failed) return@mapNotNull null
            if (expired(item.expiresAt, nowMs)) return@mapNotNull null
            if (MASK_TOKEN.containsMatchIn(item.quote) || MASK_TOKEN.containsMatchIn(item.nextStep)) return@mapNotNull null
            if (vault.deal(item.dealId)?.stage in CLOSED_STAGES) return@mapNotNull null
            if (!seenBrands.add(item.brandId)) return@mapNotNull null
            val stage = item.suggestedStage.takeUnless { it == DealStage.DEAL_STAGE_UNSPECIFIED || it in CLOSED_STAGES }?.toPhase()
                ?: DealPhase.PROSPECT
            ImportOpportunityCardUi(
                opportunityId = item.opportunityId,
                dealId = item.dealId,
                brandId = item.brandId,
                brandName = item.brandName,
                dealName = item.dealName,
                suggestedStage = stage,
                nextStep = item.nextStep,
                dueDate = item.dueDate,
                quote = item.quote,
                failedId = action?.clientMutationId,
            )
        }.take(MAX_CARDS)
    }

    fun start(opportunityId: String, kind: OpportunityActionKind): String? {
        val list = cached() ?: return null
        val item = list.itemsList.firstOrNull { it.opportunityId == opportunityId } ?: return null
        return engine.locked {
            if (engine.busy(opportunityId)) return@locked null
            val action = OpportunityAction(
                clientMutationId = ids.nextClientMutationId(),
                item = item,
                workspaceId = list.workspaceId,
                kind = kind,
                notBefore = clock.nowMs() + UndoWindow.WINDOW_MS,
            )
            engine.start(action)
            action.clientMutationId
        }
    }

    fun undo(clientMutationId: String): Boolean = engine.undo(clientMutationId) != null

    fun setRemovalReason(clientMutationId: String, reason: SuppressionReason): Boolean = engine.locked {
        val action = engine.byId(clientMutationId)
        if (action == null || action.kind != OpportunityActionKind.REMOVE || action.phase != OnlineActionPhase.WAITING_UNDO) {
            return@locked false
        }
        engine.put(action.copy(removalReason = reason))
        true
    }

    fun expireUndoWindows(): List<String> = engine.expireUndoWindows()

    suspend fun flush(): Long? {
        for (action in engine.due(clock.nowMs())) {
            if (engine.beginSend(action.clientMutationId)) send(action)
        }
        return engine.earliestDueInMs()
    }

    suspend fun retry(clientMutationId: String) {
        val action = engine.byId(clientMutationId)?.takeIf { it.phase == OnlineActionPhase.FAILED } ?: return
        if (engine.beginSend(clientMutationId, retried = true)) send(action.copy(retried = true))
    }

    private suspend fun send(action: OpportunityAction) {
        val result = sendOnlineAction(action, engine) {
            if (action.kind == OpportunityActionKind.ADOPT) {
                adopt(action)
            }
            api.importOpportunityAction(action.item.opportunityId, body(action))
        }
        when (result.outcome) {
            OnlineSendOutcome.APPLIED -> {
                settle(action.item.opportunityId)
                engine.forget(action)
            }
            OnlineSendOutcome.FAILED, OnlineSendOutcome.FINALIZED -> {
                if (engine.current(action.item.opportunityId)?.needsRefresh == true) {
                    fetchedAtMs = null
                    refresh()
                }
            }
            OnlineSendOutcome.RETRY_LATER -> Unit
        }
    }

    /** 採用走既有的改階段與加待辦動作；固定 id 讓重試不會重複寫。 */
    private suspend fun adopt(action: OpportunityAction) {
        val item = action.item
        val deal = vault.deal(item.dealId)
        val targetStage = item.suggestedStage
        if (deal != null && deal.stage !in CLOSED_STAGES && targetStage !in CLOSED_STAGES &&
            targetStage != DealStage.DEAL_STAGE_UNSPECIFIED && deal.stage != targetStage
        ) {
            val result = changeStage(
                action.workspaceId,
                item.dealId,
                targetStage.toPhase(),
                deal.revision,
                "imp_opp_stg:${item.opportunityId}",
            )
            when (result) {
                is DealWriteResult.Saved -> Unit
                is DealWriteResult.Conflict -> if (result.latest.stage != targetStage) {
                    throw ApiException("conflict", 409, DealWriteResult.STAGE_FAILED)
                }
                is DealWriteResult.Failed -> throw ApiException(ApiException.CODE_NETWORK, 0, result.message)
            }
        }
        addTodo(action.workspaceId, item.dealId, item.nextStep, item.dueDate, "imp_opp_td:${item.opportunityId}")
    }

    private fun settle(opportunityId: String) {
        fetchedAtMs = null
        val list = cached() ?: return
        store(list.toBuilder().clearItems().addAllItems(list.itemsList.filter { it.opportunityId != opportunityId }).build())
    }

    private fun body(action: OpportunityAction): String {
        val kind = when (action.kind) {
            OpportunityActionKind.ADOPT -> ImportOpportunityActionKind.IMPORT_OPPORTUNITY_ACTION_KIND_ADOPT
            OpportunityActionKind.SNOOZE -> ImportOpportunityActionKind.IMPORT_OPPORTUNITY_ACTION_KIND_SNOOZE
            OpportunityActionKind.REMOVE -> ImportOpportunityActionKind.IMPORT_OPPORTUNITY_ACTION_KIND_REMOVE
        }
        val builder = ImportOpportunityAction.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(action.workspaceId)
                    .setClientMutationId(action.clientMutationId)
                    .setEntityId(action.item.opportunityId),
            )
            .setKind(kind)
        action.removalReason?.let { builder.setRemovalReason(it) }
        return ProtoJson.write(builder.build())
    }

    private fun expired(expiresAt: String, nowMs: Long): Boolean {
        if (expiresAt.isBlank()) return false
        val ms = runCatching { Instant.parse(expiresAt).toEpochMilli() }.getOrNull() ?: return false
        return ms <= nowMs
    }

    companion object {
        const val RETRY_LATER = "建議晚點再試"
        private const val KEY = "import_opportunities"
        private const val MAX_CARDS = 5
        private const val REFRESH_AFTER_MS = 5 * 60_000L
        private val MASK_TOKEN = Regex("〔(?:電話|號碼)\\d+〕")
        private val CLOSED_STAGES = setOf(DealStage.DEAL_STAGE_WON, DealStage.DEAL_STAGE_LOST)
    }
}
