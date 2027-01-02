package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/**
 * 票 #499：收尾文案由手機依實際執行結果決定，不從模型文字猜「已做完」。
 */
internal data class ConcludedReply(
    val text: String,
    /** 只有模型或程式明確帶了整體完成句且全部寫成功時，才去掉各張卡前面的「加好了。／改好了。」避免重複。 */
    val clearCardPrefix: Boolean,
)

internal fun concludeReply(
    plan: ChatTurnResponse,
    allWritten: Boolean,
    silent: Boolean,
): ConcludedReply {
    val told = allWritten && !silent && plan.doneReply.isNotBlank()
    val text = when {
        told -> plan.doneReply
        allWritten && !silent -> plan.reply
        else -> plan.notes
    }
    return ConcludedReply(text = text, clearCardPrefix = told)
}

/** 依單一動作的實際 [ChatState] 產生完成文案；未寫成或失敗不回完成句子。 */
internal fun completionTextForState(state: ChatState): String = when (state) {
    ChatState.CREATED,
    ChatState.CONTACT_CREATED,
    ChatState.DEAL_CREATED,
    ChatState.DEAL_RENAMED_UNNAMED,
    ChatState.TODO_CREATED,
    -> CREATED_TEXT
    ChatState.RENAMED,
    ChatState.TODO_DUE_CHANGED,
    -> RENAMED_TEXT
    ChatState.PROFILE_SAVED -> "記住了。"
    ChatState.COMPANY_INFO_SAVED -> "記好了。"
    ChatState.DRAFT_ASSIGNED -> "歸好了。"
    ChatState.TODO_ASK_ANSWERED -> "已更新。"
    else -> ""
}

/** 依多筆動作的實際狀態組出結果摘要；若有任何一筆未成功，不宣稱全部完成。 */
internal fun completionSummary(states: List<ChatState>): String {
    if (states.isEmpty()) return ""
    val succeeded = states.count { it in WRITTEN }
    if (succeeded == 0) return ""
    if (succeeded < states.size) return "完成了 ${numberWithUnit(succeeded, "件")}，有 ${numberWithUnit(states.size - succeeded, "件")}沒做成。"
    val texts = states.map(::completionTextForState).filter(String::isNotBlank).distinct()
    return texts.singleOrNull() ?: "都處理好了。"
}
