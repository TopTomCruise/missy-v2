package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.data.brand.BrandRenameResult
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.state.DraftAutoUndoOutcome
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.assignDraftToBrandOnline
import com.toptomcruise.missy.v2.data.state.assignDraftTodoDeal
import com.toptomcruise.missy.v2.data.state.draftAutoDealId
import com.toptomcruise.missy.v2.data.state.draftAutoRevision
import com.toptomcruise.missy.v2.data.state.refreshDealSnapshot
import com.toptomcruise.missy.v2.data.state.undoDraftAutoAction
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Job

/** 票 #508：草稿上的歸案與自動待辦復原（由 T1Presenter 接線）；連網送出，等雲端回覆才改畫面。 */
internal class DraftAutoActionsController(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    var busy = false
        private set

    /** 同一個復原動作在成功前沿用同一個編號；回應遺失重送拿回同一份結果。 */
    private val mutationIds = mutableMapOf<String, String>()

    /** 最近一次改名的結果；改名面板靠它決定要關掉還是留著字說原因。 */
    var rename: DraftAutoRenameStatus? = null
        private set
    private var renameAttempt = 0

    fun reset() {
        busy = false
        rename = null
        mutationIds.clear()
    }

    fun undoAssignment(draftId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT,
        "",
        "已復原歸屬",
        "沒有復原：後面已經改過",
    )

    fun undoTodo(draftId: String, todoId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_TODO,
        todoId,
        "已復原這件待辦",
        "沒有復原：這件待辦你改過",
    )

    fun undoAll(draftId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ALL,
        "",
        "已全部復原",
        "沒有復原：後面已經改過",
    )

    fun undoProgress(draftId: String, itemId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_PROGRESS,
        "",
        "已復原這項推進",
        "沒有復原：這項推進你後來改過",
        itemId = itemId,
    )

    fun undoStage(draftId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_STAGE,
        "",
        "已復原階段",
        "沒有復原：階段後面已經改過",
    )

    fun undoExpectedClose(draftId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_EXPECTED_CLOSE,
        "",
        "已復原預期成交日",
        "沒有復原：預期成交日後面已經改過",
    )

    fun undoCareItem(draftId: String, factId: String) = run(
        draftId,
        DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_CARE_ITEM,
        "",
        "已復原這次更新",
        "沒有復原：這件你後來改過",
        itemId = factId,
    )

    /** 待確認的階段按「用這次」：走原本改階段端點，成功後補拉商機快照讓自動項目變成已由你決定。 */
    fun applyStage(draftId: String, stage: DealPhase) {
        val data = repository() ?: return
        if (busy) return
        if (!online()) {
            notify("沒有網路，連上後才能改")
            return
        }
        val dealId = data.draftAutoDealId(draftId) ?: return notify("這份草稿還沒有商機")
        val base = data.dealRevision(dealId) ?: return notify(DealWriteResult.STAGE_FAILED)
        val key = "$draftId|stage|$base|${stage.name}"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        rebuild()
        launchBound launch@{
            val result = data.changeDealStage(dealId, stage, base, mutationId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is DealWriteResult.Failed) mutationIds.remove(key)
            if (result is DealWriteResult.Saved) runCatching { data.refreshDealSnapshot(dealId) }
            rebuild()
            when (result) {
                is DealWriteResult.Saved -> notify("改到「${stage.label()}」了")
                is DealWriteResult.Conflict -> notify("剛在別處改過，先顯示最新的")
                is DealWriteResult.Failed -> notify(result.message)
            }
        }
    }

    fun answerTodo(draftId: String, todoId: String, dealId: String) {
        val data = repository() ?: return
        if (busy) return
        if (!online()) {
            notify("沒有網路，連上後才能加入")
            return
        }
        val base = data.draftAutoRevision(draftId) ?: run {
            notify("這份草稿暫時打不開")
            return
        }
        val key = "$draftId|answer|$todoId|$dealId|$base"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        rebuild()
        launchBound launch@{
            val result = data.assignDraftTodoDeal(draftId, todoId, dealId, mutationId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is DraftAutoUndoOutcome.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is DraftAutoUndoOutcome.Applied -> {
                    val label = result.draft.todosList.firstOrNull { it.todoId == todoId }?.dealShortName.orEmpty()
                    notify(if (label.isBlank()) "已歸到並加入待辦" else "已歸到〈$label〉並加入待辦")
                }
                is DraftAutoUndoOutcome.Conflict -> notify("沒有加入：這件待辦剛在別處改過")
                is DraftAutoUndoOutcome.Failed -> notify(result.message)
            }
        }
    }

    /** 票 #510：在草稿頁直接改新建品牌名稱（連網、版本鎖）。 */
    fun renameBrand(draftId: String, brandId: String, newName: String) = submitRename(brandId) { data ->
        val base = data.brandRevision(brandId) ?: run {
            data.refreshBrandCatalog()
            data.brandRevision(brandId)
        } ?: return@submitRename RenameOutcome(false, BrandRenameResult.UNAVAILABLE)
        val key = "brand_ren|$brandId|$base|$newName"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_ren_" + UUID.randomUUID().toString().replace("-", "") }
        val result = data.renameBrand(brandId, newName, base, mutationId, draftId = draftId)
        if (result !is BrandRenameResult.Failed) mutationIds.remove(key)
        when (result) {
            BrandRenameResult.Renamed -> RenameOutcome(true, "品牌已改名為「$newName」")
            is BrandRenameResult.Conflict -> RenameOutcome(false, "剛在別處改過，目前是「${result.latest.displayName}」")
            is BrandRenameResult.Failed -> RenameOutcome(false, result.message)
        }
    }

    /** 票 #510：在草稿頁直接改新建商機名稱（連網、版本鎖）。 */
    fun renameDeal(draftId: String, dealId: String, newName: String) = submitRename(dealId) { data ->
        val base = data.dealRevision(dealId) ?: run {
            data.refreshDealSnapshot(dealId)
            data.dealRevision(dealId)
        } ?: return@submitRename RenameOutcome(false, DealWriteResult.RENAME_FAILED)
        val key = "deal_ren|$dealId|$base|$newName"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_ren_" + UUID.randomUUID().toString().replace("-", "") }
        val result = data.renameDeal(dealId, newName, base, mutationId, draftId = draftId)
        if (result !is DealWriteResult.Failed) mutationIds.remove(key)
        when (result) {
            is DealWriteResult.Saved -> RenameOutcome(true, "商機已改名為「$newName」")
            is DealWriteResult.Conflict -> RenameOutcome(false, "剛在別處改過，目前是「${result.latest.shortName}」")
            is DealWriteResult.Failed -> RenameOutcome(false, if (online()) result.message else DealWriteResult.OFFLINE)
        }
    }

    private class RenameOutcome(val saved: Boolean, val message: String)

    private fun submitRename(entityId: String, send: suspend (MissyRepository) -> RenameOutcome) {
        val data = repository() ?: return
        if (busy) return
        if (!online()) {
            notify("沒有網路，連上後才能改名")
            return
        }
        busy = true
        val attempt = ++renameAttempt
        rename = DraftAutoRenameStatus(entityId, attempt)
        rebuild()
        launchBound launch@{
            val outcome = try {
                send(data)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ApiException) {
                val offline = error.code == ApiException.CODE_NETWORK || error.isTimeout
                RenameOutcome(false, if (offline) DealWriteResult.OFFLINE else DealWriteResult.RENAME_FAILED)
            } catch (_: Exception) {
                RenameOutcome(false, DealWriteResult.RENAME_FAILED)
            }
            if (repository() !== data) return@launch
            busy = false
            rename = DraftAutoRenameStatus(entityId, attempt, saved = outcome.saved, error = outcome.message.takeUnless { outcome.saved })
            rebuild()
            notify(outcome.message)
        }
    }

    /** 票 #510：在相近候選卡直接點選既有品牌。 */
    fun pickSimilarBrand(draftId: String, brandId: String) {
        val data = repository() ?: return
        if (!online()) {
            notify("沒有網路，連上後才能選")
            return
        }
        val id = data.assignDraftToBrandOnline(draftId, brandId)
        if (id == null) {
            notify("這個品牌現在不能選")
            return
        }
        notify("已歸到這個品牌")
    }

    private fun run(
        draftId: String,
        scope: DraftAutoUndoScope,
        todoId: String,
        doneMessage: String,
        conflictMessage: String,
        itemId: String = "",
    ) {
        val data = repository() ?: return
        if (busy) return
        if (!online()) {
            notify("沒有網路，連上後才能復原")
            return
        }
        val base = data.draftAutoRevision(draftId) ?: run {
            notify("這份草稿暫時打不開")
            return
        }
        val key = "$draftId|${scope.name}|$todoId|$itemId|$base"
        val mutationId = mutationIds.getOrPut(key) { "draft_auto_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        rebuild()
        launchBound launch@{
            val result = data.undoDraftAutoAction(draftId, scope, todoId, mutationId, itemId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is DraftAutoUndoOutcome.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is DraftAutoUndoOutcome.Applied -> notify(
                    when {
                        result.keptCount <= 0 && (result.removedBrandId.isNotBlank() || result.removedDealId.isNotBlank()) ->
                            "已復原並移除空的品牌與商機"
                        result.keptCount <= 0 -> doneMessage
                        else -> {
                            val undone = if (scope == DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT) "已復原歸屬" else "已全部復原"
                            // 留下的全是待辦才說「待辦」。
                            val what = if (result.keptCount == result.keptTodoCount) "待辦" else "內容"
                            "$undone，留下 ${numberWithUnit(result.keptCount, "件")}你改過的$what"
                        }
                    },
                )
                is DraftAutoUndoOutcome.Conflict -> notify(conflictMessage)
                is DraftAutoUndoOutcome.Failed -> notify(result.message)
            }
        }
    }
}
