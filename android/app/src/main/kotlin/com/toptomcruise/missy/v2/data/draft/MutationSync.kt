package com.toptomcruise.missy.v2.data.draft

/**
 * `MutationWorker` 收到 flush 結果後該做什麼。抽成純函式，JVM 測試不必起 WorkManager，
 * 也讓「上游失敗用退避、4 秒窗才自己排下一次」變成一條可測的規則。
 */
sealed interface MutationSyncNext {
    data object Done : MutationSyncNext

    /** 上游暫時失敗：回 Result.retry()，由 WorkManager 指數退避，不自己用 0 延遲重排。 */
    data object Backoff : MutationSyncNext

    /** 還有待送的變更只因為 4 秒復原窗沒過：照剩餘時間排下一次。 */
    data class Schedule(val delayMs: Long) : MutationSyncNext
}

object MutationSyncDecision {
    fun next(result: FlushResult): MutationSyncNext = when {
        result.retryWithBackoff -> MutationSyncNext.Backoff
        result.pending == 0 -> MutationSyncNext.Done
        else -> MutationSyncNext.Schedule(result.earliestDueInMs ?: 0)
    }
}
