package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealProgress
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.ExpectedClose

/** 比手機上舊的快照（補拉比寫入早出發）不能把剛寫的蓋掉：紀錄、預期成交日、推進清單與每一筆事實各看自己的版本（票 #396、#412、#413、#450）。 */
internal fun keepNewerParts(existing: DealSnapshot?, incoming: DealSnapshot): DealSnapshot {
    if (existing == null) return incoming
    val merged = incoming.toBuilder()
    if (existing.deal.notesRevision > incoming.deal.notesRevision) {
        merged.clearNotes()
            .addAllNotes(existing.notesList)
            .setDeal(incoming.deal.toBuilder().setNotesRevision(existing.deal.notesRevision).setLastNoteOn(existing.deal.lastNoteOn))
    }
    if (existing.expectedClose.revision > incoming.expectedClose.revision) merged.expectedClose = existing.expectedClose
    if (existing.progress.revision > incoming.progress.revision) merged.progress = existing.progress
    // 有哪幾筆照雲端；同一筆手機上的版號較大才留手機的。
    val mine = existing.factsList.associateBy { it.brandFactId }
    merged.clearFacts().addAllFacts(
        incoming.factsList.map { fact -> mine[fact.brandFactId]?.takeIf { it.revision > fact.revision } ?: fact },
    )
    return merged.build()
}

/** 雲端剛回的預期成交日寫進商機快照；沒有快照就等下一次補拉。 */
internal fun Vault.saveExpectedClose(dealId: String, close: ExpectedClose, autoActions: List<DraftAutoAction> = emptyList()) = transaction {
    val existing = dealSnapshot(dealId) ?: return@transaction
    if (close.revision >= existing.expectedClose.revision) {
        val builder = existing.toBuilder().setExpectedClose(close)
        if (autoActions.isNotEmpty()) builder.clearAutoActions().addAllAutoActions(autoActions)
        saveDealSnapshot(builder.build())
    }
}

/** 推進清單（票 #413）：同預期成交日；自動項目的狀態也跟著推進建議一起換。 */
internal fun Vault.saveDealProgress(dealId: String, progress: DealProgress) = transaction {
    val existing = dealSnapshot(dealId) ?: return@transaction
    if (progress.revision >= existing.progress.revision) {
        val states = progress.candidatesList.associate { (it.draftId to it.itemId) to it.autoState }
        val actions = existing.autoActionsList.map { action ->
            if (action.kind != DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS) return@map action
            val state = states[action.draftId to action.itemId] ?: return@map action
            action.toBuilder().setState(state).build()
        }
        saveDealSnapshot(
            existing.toBuilder().setProgress(progress).clearAutoActions().addAllAutoActions(actions).build(),
        )
    }
}

/** 中斷 Gmail（票 #433）：快取快照裡從信讀來的列拿掉，「上次聯絡」退回自己寫的紀錄那天。 */
internal fun Vault.forgetMail() = transaction {
    for (snapshot in allDealSnapshots()) {
        if (snapshot.mailsCount == 0) continue
        val dealId = snapshot.deal.dealId
        val lastNoteOn = snapshot.notesList.maxOfOrNull { it.occurredOn }.orEmpty()
        val stripped = snapshot.toBuilder().clearMails().setDeal(snapshot.deal.toBuilder().setLastNoteOn(lastNoteOn)).build()
        saveDealSnapshot(stripped, dealSnapshotRow(dealId)?.fetched_at ?: 0L)
        deal(dealId)?.let { saveDeal(it.toBuilder().setLastNoteOn(lastNoteOn).build()) }
    }
}
