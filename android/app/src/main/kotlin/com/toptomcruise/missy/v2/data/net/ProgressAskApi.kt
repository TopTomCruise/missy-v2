package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.ListProgressAsksResponse
import com.toptomcruise.missy.v2.ProgressAskMutationResult

internal const val OLD_CLOUD_PROGRESS_ASK = "這個版本的雲端還沒有對話提問"

/** 票 #543：推進提問（查詢、回答、復原）；只走連網。 */
interface ProgressAskApi {
    suspend fun listProgressAsks(): ListProgressAsksResponse =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_PROGRESS_ASK)

    suspend fun answerProgressAsk(questionId: String, bodyJson: String): ProgressAskMutationResult =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_PROGRESS_ASK)

    suspend fun undoProgressAsk(questionId: String, bodyJson: String): ProgressAskMutationResult =
        throw ApiException("unsupported_action", 400, OLD_CLOUD_PROGRESS_ASK)
}
