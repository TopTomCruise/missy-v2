package com.toptomcruise.missy.v2.data.chat

/** 票 #419：對話查到、手機沒有的那一筆，跟雲端讀一次的結果。 */
enum class CloudRead {
    /** 讀到了（雲端說沒有也算）：手機上還是沒有就是刪掉了。 */
    DONE,
    FAILED,
    /** 這一案還在送出，不能說它不在。 */
    SENDING,
}
