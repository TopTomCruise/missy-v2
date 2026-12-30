package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskStatus

/** 首頁「要你回答」的三種卡：待答、已回答可復原、等你確認標成交。 */
internal fun homeAskFixture(): HomeProgressAsks {
    val open = ProgressAskView(
        questionId = "q_open", dealId = "deal_wudian", brandName = "晴禾選品", dealName = "五店擴點", question = "晴禾的報價送出去了嗎？", reason = "林經理說下週一預算要送審",
        options = listOf(
            ProgressAskOptionView(ProgressAskIntent.PROGRESS_ASK_INTENT_DONE, "送了"),
            ProgressAskOptionView(ProgressAskIntent.PROGRESS_ASK_INTENT_NOT_YET, "還沒"),
        ),
        sourceTimecode = "看會議", sourceSummary = "下週一預算要送審", draftId = "draft_1",
    )
    val answered = open.copy(
        questionId = "q_done", question = "合約簽回來了嗎？", sourceTimecode = "",
        status = ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED, answerText = "簽回來了",
        recordedText = "已記下：合約與報價簽回", canUndo = true,
    )
    val won = answered.copy(questionId = "q_won", question = "尾款收到了嗎？", answerText = "收到了", needsWonConfirm = true, canUndo = false)
    return HomeProgressAsks(listOf(open, answered, won), canAct = true)
}
