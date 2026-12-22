package com.toptomcruise.missy.v2.data.draft

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/** 「請 Missy 改」的兩顆按鈕；[key] 是雲端認的代碼，[label] 是畫面上的字。 */
enum class RewriteChoice(val key: String, val label: String) {
    SHORTER("shorter", "短一點"),
    MORE_FORMAL("more_formal", "語氣正式一點"),
}

/**
 * 路上的改寫請求（letterId → 按了哪一顆的 [RewriteChoice.key]）。
 * 畫面的「改寫中」只看這一份：請求開始才有，結束（成功、失敗、取消）就拿掉。
 */
class RewriteRequests {
    private val state = MutableStateFlow<Map<String, String>>(emptyMap())
    val inFlight: StateFlow<Map<String, String>> = state

    /** 這封信已經有一筆在路上就回 false，呼叫的人不要再送。 */
    fun begin(letterId: String, ask: String): Boolean =
        letterId !in state.getAndUpdate { if (letterId in it) it else it + (letterId to ask) }

    fun end(letterId: String) = state.update { it - letterId }
}
