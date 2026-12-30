package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.UndoDraftAutoActionsResult

/**
 * 票 #509：復原端點回來的商機、推進、預期成交日與自動項目一次寫進本機快照，
 * 草稿頁與商機頁馬上看到同一份結果；比手上舊的草稿不回寫。
 */
internal fun Vault.applyDraftAutoUndoResult(
    result: UndoDraftAutoActionsResult,
    fallbackWorkspaceId: String,
    minDraftRevision: Long,
) {
    transaction {
        if (result.hasDraft() && result.draft.draftId.isNotBlank() && result.draft.revision >= minDraftRevision) {
            saveDraft(result.draft)
        }
        // 票 #510：復原時刪除的空商機與空品牌，同步從本機快取移除。
        if (result.removedDealId.isNotBlank()) {
            deleteDeal(result.removedDealId)
            deleteDealSnapshot(result.removedDealId)
        }
        if (result.removedBrandId.isNotBlank()) {
            deleteBrandCache(result.removedBrandId)
        }
        val dealId = (if (result.hasDeal()) result.deal.dealId else result.draft.dealId).takeIf { it.isNotBlank() } ?: return@transaction
        val existing = dealSnapshot(dealId)
        val workspaceId = existing?.workspaceId?.takeIf { it.isNotBlank() }
            ?: result.deal.workspaceId.takeIf { it.isNotBlank() }
            ?: result.draft.workspaceId.takeIf { it.isNotBlank() }
            ?: fallbackWorkspaceId
        val builder = existing?.toBuilder() ?: DealSnapshot.newBuilder().setWorkspaceId(workspaceId)
        if (result.hasDeal() && result.deal.dealId.isNotBlank()) {
            saveDeal(result.deal)
            builder.setDeal(result.deal)
        }
        if (result.hasProgress()) builder.progress = result.progress
        if (result.hasExpectedClose()) builder.expectedClose = result.expectedClose
        if (result.factsList.isNotEmpty()) {
            val byId = result.factsList.associateBy { it.brandFactId }
            val replacedIds = mutableSetOf<String>()
            val merged = builder.factsList.map { existing ->
                val incoming = byId[existing.brandFactId]
                if (incoming != null) {
                    replacedIds += incoming.brandFactId
                    if (incoming.revision >= existing.revision) incoming else existing
                } else {
                    existing
                }
            } + result.factsList.filter { it.brandFactId !in replacedIds }
            builder.clearFacts().addAllFacts(merged)
            result.factsList.forEach { fact ->
                if (fact.brandFactId.isNotBlank()) saveBrandFactEverywhere(fact)
            }
        }
        val actionDraftId = if (result.hasDraft()) result.draft.draftId else ""
        if (actionDraftId.isNotBlank()) {
            // 復原回應只帶這份草稿的自動項目；其他場次的項目留著，不能整份清掉。
            val others = builder.autoActionsList.filter { it.draftId != actionDraftId }
            builder.clearAutoActions()
            builder.addAllAutoActions(others)
            builder.addAllAutoActions(result.autoActionsList)
        } else if (result.autoActionsCount > 0) {
            builder.clearAutoActions()
            builder.addAllAutoActions(result.autoActionsList)
        }
        if (existing != null || result.hasDeal()) saveDealSnapshot(builder.build())
    }
}
