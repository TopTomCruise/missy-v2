package com.toptomcruise.missy.v2.data.draft

/**
 * 一輪背景工作跑完的下一步（票 #112）。舊列沒有自己的排程：它們只在開機與 Worker 醒來時送一次，
 * 送不出去的由使用者決定重試或放棄；會排下一次的只有連網動作的 4 秒復原窗。
 */
sealed interface MutationSyncNext {
    data object Done : MutationSyncNext

    /** 上游暫時失敗：回 Result.retry()，由 WorkManager 指數退避，不自己用 0 延遲重排。 */
    data object Backoff : MutationSyncNext

    /** 還有連網動作只因為 4 秒復原窗沒過：照剩餘時間排下一次。 */
    data class Schedule(val delayMs: Long) : MutationSyncNext
}

object MutationSyncDecision {
    fun next(drained: DrainResult, onlineDueInMs: Long?): MutationSyncNext = when {
        drained.retryWithBackoff -> MutationSyncNext.Backoff
        onlineDueInMs != null -> MutationSyncNext.Schedule(onlineDueInMs)
        else -> MutationSyncNext.Done
    }
}
