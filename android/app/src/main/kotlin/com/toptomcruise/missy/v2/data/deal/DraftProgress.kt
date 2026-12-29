package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.db.Vault

/** 會後草稿頁的一項推進建議（票 #413）。[term] 是 null＝勾完成。 */
data class DraftProgressRow(
    val dealId: String,
    val itemId: String,
    val term: DealTermValue?,
    /** 那一項現在填的值；沒填過是 null。 */
    val currentTerm: DealTermValue?,
    /** 空字串＝原句已經清掉。 */
    val quote: String,
    val state: DealProgressCandidateState,
    /** 那一項目前的版本，按確認時帶著。 */
    val revision: Long,
    /** 票 #509：Missy 直接記的狀態。 */
    val autoState: DraftAutoState = DraftAutoState.DRAFT_AUTO_STATE_UNSPECIFIED,
)

/** 逐字稿留 30 天；手上的快照還沒重抓也不能再顯示那句話。 */
private const val QUOTE_TTL_MS = 30L * 24 * 60 * 60 * 1000

/** 建議跟著商機快照來，和清單目前的值是同一次讀到的。 */
internal fun draftProgressRows(vault: Vault, draftId: String, nowMs: Long): List<DraftProgressRow> {
    val dealId = runCatching { vault.draft(draftId).dealId }.getOrNull()?.takeIf { it.isNotBlank() } ?: return emptyList()
    val progress = vault.dealSnapshot(dealId)?.progress ?: return emptyList()
    return progress.candidatesList.filter { it.draftId == draftId }.map { candidate ->
        val entry = progress.entriesList.firstOrNull { it.itemId == candidate.itemId }
        DraftProgressRow(
            dealId = dealId,
            itemId = candidate.itemId,
            term = candidate.value.takeIf { candidate.hasValue() },
            currentTerm = entry?.takeIf { it.hasValue() }?.value,
            quote = candidate.quote.takeIf { candidate.occurredAt.seconds * 1000 + QUOTE_TTL_MS > nowMs }.orEmpty(),
            state = candidate.state,
            revision = entry?.revision ?: 0,
            autoState = candidate.autoState,
        )
    }
}
