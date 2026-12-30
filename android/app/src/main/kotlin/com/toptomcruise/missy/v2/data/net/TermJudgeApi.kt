package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.JudgeTermsRequest
import com.toptomcruise.missy.v2.JudgeTermsResponse

/** 票 #578：`POST /v1/terms/judge`，問這次改動是不是在改聽錯字。雲端不留內容。 */
interface TermJudgeApi : CloudCallApi {
    suspend fun judgeTerms(request: JudgeTermsRequest): JudgeTermsResponse {
        val json = cloudCall("/v1/terms/judge", ProtoJson.write(request))
            ?: throw java.io.IOException("雲端沒有回傳判斷結果")
        return JudgeTermsResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
