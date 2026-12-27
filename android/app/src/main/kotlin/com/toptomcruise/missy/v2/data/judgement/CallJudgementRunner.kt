package com.toptomcruise.missy.v2.data.judgement

import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException

/** 票 #483：一次判斷的結果；Retry 代表這通還沒判定，協調器先不要上傳放行。 */
sealed interface CallJudgementStep {
    data class Decided(val record: CallJudgementRecord) : CallJudgementStep
    data object Retry : CallJudgementStep
}

/**
 * 一通助手交來的通話只判斷一次：已有結果（含失敗類別）直接沿用，不重送模型、不覆蓋。
 * 判斷失敗與否都不會擋住後面的逐字稿與整理；這裡只寫結果類別與時間。
 * 票 #339／#385／#483：順序是短通話（收件時就略過）→已存聯絡人→以後都略過→只送開頭 3 分鐘問模型，
 * 只有短通話、符合規則或模型明確回 skip 才略過；斷網／逾時有上限重試，不第一次失敗就永久放行。
 * 已經上傳過任何一段或已有草稿的舊通話，不套規則也不略過。
 */
class CallJudgementRunner(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock = Clock.System,
    private val online: () -> Boolean = { true },
    private val log: (CallJudgementOutcome) -> Unit = {},
    private val mode: CallSkipMode = CallSkipMode.CURRENT,
) {
    suspend fun ensureJudged(recordingId: String): CallJudgementStep {
        vault.callJudgement(recordingId)?.let { existing ->
            clearRetry(recordingId)
            return CallJudgementStep.Decided(existing)
        }
        val segments = vault.segments(recordingId)
        val untouched = segments.all { it.state == ProcessingCoordinator.PHASE_LOCAL } &&
            vault.draftForRecording(recordingId) == null
        if (untouched) {
            vault.decideCallLocally(recordingId, clock.nowMs())?.let { decided ->
                decided.result?.let(log)
                return CallJudgementStep.Decided(decided)
            }
        }
        val first = segments.minByOrNull { it.idx }
        val audio = first?.let { runCatching { CallJudgementAudio.read(File(it.file_path)) }.getOrNull() }
        val outcome = when {
            audio == null -> CallJudgementOutcome.INVALID_AUDIO
            !online() -> CallJudgementOutcome.NETWORK
            else -> judge(recordingId, audio)
        }
        if (outcome == CallJudgementOutcome.NETWORK || outcome == CallJudgementOutcome.TIMEOUT) {
            val attempts = retryAttempts(recordingId) + 1
            if (attempts < MAX_ATTEMPTS) {
                vault.setSetting(retryKey(recordingId), attempts.toString())
                return CallJudgementStep.Retry
            }
        }
        val saved = vault.recordCallJudgementIfAbsent(
            recordingId,
            outcome,
            clock.nowMs(),
            skip = untouched && mode == CallSkipMode.SKIP && outcome == CallJudgementOutcome.PERSONAL,
        )
        log(saved.result ?: outcome)
        return CallJudgementStep.Decided(saved)
    }

    private suspend fun judge(recordingId: String, audio: ByteArray): CallJudgementOutcome =
        try {
            val response = api.judgeCall(recordingId, audio)
            when (response.result) {
                CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS -> CallJudgementOutcome.BUSINESS
                CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL -> CallJudgementOutcome.PERSONAL
                CallJudgementResult.CALL_JUDGEMENT_RESULT_UNCERTAIN -> CallJudgementOutcome.UNCERTAIN
                else -> CallJudgementOutcome.UNCERTAIN
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: ApiException) {
            classify(failure)
        } catch (_: SocketTimeoutException) {
            CallJudgementOutcome.TIMEOUT
        } catch (_: IOException) {
            CallJudgementOutcome.NETWORK
        } catch (_: Exception) {
            CallJudgementOutcome.FAILED
        }

    private fun classify(failure: ApiException): CallJudgementOutcome = when {
        failure.isQuota -> CallJudgementOutcome.QUOTA
        failure.status == 500 || failure.code == "internal" -> CallJudgementOutcome.SERVER_CONFIG
        failure.isTimeout -> CallJudgementOutcome.TIMEOUT
        failure.code == ApiException.CODE_NETWORK -> CallJudgementOutcome.NETWORK
        failure.status == 400 || failure.status == 413 -> CallJudgementOutcome.INVALID_AUDIO
        else -> CallJudgementOutcome.FAILED
    }

    private fun retryAttempts(recordingId: String): Int =
        vault.setting(retryKey(recordingId))?.toIntOrNull() ?: 0

    private fun clearRetry(recordingId: String) {
        if (vault.setting(retryKey(recordingId)) != null) vault.clearSetting(retryKey(recordingId))
    }

    private fun retryKey(recordingId: String): String = "call_judgement_attempts:$recordingId"

    private companion object {
        /** 斷網／逾時最多嘗試 3 次（含第一次），達上限才記下失敗並照常整理。 */
        const val MAX_ATTEMPTS = 3
    }
}
