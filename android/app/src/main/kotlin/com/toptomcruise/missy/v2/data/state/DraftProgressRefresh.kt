package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.draftProgressRows
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

/*
 * 草稿頁的推進建議（票 #413）：建議跟著商機快照存。
 */

/** 疊在快照裡面做：只有建議變了也要算「畫面變了」。 */
internal fun DraftUi.withDealProgress(vault: Vault, nowMs: Long): DraftUi {
    val snapshot = draft.dealId.takeIf { it.isNotBlank() }?.let { vault.dealSnapshot(it) }
    val entityActions = draft.autoActionsList.filter {
        it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND ||
            it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_DEAL
    }
    val draftFieldActions = draft.autoActionsList.filter {
        it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND &&
            it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_DEAL
    }
    val fieldActions = snapshot?.autoActionsList
        ?.filter {
            it.draftId == draft.draftId &&
                it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_BRAND &&
                it.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_CREATE_DEAL
        }
        ?.takeIf { it.isNotEmpty() }
        ?: draftFieldActions
    return copy(progress = draftProgressRows(vault, draft.draftId, nowMs), autoActions = entityActions + fieldActions)
}

/** 開草稿、或它改歸別的商機時，重抓那一案一次。 */
internal fun Flow<DraftUi?>.refreshingProgress(
    scope: CoroutineScope,
    online: StateFlow<Boolean>,
    deals: DealCoordinator?,
): Flow<DraftUi?> {
    var fetched: String? = null
    return onEach { ui ->
        val dealId = ui?.draft?.dealId.orEmpty()
        if (dealId.isNotBlank() && dealId != fetched && online.value) {
            fetched = dealId
            scope.launch(Dispatchers.IO) { runCatching { deals?.refreshDeal(dealId) } }
        }
    }
}
