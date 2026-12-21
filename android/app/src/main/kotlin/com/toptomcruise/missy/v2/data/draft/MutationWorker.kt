package com.toptomcruise.missy.v2.data.draft

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.toptomcruise.missy.v2.MissyApp
import com.toptomcruise.missy.v2.data.account.AccountData
import com.toptomcruise.missy.v2.data.account.SyncWake
import com.toptomcruise.missy.v2.data.net.ApiException
import java.util.concurrent.TimeUnit

object MutationScheduler {
    private const val WORK = "mutation-sync"

    /** 使用者動作到期（4 秒復原窗還沒過就等；0 表示立刻送）：重排，新的到期時間取代舊的。 */
    fun schedule(context: Context, delayMs: Long) {
        enqueue(context, delayMs, ExistingWorkPolicy.REPLACE)
    }

    /**
     * 登入生命週期叫醒（票 #152）：原因決定保留排著的那一個還是重排一個新的。
     * 重開保留（不重置退避、不重排）；切回與換帳號一定重排，不能讓另一個帳號排著的工作把自己吃掉。
     */
    fun wake(context: Context, reason: SyncWake) {
        enqueue(context, 0, if (reason.keepQueued) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE)
    }

    private fun enqueue(context: Context, delayMs: Long, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<MutationWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, policy, request)
    }
}

class MutationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        mutationWork(applicationContext, (applicationContext as MissyApp).container.account)
}

/**
 * 工作醒來做什麼：送完這一輪的佇列。醒來時跑的是「目前登入那一組」，換成別的帳號就叫不醒別人的工作，
 * 安靜結束（[account] 是 null）。回報前一定等提醒重算做完。
 */
internal suspend fun mutationWork(context: Context, account: AccountData?): ListenableWorker.Result {
    if (account == null) return ListenableWorker.Result.success()
    val result = try {
        // 票 #87／#94／#110／#111：連網動作（待辦、信稿、跨品牌選案、歸案）4 秒窗過了就在這裡送，
        // 還在窗內就排下一次；兩個各算自己的到期時間，先到哪個就哪個先醒。
        val onlineDue = listOfNotNull(
            account.repository.flushOnlineTodoActions(),
            account.repository.flushOnlineDecisions(),
            // 票 #110：信稿改字與附件也在這裡送；4 秒窗過了才輪到它。
            account.repository.flushOnlineLetterActions(),
            account.repository.flushCrossBrandAssignments(),
            account.repository.flushOnlineAssignments(),
            // 票 #58：案情事實的改成已確認／稍後也在這裡送，4 秒窗過了才輪到它。
            account.repository.flushOnlineFactActions(),
            // 票 #224：更新狀況按完成後 4 秒窗過了才送 #223 的套用。
            account.repository.flushStatusUpdateApplies(),
        ).minOrNull()
        // 升級前留在佇列的舊列（票 #112）：照連網方式各送一次，沒有自己的排程。
        val drained = account.legacyDrain.drain()
        when (val next = MutationSyncDecision.next(drained, onlineDue)) {
            // 回執成功但補拉失敗（例如斷線）：不要等使用者點開草稿，Worker 自己退避重試。
            MutationSyncNext.Done ->
                if (account.draftEditor.refreshPendingDrafts()) {
                    if (onlineDue != null) MutationScheduler.schedule(context, onlineDue)
                    ListenableWorker.Result.success()
                } else {
                    ListenableWorker.Result.retry()
                }
            // 上游暫時失敗：交給 WorkManager 指數退避重試（同一個 client_mutation_id），
            // 不能再用 0 延遲把自己排回來，那樣會一直打上游。
            MutationSyncNext.Backoff -> ListenableWorker.Result.retry()
            is MutationSyncNext.Schedule -> {
                MutationScheduler.schedule(context, next.delayMs)
                ListenableWorker.Result.success()
            }
        }
    } catch (error: ApiException) {
        if (error.isUnauthorized) ListenableWorker.Result.failure() else ListenableWorker.Result.retry()
    }
    // 送完（成功、退避、失敗）都要等提醒重算做完才回報：Worker 一回來程序就可能被凍結，
    // 舊通知沒收、新鬧鐘沒排，之後也沒有人再算一次。
    account.awaitReminder()
    return result
}
