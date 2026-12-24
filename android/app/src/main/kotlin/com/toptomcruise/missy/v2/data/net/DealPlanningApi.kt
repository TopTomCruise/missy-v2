package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.DealProgressMutationResult
import com.toptomcruise.missy.v2.ExpectedCloseMutationResult

internal const val EXPECTED_CLOSE_UNSUPPORTED = "這個版本的雲端還不能改預期成交日"
internal const val PROGRESS_UNSUPPORTED = "這個版本的雲端還不能記推進清單"

/** 商機的預期成交日與推進清單（票 #412、#413）；雲端還沒有這些端點的照實說。 */
interface DealPlanningApi {
    /** `POST /v1/deals/:dealId/expected-close`（票 #412）：填或清除預期成交日。 */
    suspend fun setExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult =
        throw ApiException("unsupported_action", 400, EXPECTED_CLOSE_UNSUPPORTED)

    /** 撤掉最後一次改動（4 秒復原）。 */
    suspend fun undoExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult =
        throw ApiException("unsupported_action", 400, EXPECTED_CLOSE_UNSUPPORTED)

    /** 「改用」或「略過」會後草稿的建議日期。 */
    suspend fun decideExpectedClose(dealId: String, bodyJson: String): ExpectedCloseMutationResult =
        throw ApiException("unsupported_action", 400, EXPECTED_CLOSE_UNSUPPORTED)

    /** `POST /v1/deals/:dealId/progress`（票 #413）：勾、取消、填或清掉推進清單的一項。 */
    suspend fun setDealProgress(dealId: String, bodyJson: String): DealProgressMutationResult =
        throw ApiException("unsupported_action", 400, PROGRESS_UNSUPPORTED)

    /** 按掉「建議進入下一階」。 */
    suspend fun dismissDealStageSuggestion(dealId: String, bodyJson: String): DealProgressMutationResult =
        throw ApiException("unsupported_action", 400, PROGRESS_UNSUPPORTED)

    suspend fun decideDealProgressCandidate(dealId: String, bodyJson: String): DealProgressMutationResult =
        throw ApiException("unsupported_action", 400, PROGRESS_UNSUPPORTED)
}
