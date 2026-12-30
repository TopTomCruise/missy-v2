package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.data.chat.ChatState

/** [ChatController] 一輪對話用到的固定清單與句子。 */

/** 「剛剛那家」往回看幾則有卡片的訊息。 */
internal const val RECENT_CARD_MESSAGES = 3
internal const val RENAMED_TEXT = "改好了。"
internal val WRITES = setOf(
    ChatAction.FieldsCase.BRAND_CREATE,
    ChatAction.FieldsCase.BRAND_RENAME,
    ChatAction.FieldsCase.CONTACT_CREATE,
    ChatAction.FieldsCase.DEAL_CREATE,
    ChatAction.FieldsCase.TODO_ADD,
    ChatAction.FieldsCase.TODO_CHANGE_DUE,
    ChatAction.FieldsCase.TODO_ASK_ANSWER,
    ChatAction.FieldsCase.WATCH_CREATE,
    ChatAction.FieldsCase.PROFILE_UPDATE,
    ChatAction.FieldsCase.COMPANY_INFO_SAVE,
    ChatAction.FieldsCase.COMPANY_INFO_UPDATE,
    ChatAction.FieldsCase.DRAFT_ASSIGN_BRAND,
)
internal val WRITTEN = setOf(
    ChatState.CREATED,
    ChatState.RENAMED,
    ChatState.CONTACT_CREATED,
    ChatState.DEAL_CREATED,
    ChatState.DEAL_RENAMED_UNNAMED,
    ChatState.TODO_CREATED,
    ChatState.TODO_DUE_CHANGED,
    ChatState.TODO_ASK_ANSWERED,
    ChatState.PROFILE_SAVED,
    ChatState.COMPANY_INFO_SAVED,
    ChatState.DRAFT_ASSIGNED,
)
internal const val RECORDING_FIRST = "先開始錄音了。更新狀況等錄完再跟我說。"
internal const val NOT_RECORDING = "錄音還沒開始。更新狀況晚點再跟我說。"
