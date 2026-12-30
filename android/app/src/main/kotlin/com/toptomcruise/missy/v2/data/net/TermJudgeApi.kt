package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.JudgeTermsRequest
import com.toptomcruise.missy.v2.JudgeTermsResponse
import okhttp3.RequestBody
import okio.BufferedSink

/** 票 #578：`POST /v1/terms/judge`，問這次改動是不是在改聽錯字。雲端不留內容。 */
interface TermJudgeApi : CloudCallApi {
    /** 帶逐字稿的那一打：只打一次，不跟隨轉址、不重送。 */
    suspend fun cloudCallOnce(path: String, bodyJson: String): String? = cloudCall(path, bodyJson)

    suspend fun judgeTerms(request: JudgeTermsRequest): JudgeTermsResponse {
        val json = cloudCallOnce("/v1/terms/judge", ProtoJson.write(request))
            ?: throw java.io.IOException("雲端沒有回傳判斷結果")
        return JudgeTermsResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}

/** OkHttp 遇到 503 `Retry-After: 0`、408 或斷線會自己重送；標成只能送一次就不會。 */
internal fun RequestBody.sendOnce(): RequestBody = object : RequestBody() {
    override fun contentType() = this@sendOnce.contentType()
    override fun contentLength() = this@sendOnce.contentLength()
    override fun isOneShot() = true
    override fun writeTo(sink: BufferedSink) = this@sendOnce.writeTo(sink)
}
