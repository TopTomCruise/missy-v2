package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.AnswerProgressAskRequest
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.ProgressAsk
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskMutationResult
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.UndoProgressAskRequest
import com.toptomcruise.missy.v2.data.net.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 票 #543：推進提問的讀取與寫入結果（正本在雲端，全部只走連網）。 */
sealed interface ProgressAskListResult {
    data class Ok(val questions: List<ProgressAsk>) : ProgressAskListResult
    data class Failed(val message: String) : ProgressAskListResult
}

sealed interface ProgressAskWriteResult {
    data class Saved(val result: ProgressAskMutationResult) : ProgressAskWriteResult
    data class Conflict(val current: ProgressAsk?) : ProgressAskWriteResult
    data class Failed(val message: String) : ProgressAskWriteResult
}

private const val PROGRESS_ASK_OFFLINE = "沒有網路，連上後再試"
private const val PROGRESS_ASK_UNAVAILABLE = "連不上雲端，稍後再試"

/**
 * 這句依據在本機逐字稿裡是不是真的有人說過：同一位講者的連續句子可接起來，空白不計。
 * 雲端判斷提問時看不到逐字稿，所以只有手機能確認能不能標「原話」。
 */
suspend fun MissyRepository.progressAskQuoteSaid(draftId: String, quote: String): Boolean = withContext(Dispatchers.IO) {
    val needle = quote.withoutSpaces()
    if (needle.isEmpty()) return@withContext false
    val recordingId = vault.draftRow(draftId)?.recording_id ?: return@withContext false
    val turns = mutableListOf<StringBuilder>()
    var speaker: String? = null
    for (line in vault.transcriptLines(recordingId)) {
        if (line.speaker_label != speaker) {
            speaker = line.speaker_label
            turns += StringBuilder()
        }
        turns.last().append(line.text.withoutSpaces())
    }
    turns.any { needle in it }
}

private fun String.withoutSpaces(): String = filterNot { it.isWhitespace() }

suspend fun MissyRepository.listProgressAsks(): ProgressAskListResult {
    val api = cloudApi ?: return ProgressAskListResult.Failed(PROGRESS_ASK_UNAVAILABLE)
    if (!connectivity.isOnlineNow()) return ProgressAskListResult.Failed(PROGRESS_ASK_OFFLINE)
    return try {
        ProgressAskListResult.Ok(api.listProgressAsks().questionsList)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        ProgressAskListResult.Failed(error.message.orEmpty().ifBlank { PROGRESS_ASK_UNAVAILABLE })
    } catch (_: Exception) {
        ProgressAskListResult.Failed(PROGRESS_ASK_UNAVAILABLE)
    }
}

suspend fun MissyRepository.answerProgressAsk(
    questionId: String,
    intent: ProgressAskIntent,
    answerText: String,
    baseRevision: Long,
    clientMutationId: String,
    today: String,
): ProgressAskWriteResult {
    val api = cloudApi ?: return ProgressAskWriteResult.Failed(PROGRESS_ASK_UNAVAILABLE)
    if (!connectivity.isOnlineNow()) return ProgressAskWriteResult.Failed(PROGRESS_ASK_OFFLINE)
    val request = AnswerProgressAskRequest.newBuilder()
        .setMutation(
            MutationRef.newBuilder()
                .setWorkspaceId(workspaceId)
                .setClientMutationId(clientMutationId)
                .setEntityId(questionId)
                .setBaseRevision(baseRevision),
        )
        .setAnswerText(answerText)
        .setChosenIntent(intent)
        .setToday(today)
        .build()
    return runProgressAskWrite { api.answerProgressAsk(questionId, request) }
}

suspend fun MissyRepository.undoProgressAsk(
    questionId: String,
    baseRevision: Long,
    clientMutationId: String,
): ProgressAskWriteResult {
    val api = cloudApi ?: return ProgressAskWriteResult.Failed(PROGRESS_ASK_UNAVAILABLE)
    if (!connectivity.isOnlineNow()) return ProgressAskWriteResult.Failed(PROGRESS_ASK_OFFLINE)
    val request = UndoProgressAskRequest.newBuilder()
        .setMutation(
            MutationRef.newBuilder()
                .setWorkspaceId(workspaceId)
                .setClientMutationId(clientMutationId)
                .setEntityId(questionId)
                .setBaseRevision(baseRevision),
        )
        .build()
    return runProgressAskWrite { api.undoProgressAsk(questionId, request) }
}

private suspend fun runProgressAskWrite(call: suspend () -> ProgressAskMutationResult): ProgressAskWriteResult =
    try {
        val result = call()
        when (result.receipt.status) {
            ReceiptStatus.RECEIPT_STATUS_CONFLICT ->
                ProgressAskWriteResult.Conflict(result.takeIf { it.hasQuestion() }?.question)
            ReceiptStatus.RECEIPT_STATUS_APPLIED -> ProgressAskWriteResult.Saved(result)
            else -> ProgressAskWriteResult.Failed(PROGRESS_ASK_UNAVAILABLE)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        if (error.status == 409) ProgressAskWriteResult.Conflict(null)
        else ProgressAskWriteResult.Failed(error.message.orEmpty().ifBlank { PROGRESS_ASK_UNAVAILABLE })
    } catch (_: Exception) {
        ProgressAskWriteResult.Failed(PROGRESS_ASK_UNAVAILABLE)
    }
