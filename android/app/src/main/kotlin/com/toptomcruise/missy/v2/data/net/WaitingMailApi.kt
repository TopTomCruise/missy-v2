package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.MailCircleResponse
import com.toptomcruise.missy.v2.MailDoorbellRequest
import com.toptomcruise.missy.v2.MailDoorbellResponse
import com.toptomcruise.missy.v2.WaitingMailsResponse

/** 客戶回信通知用的「正在等回覆」清單與門鈴（票 #433、#453）。 */
interface WaitingMailApi : CloudCallApi {
    /** `GET /v1/mails/waiting`：寄件備份還沒處理完時雲端回空清單。 */
    suspend fun waitingMails(): WaitingMailsResponse {
        val json = cloudCall("/v1/mails/waiting", null) ?: return WaitingMailsResponse.getDefaultInstance()
        return WaitingMailsResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `GET /v1/mails/circle`：使用者寄過信的人（中斷 Gmail 後回空）。 */
    suspend fun mailCircle(): MailCircleResponse {
        val json = cloudCall("/v1/mails/circle", null) ?: return MailCircleResponse.getDefaultInstance()
        return MailCircleResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }

    /** `POST /v1/mails/doorbell`：門鈴觸發查一次圈內信（不動固定排程）。 */
    suspend fun checkMailDoorbell(email: String, name: String, stacked: Boolean): MailDoorbellResponse {
        val body = ProtoJson.write(
            MailDoorbellRequest.newBuilder().setEmail(email).setName(name).setStacked(stacked).build(),
        )
        val json = cloudCall("/v1/mails/doorbell", body) ?: return MailDoorbellResponse.getDefaultInstance()
        return MailDoorbellResponse.newBuilder().also { ProtoJson.parseInto(json, it) }.build()
    }
}
