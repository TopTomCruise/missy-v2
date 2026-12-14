package com.toptomcruise.missy.v2.data.draft

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.toptomcruise.missy.v2.MissyApp
import java.util.concurrent.TimeUnit

object MutationScheduler {
    private const val WORK = "mutation-sync"

    /** 4 秒復原窗還沒過就等；0 表示立刻送（改信稿、補待查）。 */
    fun schedule(context: Context, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<MutationWorker>()
            .setInitialDelay(delayMs.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }
}

class MutationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // 醒來時跑的是「目前登入那一組」的佇列：換成別的帳號就叫不醒別人的工作，安靜結束。
        val account = (applicationContext as MissyApp).container.account ?: return Result.success()
        return try {
            when (val next = MutationSyncDecision.next(account.mutationSender.flush())) {
                // 回執成功但補拉失敗（例如斷線）：不要等使用者點開草稿，Worker 自己退避重試。
                MutationSyncNext.Done ->
                    if (account.draftEditor.refreshPendingDrafts()) Result.success() else Result.retry()
                // 上游暫時失敗：交給 WorkManager 指數退避重試（同一個 client_mutation_id），
                // 不能再用 0 延遲把自己排回來，那樣會一直打上游。
                MutationSyncNext.Backoff -> Result.retry()
                is MutationSyncNext.Schedule -> {
                    MutationScheduler.schedule(applicationContext, next.delayMs)
                    Result.success()
                }
            }
        } catch (error: com.toptomcruise.missy.v2.data.net.ApiException) {
            if (error.isUnauthorized) Result.failure() else Result.retry()
        }
    }
}
