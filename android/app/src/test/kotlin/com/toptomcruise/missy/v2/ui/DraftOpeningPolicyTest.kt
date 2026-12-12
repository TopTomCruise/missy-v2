package com.toptomcruise.missy.v2.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 開草稿/逐字稿只能開知道的那一場，不退回最新一份。 */
class DraftOpeningPolicyTest {
    @Test
    fun homeCardUsesItsOwnDraftNotPreviouslyLoadedDraft() {
        assertEquals(
            "draft_B",
            DraftOpeningPolicy.draftId(T1Screen.Home, loadedDraftId = "draft_A", homeDraftId = "draft_B"),
        )
    }

    @Test
    fun processingTranscriptUsesItsOwnRecordingNotLatest() {
        assertEquals(
            "rec_B",
            DraftOpeningPolicy.transcriptRecordingId("rec_B", latestRecordingId = "rec_A"),
        )
    }

    @Test
    fun processingHasNoDraftFallback() {
        assertNull(DraftOpeningPolicy.draftId(T1Screen.Processing, loadedDraftId = "draft_A", homeDraftId = null))
    }
}
