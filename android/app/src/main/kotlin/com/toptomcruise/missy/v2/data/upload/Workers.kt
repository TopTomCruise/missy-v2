package com.toptomcruise.missy.v2.data.upload

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.toptomcruise.missy.v2.MissyApp
import com.toptomcruise.missy.v2.data.domain.Retention
import java.util.concurrent.TimeUnit

/** 任何網路（含行動網路）都自動送出；斷網時 WorkManager 等連線，不丟段落。 */
object ProcessingScheduler {
    private const val PREFIX = "processing:"

    fun enqueue(context: Context, recordingId: String) {
        val request = OneTimeWorkRequestBuilder<ProcessingWorker>()
            .setInputData(workDataOf(ProcessingWorker.KEY_RECORDING_ID to recordingId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(PREFIX + recordingId, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

class ProcessingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MissyApp).container
        val recordingId = inputData.getString(KEY_RECORDING_ID) ?: return Result.failure()
        // 只有目前登入那一組才看得到這一場；不是就安靜結束，不動別人的資料。
        val account = container.account ?: return Result.success()
        return try {
            when (account.processing.process(recordingId)) {
                is ProcessOutcome.Ready, ProcessOutcome.NothingToDo -> Result.success()
                ProcessOutcome.Retry -> Result.retry()
                is ProcessOutcome.Failed -> Result.failure()
            }
        } catch (error: com.toptomcruise.missy.v2.data.net.ApiException) {
            if (error.isUnauthorized) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val KEY_RECORDING_ID = "recording_id"
    }
}

/** 每日清理：原音 7 天、逐字稿 30 天（ARCHITECTURE 2），只動 app 沙盒。 */
object CleanupScheduler {
    private const val WORK = "retention-cleanup"

    fun enqueue(context: Context) {
        val request = PeriodicWorkRequestBuilder<CleanupWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(1, TimeUnit.HOURS)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}

class CleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MissyApp).container
        val now = container.clock.nowMs()
        // 每日清理跟在目前帳號那一組上（跨帳號的清理排程留給 #26）。
        val vault = container.account?.vault ?: return Result.success()
        for (session in vault.expiredAudioSessions(now)) {
            for (segment in vault.segments(session.recording_id)) {
                if (segment.audio_removed == 1L) continue
                runCatching { java.io.File(segment.file_path).delete() }
                vault.updateSegment(
                    recordingId = session.recording_id,
                    index = segment.idx.toInt(),
                    state = segment.state,
                    attempts = segment.attempts.toInt(),
                    failure = segment.failure,
                    transcribedAt = segment.transcribed_at,
                    audioRemoved = true,
                )
            }
            java.io.File(container.appContext.filesDir, "recordings/${session.recording_id}").deleteRecursively()
        }
        for (session in vault.expiredTranscriptSessions(now)) {
            vault.deleteTranscript(session.recording_id)
            // 結構化筆記（草稿）依契約保留；只清逐字稿本體。
        }
        vault.putSetting(KEY_LAST_CLEANUP, now.toString())
        return Result.success()
    }

    companion object {
        const val KEY_LAST_CLEANUP = "last_cleanup_at"
        init {
            // 保留期限常數與 Worker 同檔，避免有人只改其中一邊。
            check(Retention.AUDIO_MS == 7L * 24 * 60 * 60 * 1000) { "原音保留期必須是七天" }
        }
    }
}
