package com.toptomcruise.missy.v2.ui

/**
 * 開草稿/逐字稿的目標政策：知道哪一場就只開那一場，不退回「最新一份草稿」。
 */
internal object DraftOpeningPolicy {
    fun draftId(screen: T1Screen, loadedDraftId: String?, homeDraftId: String?): String? = when (screen) {
        T1Screen.Home -> homeDraftId
        T1Screen.Draft, T1Screen.Pager -> loadedDraftId
        else -> null
    }

    @Suppress("UNUSED_PARAMETER")
    fun transcriptRecordingId(processingRecordingId: String, latestRecordingId: String?): String =
        processingRecordingId
}
