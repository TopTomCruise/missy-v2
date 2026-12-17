package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.AssignDraft
import com.toptomcruise.missy.v2.AssignDraftBrand
import com.toptomcruise.missy.v2.BrandAssignmentResult
import com.toptomcruise.missy.v2.BrandAssignmentTarget
import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMutationResult
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAssignmentTarget
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.draft.ClientIds
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.OnlineActionEngine
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineSendOutcome
import com.toptomcruise.missy.v2.data.draft.OnlineSendResult
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.retryOnlineAction
import com.toptomcruise.missy.v2.data.draft.sendOnlineAction
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.ZoneId
import java.util.UUID

/**
 * 歸案與案子快取的唯一資料入口。契約型別全部用 contract/gen/kotlin 的生成碼
 * （Deal／DealList／DealSnapshot／AssignDraft／DealMutationResult／Draft）。
 *
 * 確認、改選、開新案與復原都走同一個 AssignDraft 佇列列（MutationKind.DRAFT_ASSIGN）：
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
    // ---------------------------------------------------------------- 歸案（連網送出，票 #111）

    /** 一份草稿同時只有一筆在路上的歸案；4 秒復原窗與送出都在共用引擎（票 #113）。 */
    private val assignments = OnlineActionEngine<OnlineDealAssignment>(
        clock = clock,
        schedule = scheduleFlush,
        onChanged = ::bumpAssignments,
    )
    private val _assignmentRevision = MutableStateFlow(0L)

    /** 畫面的失效訊號：歸案開始、送出中、成功或被拒都要重畫。 */
    val assignmentRevision: StateFlow<Long> = _assignmentRevision.asStateFlow()

    private fun bumpAssignments() {
        _assignmentRevision.value = _assignmentRevision.value + 1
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
        assignments.locked {
            assignmentPlan(draftId, onlineNow)?.availability ?: DealAssignmentAvailability.None
        }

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
        val action = assignments.locked {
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
            // 這一刻輸入框裡的那一版名字記在這一筆名下：之後只有它送出成功才清得掉，
            // 送出途中新打的字是下一筆（與信稿 clearLetterDraftFor 同一套 owner key 形狀）。
            claimDealNewName(started)
            started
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
        if (vault.mutationsForSyncEntity(draftId).any {
                it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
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
                confirm = draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED &&
                    draft.dealId.isNotBlank(),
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
    private val crossActions = LinkedHashMap<String, CrossBrandAssignment>()
    private val _crossRevision = MutableStateFlow(0L)

    /** 畫面的失效訊號：跨品牌選案開始、送出中、成功或被拒都要重畫。 */
    val crossRevision: StateFlow<Long> = _crossRevision.asStateFlow()

    private fun bumpCross() {
        _crossRevision.value = _crossRevision.value + 1
    }

    /**
     * 這一場現在的跨品牌選案（含送出後等復原的那一筆）；沒有就是 null。
     * 本機已確認版號比選案當時新（使用者或別台之後改過歸案／內容）就再也送不過：
     * 順手把那一筆收掉，畫面才不會亮著一按就沒反應，也蓋不掉較新的改動。
     */
    fun crossBrandAction(draftId: String): CrossBrandAssignment? {
        val revision = runCatching { vault.draft(draftId)?.revision }.getOrNull()
        return synchronized(crossLock) {
            val current = crossActions.values.firstOrNull { it.draftId == draftId } ?: return null
            // 送出中的交給回執決定（砍掉會讓已經套用的結果寫不回來）。
            val prunable = current.phase == CrossBrandPhase.WAITING_UNDO || current.phase == CrossBrandPhase.FAILED
            if (prunable && revision != null && revision > current.selectionBase) {
                crossActions.remove(current.clientMutationId)
                null
            } else {
                current
            }
        }
    }

    private fun isCrossBrandStale(action: CrossBrandAssignment): Boolean {
        val revision = runCatching { vault.draft(action.draftId)?.revision }.getOrNull() ?: return false
        return revision > action.selectionBase
    }

    /** 較新的歸案／改動到了：舊的這一筆收掉（連重試一起），蓋不掉新的；[keep] 是剛套用的那一筆。 */
    private fun forgetStaleCrossBrand(draftId: String, revision: Long, keep: String? = null) {
        val dropped = synchronized(crossLock) {
            crossActions.values
                .filter {
                    it.draftId == draftId && it.clientMutationId != keep &&
                        it.phase != CrossBrandPhase.APPLIED && revision > it.selectionBase
                }
                .map { it.clientMutationId }
                .onEach(crossActions::remove)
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
     * 選了別的品牌的案子：品牌、案子、這一場的待辦與事實用一筆改選品牌指令一起搬過去。
     * 只記在記憶體（不是離線佇列），4 秒後才送出；同一個品牌照原本的歸案路徑，這裡回 null。
     * 4 秒內又選了別的案，就以最後一次為準（前面那一次還沒送出、等於沒發生過）。
     */
    fun startCrossBrand(draftId: String, brandId: String, dealId: String): String? {
        if (brandId.isBlank() || dealId.isBlank()) return null
        val dealRow = vault.dealRow(dealId) ?: return null
        if (dealRow.pending == 1L) return null
        val deal = vault.deal(dealId) ?: return null
        if (deal.brandId != brandId) return null
        val draft = currentDraft(draftId) ?: return null
        if (draft.brandId.isBlank() || draft.brandId == brandId) return null
        val now = clock.nowMs()
        val action = synchronized(crossLock) {
            val current = crossActions.values.firstOrNull { it.draftId == draftId }
            // 已經在送出路上：不能再排第二筆（畫面上那一筆也還沒回來）。
            if (current != null && current.phase == CrossBrandPhase.SENDING) return null
            CrossBrandAssignment(
                clientMutationId = ids.nextClientMutationId(),
                draftId = draftId,
                workspaceId = draft.workspaceId.ifBlank { vault.draftRow(draftId)?.workspace_id.orEmpty() },
                targetBrandId = brandId,
                targetBrandDisplayName = deal.brandDisplayName,
                targetDealId = deal.dealId,
                targetDealShortName = deal.shortName,
                previousBrandId = draft.brandId,
                previousBrandDisplayName = draft.brandDisplayName,
                previousDealId = draft.dealId,
                previousDealShortName = draft.dealShortName,
                previousRevision = draft.revision,
                selectionBase = draft.revision,
                notBefore = now + UndoWindow.WINDOW_MS,
                phase = CrossBrandPhase.WAITING_UNDO,
            ).also {
                if (current != null) crossActions.remove(current.clientMutationId)
                crossActions[it.clientMutationId] = it
            }
        }
        bumpCross()
        scheduleFlush(UndoWindow.WINDOW_MS)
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
                synchronized(crossLock) { crossActions.remove(clientMutationId) }
                bumpCross()
                true
            }
            CrossBrandPhase.APPLIED -> {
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
        )
        synchronized(crossLock) {
            val existing = crossActions.values.firstOrNull { it.draftId == sent.draftId }
            if (existing != null) crossActions.remove(existing.clientMutationId)
            crossActions[reverse.clientMutationId] = reverse
        }
        scheduleFlush(0)
        return reverse.clientMutationId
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
            onNotice("這筆跨品牌歸案已被較新的改動取代，草稿維持現在的歸案")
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
            crossActions.remove(clientMutationId) != null
        }
        if (removed) bumpCross()
        return removed
    }

    private fun markCrossSending(clientMutationId: String, retried: Boolean = false): Boolean = synchronized(crossLock) {
        val current = crossActions[clientMutationId] ?: return false
        if (current.phase != CrossBrandPhase.WAITING_UNDO && current.phase != CrossBrandPhase.FAILED) return false
        crossActions[clientMutationId] = current.copy(phase = CrossBrandPhase.SENDING, rejection = null, retried = retried)
        true
    }

    private fun markCrossFailed(clientMutationId: String, rejection: MutationRejection) {
        synchronized(crossLock) {
            val current = crossActions[clientMutationId] ?: return
            crossActions[clientMutationId] = current.copy(phase = CrossBrandPhase.FAILED, rejection = rejection)
        }
        bumpCross()
    }

    private fun forgetCross(action: CrossBrandAssignment) {
        synchronized(crossLock) {
            if (crossActions[action.clientMutationId]?.clientMutationId == action.clientMutationId) {
                crossActions.remove(action.clientMutationId)
            }
        }
        bumpCross()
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
            .setTarget(BrandAssignmentTarget.BRAND_ASSIGNMENT_TARGET_EXISTING_BRAND)
            .setBrandId(action.targetBrandId)
            // 這一份指令是「這次一併歸到的案子」：正向就是跨品牌選案，復原時就是原本那一案。
            .setRestoreDealId(action.targetDealId)
            .build()
        val result = try {
            api.assignDraftBrand(action.draftId, ProtoJson.write(body))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (error.isUnauthorized) {
                markCrossFailed(action.clientMutationId, MutationRejection.FORBIDDEN)
                throw error
            }
            // 同一個 id 重試還是同一個內容拒絕（404、400…）：再按一百次也不會過，
            // 收掉這一筆、回原狀，畫面才有結果可說（不會停在按了沒反應的重試）。
            if (action.retried && !error.retryable) {
                forgetCross(action)
                return CrossBrandSend.REJECTED
            }
            // 斷線或 5xx：留重試，畫面回原狀。
            markCrossFailed(
                action.clientMutationId,
                if (error.retryable) MutationRejection.OTHER else MutationRejection.of(error.code),
            )
            return if (error.retryable) CrossBrandSend.RETRYABLE_FAILED else CrossBrandSend.REJECTED
        } catch (_: Exception) {
            markCrossFailed(action.clientMutationId, MutationRejection.OTHER)
            return CrossBrandSend.RETRYABLE_FAILED
        }
        if (result.receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT) {
            // base 已經是選案當時的版號：會衝突就是之後有人（或這台）先改了，較新的為準。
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
            )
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
        bumpCross()
    }

    /** 另一台先改了：這一筆不覆蓋它。畫面回原狀，再以雲端最新為準（不留在重試）。 */
    private suspend fun onCrossConflict(action: CrossBrandAssignment) {
        val server: Draft? = try {
            api.getDraft(action.draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        synchronized(crossLock) { crossActions.remove(action.clientMutationId) }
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
                )
                vault.clearSetting("deal_last:${action.draftId}")
            }
        }
        bumpCross()
        val label = server?.dealShortName.orEmpty()
        onNotice(
            if (label.isBlank()) {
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

    fun latestBrandId(): String? {
        val latestDraft = vault.latestDraft()?.draft_id
        if (latestDraft != null) {
            currentDraft(latestDraft)?.brandId?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return vault.allDeals().firstOrNull()?.brandId?.takeIf { it.isNotBlank() }
    }

    private fun currentDraft(draftId: String): Draft? = runCatching { vault.draft(draftId) }.getOrNull()

    private fun parseAssign(json: String): AssignDraft? = runCatching {
        AssignDraft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }.getOrNull()

    // ---------------------------------------------------------------- 寫入：確認／改選／開新案

    fun confirm(draftId: String): String? {
        val draft = currentDraft(draftId) ?: return null
        if (draft.assignmentStatus != DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED) return null
        if (draft.dealId.isBlank()) return null
        return assignExisting(draftId, draft.dealId)
    }

    fun assignExisting(draftId: String, dealId: String): String? {
        if (dealId.isBlank()) return null
        if (dealId.startsWith("local_")) return null
        val row = vault.dealRow(dealId) ?: return null
        if (row.pending == 1L) return null
        val deal = vault.deal(dealId) ?: return null
        val draft = currentDraft(draftId) ?: return null
        val brandId = draft.brandId
        if (brandId.isNotEmpty() && deal.brandId.isNotBlank() && deal.brandId != brandId) return null
        val id = enqueue(
            draftId = draftId,
            target = DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL,
            bodyDealId = deal.dealId,
            bodyBrandId = "",
            bodyShortName = "",
            targetDealId = deal.dealId,
            targetShortName = deal.shortName,
            targetBrandId = deal.brandId.ifBlank { brandId },
            resultStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            savePendingDeal = false,
        )
        if (id != null) scheduleFlush(0)
        return id
    }

    fun createNew(draftId: String, rawShortName: String): String? {
        if (!DealShortNameRules.isValid(rawShortName)) return null
        val shortName = DealShortNameRules.normalized(rawShortName)
        val draft = currentDraft(draftId) ?: return null
        val brandId = draft.brandId.takeIf { it.isNotBlank() } ?: return null
        val localId = "local_" + UUID.randomUUID().toString().replace("-", "")
        val id = enqueue(
            draftId = draftId,
            target = DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL,
            bodyDealId = "",
            bodyBrandId = brandId,
            bodyShortName = shortName,
            targetDealId = localId,
            targetShortName = shortName,
            targetBrandId = brandId,
            resultStatus = DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED,
            savePendingDeal = true,
        )
        if (id != null) scheduleFlush(0)
        return id
    }

    private fun enqueue(
        draftId: String,
        target: DraftAssignmentTarget,
        bodyDealId: String,
        bodyBrandId: String,
        bodyShortName: String,
        targetDealId: String,
        targetShortName: String,
        targetBrandId: String,
        resultStatus: DraftAssignmentStatus,
        savePendingDeal: Boolean,
    ): String? {
        return vault.transactionResult {
            val draftRow = vault.draftRow(draftId) ?: return@transactionResult null
            val draft = currentDraft(draftId) ?: return@transactionResult null
            val isNew = target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL
            val brandId = draft.brandId
            val pendingRows = vault.mutationsForSyncEntity(draftId).filter {
                it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            // 連點防護：同一目標已經在佇列等待，或已經就是目前這一案，就不再排第二筆。
            val lastBody = pendingRows.lastOrNull()?.let { parseAssign(it.bodyJson) }
            val samePending = lastBody != null && when {
                isNew -> lastBody.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL &&
                    lastBody.brandId == bodyBrandId && lastBody.shortName == bodyShortName
                else -> lastBody.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_EXISTING_DEAL &&
                    lastBody.dealId == bodyDealId
            }
            if (samePending) return@transactionResult null
            if (pendingRows.isEmpty()) {
                if (!isNew && draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED &&
                    draft.dealId == targetDealId
                ) {
                    return@transactionResult null
                }
                if (isNew && draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED &&
                    draft.dealShortName == targetShortName && targetShortName.isNotBlank()
                ) {
                    return@transactionResult null
                }
            }
            val now = clock.nowMs()
            val afterQueued = pendingRows.maxOfOrNull { it.notBefore } ?: 0L
            val clientId = ids.nextClientMutationId()
            val before = AssignmentState(
                dealId = draft.dealId,
                brandId = brandId,
                shortName = draft.dealShortName,
                status = draft.assignmentStatus,
                revision = draft.revision,
            )
            if (savePendingDeal) {
                val pendingDeal = Deal.newBuilder()
                    .setWorkspaceId(draft.workspaceId)
                    .setDealId(targetDealId)
                    .setBrandId(targetBrandId.ifBlank { brandId })
                    .setBrandDisplayName(draft.brandDisplayName)
                    .setShortName(targetShortName)
                    .setRevision(0)
                    .setCreatedAt(timestampFromEpochMillis(now))
                    .setUpdatedAt(timestampFromEpochMillis(now))
                    .build()
                vault.saveDeal(pendingDeal, pending = true)
            }
            val ref = MutationRef.newBuilder()
                .setWorkspaceId(draft.workspaceId.ifBlank { draftRow.workspace_id })
                .setClientMutationId(clientId)
                .setEntityId(draftId)
                .setBaseRevision(before.revision)
                .build()
            val assignment = AssignDraft.newBuilder()
                .setMutation(ref)
                .setTarget(target)
                .setDealId(bodyDealId)
                .setBrandId(bodyBrandId)
                .setShortName(bodyShortName)
                .build()
            vault.insertMutation(
                PendingMutation(
                    clientMutationId = clientId,
                    entityId = draftId,
                    kind = MutationKind.DRAFT_ASSIGN,
                    field = "deal_id",
                    baseRevision = before.revision,
                    bodyJson = ProtoJson.write(assignment),
                    notBefore = maxOf(now + UndoWindow.WINDOW_MS, afterQueued),
                    status = MutationStatus.PENDING,
                    attempts = 0,
                    lastError = null,
                    preImageJson = before.toJson(),
                    createdAt = now,
                ),
            )
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = targetDealId,
                dealShortName = targetShortName,
                assignmentStatus = resultStatus,
                assignmentSource = draft.assignmentSource,
                revision = draft.revision + 1,
            )
            vault.setSetting("deal_after_status:$clientId", resultStatus.name)
            val event = DealLastEvent(
                clientMutationId = clientId,
                fromDealId = before.dealId,
                fromShortName = before.shortName,
                fromStatus = before.status,
                toDealId = targetDealId,
                toShortName = targetShortName,
                createdAtMs = now,
                draftId = draftId,
            )
            vault.setSetting("deal_last:$draftId", event.toJson())
            vault.setSetting("deal_undo:$clientId", event.toJson())
            clientId
        }
    }

    // ---------------------------------------------------------------- 4 秒復原

    fun undoAssignment(clientMutationId: String): Boolean {
        val event = DealLastEvent.parse(vault.setting("deal_undo:$clientMutationId")) ?: return false
        val now = clock.nowMs()
        if (now - event.createdAtMs >= UndoWindow.WINDOW_MS) return false
        val row = vault.mutation(clientMutationId) ?: return false
        if (row.kind != MutationKind.DRAFT_ASSIGN) return false
        // 四秒窗內、還沒送出的那筆：同一個本機交易直接撤銷，不往雲端送。
        if (row.status != MutationStatus.PENDING || row.attempts != 0 || row.notBefore <= now) return false
        val draftId = event.draftId.ifBlank { row.entityId }
        if (draftId.isBlank()) return false
        return vault.transactionResult {
            val pending = vault.mutationsForSyncEntity(draftId).filter {
                it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
            }
            // 只有最後一筆待送歸案可以撤銷；前面那筆的成功／失敗會由後面這筆接續。
            if (pending.lastOrNull()?.clientMutationId != clientMutationId) return@transactionResult false
            val pre = AssignmentState.parse(row.preImageJson) ?: return@transactionResult false
            val draft = currentDraft(draftId) ?: return@transactionResult false
            val body = parseAssign(row.bodyJson)
            if (body?.target == DraftAssignmentTarget.DRAFT_ASSIGNMENT_TARGET_NEW_DEAL) {
                val localId = event.toDealId.ifBlank { draft.dealId }
                if (localId.startsWith("local_") || vault.dealRow(localId)?.pending == 1L) {
                    vault.deleteDeal(localId)
                }
            }
            vault.updateDraftDeal(
                draftId = draftId,
                dealId = pre.dealId,
                dealShortName = pre.shortName,
                assignmentStatus = pre.status,
                assignmentSource = draft.assignmentSource,
                revision = pre.revision,
            )
            vault.clearSetting("deal_after_status:$clientMutationId")
            vault.clearSetting("deal_undo:$clientMutationId")
            DealLastEvent.parse(vault.setting("deal_last:$draftId"))?.let { last ->
                if (last.clientMutationId == clientMutationId) vault.clearSetting("deal_last:$draftId")
            }
            vault.deleteMutation(clientMutationId)
            true
        }
    }

    // ---------------------------------------------------------------- 回執與衝突

    /** 送出成功：刪列、更新案子快取與草稿版號；後面的歸案列 preimage 一起前進。 */
    fun applyReceipt(mutation: PendingMutation, result: DealMutationResult) {
        val draftId = mutation.entityId
        vault.transaction {
            val receipt = result.receipt
            val body = parseAssign(mutation.bodyJson)
            val remaining = vault.mutationsForSyncEntity(draftId).filter {
                it.clientMutationId != mutation.clientMutationId &&
                    it.kind == MutationKind.DRAFT_ASSIGN && it.status == MutationStatus.PENDING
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
            vault.deleteMutation(mutation.clientMutationId)
            vault.clearSetting("deal_undo:${mutation.clientMutationId}")
            val serverState = AssignmentState(
                dealId = targetDealId,
                brandId = brandId,
                shortName = targetShort,
                status = desired,
                revision = receipt.revision,
            ).toJson()
            for (row in remaining) vault.updateMutationPreImage(row.clientMutationId, serverState)
        }
        // 較新的歸案已經寫進本機：還沒送出的跨品牌選案再也送不過，收掉（連重試一起）。
        forgetStaleCrossBrand(draftId, currentDraft(draftId)?.revision ?: 0L)
    }

    /**
     * 雲端回衝突（另一台先改了）：以雲端為準補拉最新草稿與歸屬，覆蓋本機、清掉所有等待中的歸案列。
     * 補拉遇到暫時網路失敗時保留 PENDING 讓 MutationSender 退避重試；永久失敗才回滾到 preimage。
     */
    suspend fun onConflict(mutation: PendingMutation, result: DealMutationResult) {
        val draftId = mutation.entityId
        val serverDraft: Draft = try {
            api.getDraft(draftId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            if (!error.retryable) {
                vault.transaction { rollbackPendingAssignmentsLocked(draftId, mutation.clientMutationId) }
                onNotice("這次歸案沒有成功，請再試一次")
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
    suspend fun onRejected(mutation: PendingMutation, serverRevision: Long) {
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
                )
                vault.clearSetting("deal_last:$draftId")
            }
        } else {
            vault.transaction { rollbackPendingAssignmentsLocked(draftId, mutation.clientMutationId) }
        }
        onNotice("這次歸案沒有成功，請再試一次")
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
        for (row in vault.mutationsForSyncEntity(draftId)) {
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
        val rows = vault.mutationsForSyncEntity(draftId).filter { it.kind == MutationKind.DRAFT_ASSIGN }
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
            vault.deleteMutation(row.clientMutationId)
        }
        for (id in localCandidates) {
            if (id.isNotBlank() && (id.startsWith("local_") || vault.dealRow(id)?.pending == 1L)) {
                vault.deleteDeal(id)
            }
        }
    }

    /** 補拉失敗：回滾到這批 pending 歸案列最早的 preimage，清掉暫存案與 deal_last。必須在 transaction 內呼叫。 */
    private fun rollbackPendingAssignmentsLocked(draftId: String, clientMutationId: String) {
        val rows = vault.mutationsForSyncEntity(draftId).filter { it.kind == MutationKind.DRAFT_ASSIGN }
        val target = rows.firstOrNull { it.status == MutationStatus.PENDING }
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

    suspend fun refreshBrand(brandId: String): Boolean {
        if (!refreshDeals(brandId)) return false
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
            }
        }
        return true
    }

    private fun snoozeKey(draftId: String) = "deal_snooze:$draftId"

    companion object {
        const val MAX_SHORT_NAME_CHARS = DealShortNameRules.MAX_CHARS
    }
}
