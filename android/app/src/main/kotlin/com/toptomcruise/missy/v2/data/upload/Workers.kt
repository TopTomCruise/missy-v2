package com.toptomcruise.missy.v2.data.upload

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.toptomcruise.missy.v2.MissyApp
import com.toptomcruise.missy.v2.data.account.Accounts
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.net.ApiException
import java.io.File
import java.util.concurrent.TimeUnit

/** 任何網路（含行動網路）都自動送出；斷網時 WorkManager 等連線，不丟段落。 */
object ProcessingScheduler {
    private const val PREFIX = "processing:"

    /**
     * 排一次處理，帶著排它的帳號：醒來時才分得出是不是自己的。使用者按的重試、略過、整理與切回來的重排，
     * 都不能被「剛好還在跑的那一個」吃掉（它會因身分不符提早結束，之後就沒有人接手）。
     */
    fun enqueue(context: Context, workspaceId: String, recordingId: String) {
        enqueue(context, workspaceId, recordingId, ExistingWorkPolicy.APPEND_OR_REPLACE)
    }

    /** App 啟動時的重排：已經排著就不再疊一個（離線時每開一次 App 都多一個）。 */
    fun enqueueIfPending(context: Context, workspaceId: String, recordingId: String) {
        enqueue(context, workspaceId, recordingId, ExistingWorkPolicy.KEEP)
    }

    private fun enqueue(
        context: Context,
        workspaceId: String,
        recordingId: String,
        policy: ExistingWorkPolicy,
    ) {
        WorkManager.getInstance(context)
            .enqueueUniqueWork(workName(recordingId), policy, request(workspaceId, recordingId))
    }

    internal fun workName(recordingId: String): String = PREFIX + recordingId

    /** 測試看得到排進去的內容（[androidx.work.WorkInfo] 不含輸入資料）。 */
    internal fun request(workspaceId: String, recordingId: String): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<ProcessingWorker>()
            .setInputData(
                workDataOf(
                    ProcessingWorker.KEY_RECORDING_ID to recordingId,
                    ProcessingWorker.KEY_WORKSPACE_ID to workspaceId,
                ),
            )
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
}

class ProcessingWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as MissyApp).container
        // 沒有場次的工作沒事可做：一樣安靜結束（不能回 failure，會連累排在後面的工作）。
        val recordingId = inputData.getString(KEY_RECORDING_ID) ?: return Result.success()
        return processingWork(container.accounts, inputData.getString(KEY_WORKSPACE_ID), recordingId)
    }

    companion object {
        const val KEY_RECORDING_ID = "recording_id"
        const val KEY_WORKSPACE_ID = "workspace_id"
    }
}

/**
 * 工作醒來做什麼：只回答「這一輪做完了」或「等一下再叫我」，永遠不回 failure——
 * 回 failure 會讓 WorkManager 把排在後面的工作（正是使用者剛按的重試）一起作廢。
 * 失敗已經寫進資料庫；不是目前那一組、或登入過期，都安靜結束、不算失敗。
 */
internal suspend fun processingWork(accounts: Accounts, owner: String?, recordingId: String): ListenableWorker.Result {
    val account = accounts.accountForWork(owner, recordingId) ?: return ListenableWorker.Result.success()
    return try {
        when (account.processing.process(recordingId)) {
            is ProcessOutcome.Ready, ProcessOutcome.NothingToDo -> ListenableWorker.Result.success()
            // 還有段落沒傳完或網路錯：等一下再試。
            ProcessOutcome.Retry -> ListenableWorker.Result.retry()
            // 失敗與額度用完都已經記在資料庫，這一輪結束；重新登入或使用者按重試會再排一次。
            is ProcessOutcome.Failed -> ListenableWorker.Result.success()
        }
    } catch (error: ApiException) {
        if (error.isUnauthorized) ListenableWorker.Result.success() else ListenableWorker.Result.retry()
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
        // 保留期限跟登入無關：走過這支手機每一個帳號的資料庫，沒登入、登入的是別人時也照清。
        container.accounts.cleanupExpired(container.clock.nowMs())
        return Result.success()
    }
}

/**
 * 一個帳號的到期清理：原音 7 天、逐字稿 30 天，草稿依契約保留。
 * 重跑結果一樣；還沒傳完就到期也照規則清原音（不改既有規則）。
 */
object RetentionCleanup {
    fun run(vault: Vault, filesDir: File, nowMs: Long) {
        for (session in vault.expiredAudioSessions(nowMs)) {
            for (segment in vault.segments(session.recording_id)) {
                if (segment.audio_removed == 1L) continue
                runCatching { File(segment.file_path).delete() }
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
            File(filesDir, "recordings/${session.recording_id}").deleteRecursively()
            // 交接進來的場次放在帳號目錄底下（票 #181）：同一個保留期，一起清掉。
            com.toptomcruise.missy.v2.data.handoff.CallHandoffFiles
                .directory(filesDir, session.workspace_id, session.recording_id)
                .deleteRecursively()
        }
        for (session in vault.expiredTranscriptSessions(nowMs)) {
            vault.deleteTranscript(session.recording_id)
            // 結構化筆記（草稿）依契約保留；只清逐字稿本體。
        }
        vault.putSetting(KEY_LAST_CLEANUP, nowMs.toString())
    }

    const val KEY_LAST_CLEANUP = "last_cleanup_at"

    init {
        // 保留期限常數與清理同檔，避免有人只改其中一邊。
        check(Retention.AUDIO_MS == 7L * 24 * 60 * 60 * 1000) { "原音保留期必須是七天" }
    }
}
