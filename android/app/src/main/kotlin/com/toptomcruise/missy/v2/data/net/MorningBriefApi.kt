package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.MorningBrief
import com.toptomcruise.missy.v2.Receipt

/** 型別解析寫在各自介面裡的端點共用這一條。 */
interface CloudCallApi {
    /** 打一次端點，[bodyJson] 為 null 是讀取；沒有接雲端的實作回 null。 */
    suspend fun cloudCall(path: String, bodyJson: String?): String? = null
}

/** 首頁「今天先追」的兩個端點（票 #431）。 */
interface MorningBriefApi : CloudCallApi {
    /** `GET /v1/brief`：今天早上的那一份。 */
    suspend fun morningBrief(): MorningBrief {
        val json = cloudCall("/v1/brief", null) ?: return MorningBrief.getDefaultInstance()
        return MorningBrief.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/brief/items/:itemId/actions`：明天再提與移除。 */
    suspend fun morningBriefAction(itemId: String, bodyJson: String): Receipt {
        val json = cloudCall("/v1/brief/items/$itemId/actions", bodyJson)
            ?: throw ApiException("unsupported_action", 400, "這個版本的雲端還沒有今天先追")
        return Receipt.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
