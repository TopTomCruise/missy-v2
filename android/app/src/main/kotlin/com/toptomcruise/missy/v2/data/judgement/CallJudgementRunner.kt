package com.toptomcruise.missy.v2.data.judgement

import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.time.Clock
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.CancellationException

/**
 * 一通助手交來的通話只判斷一次：已有結果（含失敗類別）直接沿用，不重送模型、不覆蓋。
 * 判斷失敗與否都不會擋住後面的逐字稿與整理；這裡只寫結果類別與時間。
 */
class CallJudgementRunner(
    private val vault: Vault,
    private val api: CloudApi,
    private val clock: Clock = Clock.System,
    private val online: () -> Boolean = { true },
    private val log: (CallJudgementOutcome) -> Unit = {},
) {
    suspend fun ensureJudged(recordingId: String): CallJudgementRecord? {
        vault.callJudgement(recordingId)?.let { return it }
        val first = vault.segments(recordingId).minByOrNull { it.idx }
        val audio = first?.let { runCatching { CallJudgementAudio.read(File(it.file_path)) }.getOrNull() }
        val outcome = when {
            audio == null -> CallJudgementOutcome.INVALID_AUDIO
            !online() -> CallJudgementOutcome.NETWORK
            else -> judge(recordingId, audio)
        }
        val saved = vault.recordCallJudgementIfAbsent(recordingId, outcome, clock.nowMs())
        log(saved.result ?: outcome)
        return saved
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
}
