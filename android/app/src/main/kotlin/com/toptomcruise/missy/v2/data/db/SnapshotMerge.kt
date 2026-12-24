package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.ExpectedClose

/** 比手機上舊的快照（補拉比寫入早出發）不能把剛寫的蓋掉：紀錄與預期成交日各看自己的版本（票 #396、#412）。 */
internal fun keepNewerParts(existing: DealSnapshot?, incoming: DealSnapshot): DealSnapshot {
    if (existing == null) return incoming
    val merged = incoming.toBuilder()
    if (existing.deal.notesRevision > incoming.deal.notesRevision) {
        merged.clearNotes()
            .addAllNotes(existing.notesList)
            .setDeal(incoming.deal.toBuilder().setNotesRevision(existing.deal.notesRevision).setLastNoteOn(existing.deal.lastNoteOn))
    }
    if (existing.expectedClose.revision > incoming.expectedClose.revision) merged.expectedClose = existing.expectedClose
    return merged.build()
}

/** 雲端剛回的預期成交日寫進商機快照；沒有快照就等下一次補拉。 */
internal fun Vault.saveExpectedClose(dealId: String, close: ExpectedClose) = transaction {
    val existing = dealSnapshot(dealId) ?: return@transaction
    if (close.revision >= existing.expectedClose.revision) saveDealSnapshot(existing.toBuilder().setExpectedClose(close).build())
}
