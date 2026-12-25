package com.toptomcruise.missy.v2.data.net

/** 早報待確認來信的動作端點（票 #433 PR 3）。 */
interface PendingMailApi : CloudCallApi {
    /** `POST /v1/mails/pending/:mailId/actions`：歸到品牌／新增品牌／不是客戶。 */
    suspend fun pendingMailAction(mailId: String, bodyJson: String): Boolean {
        cloudCall("/v1/mails/pending/$mailId/actions", bodyJson) ?: return false
        return true
    }
}
