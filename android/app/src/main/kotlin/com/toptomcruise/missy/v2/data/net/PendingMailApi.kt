package com.toptomcruise.missy.v2.data.net

/** 早報待確認來信的動作端點（票 #433 PR 3）。 */
interface PendingMailApi : CloudCallApi {
    /** `POST /v1/mails/pending/:mailId/actions`：歸到品牌／新增品牌／不是客戶。 */
    suspend fun pendingMailAction(mailId: String, bodyJson: String): Boolean {
        cloudCall("/v1/mails/pending/$mailId/actions", bodyJson) ?: return false
        return true
    }

    /** `POST /v1/gmail/expiry-notice/ack`：使用者畫面真的看到刪前提醒後才標已提醒（票 #466）。 */
    suspend fun ackGmailExpiryNotice(): Boolean {
        cloudCall("/v1/gmail/expiry-notice/ack", "{}") ?: return false
        return true
    }
}
