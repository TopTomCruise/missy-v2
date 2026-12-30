package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.draft.MutationRejection

/**
 * 重試的結果：成功了（新的一筆 [Retried.clientMutationId]，[Retried.baseRevision] 是它的 base）、
 * 那一筆已經不是被拒絕（id 沒有換）、或補拉／重排失敗。
 * 畫面只留舊 id 的「正在送出」到快照真的換掉為止；失敗與沒換 id 才需要解鎖。
 */
sealed interface RetryOutcome {
    data class Retried(val clientMutationId: String, val baseRevision: Long?) : RetryOutcome
    data object NotRejected : RetryOutcome
    data object Failed : RetryOutcome
}

/**
 * 改期限區要顯示什麼：只從佇列上那一筆回覆與卡片版號推出來，畫面快照不參與判斷。
 * 使用者打的字是新的一筆之前，狀態都照這裡走；離線、重試、重開看到的是同一個來源。
 */
sealed interface DueReplyState {
    /** 佇列上沒有回覆，這一頁也沒有送出過（或已經收掉）。 */
    data object None : DueReplyState

    /** 佇列上有一筆回覆在等：顯示等待，字以佇列為準。 */
    data class Waiting(val text: String) : DueReplyState

    /** 佇列上那一筆被拒絕：可以改字再送或按叉放棄；版本衝突只能重送原本那句。 */
    data class Rejected(
        val text: String,
        val rejection: MutationRejection?,
        val clientMutationId: String,
    ) : DueReplyState

    /** 佇列已經沒有這一筆：confirmed 代表卡片版號正好是這一筆的下一版（真的讀懂並改好了）。 */
    data class Settled(val text: String, val confirmed: Boolean) : DueReplyState
}
