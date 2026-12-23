package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.DealSnapshot

/** 比手機上舊的快照（補拉比寫入早出發）不能把剛寫的蓋掉：紀錄看自己的版本（票 #396）。 */
internal fun keepNewerParts(existing: DealSnapshot?, incoming: DealSnapshot): DealSnapshot =
    if (existing != null && existing.deal.notesRevision > incoming.deal.notesRevision) {
        incoming.toBuilder()
            .clearNotes()
            .addAllNotes(existing.notesList)
            .setDeal(incoming.deal.toBuilder().setNotesRevision(existing.deal.notesRevision).setLastNoteOn(existing.deal.lastNoteOn))
            .build()
    } else {
        incoming
    }
