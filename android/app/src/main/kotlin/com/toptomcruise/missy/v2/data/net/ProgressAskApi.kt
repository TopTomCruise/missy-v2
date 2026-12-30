package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.AnswerProgressAskRequest
import com.toptomcruise.missy.v2.ListProgressAsksResponse
import com.toptomcruise.missy.v2.ProgressAskMutationResult
import com.toptomcruise.missy.v2.UndoProgressAskRequest
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal const val OLD_CLOUD_PROGRESS_ASK = "這個版本的雲端還沒有對話提問"

/** 票 #543：推進提問（查詢、回答、復原）；只走連網。 */
interface ProgressAskApi : CloudCallApi {
    suspend fun listProgressAsks(): ListProgressAsksResponse {
        val json = cloudCall("/v1/progress-asks", null)
            ?: throw ApiException("unsupported_action", 400, OLD_CLOUD_PROGRESS_ASK)
        return ListProgressAsksResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun answerProgressAsk(questionId: String, request: AnswerProgressAskRequest): ProgressAskMutationResult {
        val encoded = URLEncoder.encode(questionId, StandardCharsets.UTF_8.name())
        val json = cloudCall("/v1/progress-asks/$encoded/answer", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, OLD_CLOUD_PROGRESS_ASK)
        return ProgressAskMutationResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    suspend fun undoProgressAsk(questionId: String, request: UndoProgressAskRequest): ProgressAskMutationResult {
        val encoded = URLEncoder.encode(questionId, StandardCharsets.UTF_8.name())
        val json = cloudCall("/v1/progress-asks/$encoded/undo", ProtoJson.write(request))
            ?: throw ApiException("unsupported_action", 400, OLD_CLOUD_PROGRESS_ASK)
        return ProgressAskMutationResult.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
