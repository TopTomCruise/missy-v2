package com.toptomcruise.missy.v2.data.push

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.toptomcruise.missy.v2.MissyApp
import java.util.concurrent.TimeUnit

/** 票 #487：離線登出／換帳號時沒送達的權杖註銷；有網路就重試，重開 App 也會再試。 */
object PushRevokeScheduler {
    private const val WORK = "push-revoke"

    fun enqueue(context: Context) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request())
    }

    internal fun request(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<PushRevokeWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            .build()
}

class PushRevokeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as? MissyApp)?.container ?: return Result.success()
        container.accounts.revokePendingPushRevocations()
        if (!container.accounts.hasPendingPushRevocations()) return Result.success()
        return if (runAttemptCount + 1 >= MAX_ATTEMPTS) Result.success() else Result.retry()
    }

    private companion object {
        const val MAX_ATTEMPTS = 5
    }
}
