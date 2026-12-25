package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.WaitingMailsResponse

/** 客戶回信通知用的「正在等回覆」清單（票 #433）。 */
interface WaitingMailApi : CloudCallApi {
    /** `GET /v1/mails/waiting`：寄件備份還沒處理完時雲端回空清單。 */
    suspend fun waitingMails(): WaitingMailsResponse {
        val json = cloudCall("/v1/mails/waiting", null) ?: return WaitingMailsResponse.getDefaultInstance()
        return WaitingMailsResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
