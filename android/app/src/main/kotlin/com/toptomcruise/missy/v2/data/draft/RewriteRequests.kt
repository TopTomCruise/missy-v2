package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.RewriteAsk
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.data.db.Vault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update

/** 「請 Missy 改」的兩顆按鈕；[key] 是雲端認的代碼，[label] 是畫面上的字。 */
enum class RewriteChoice(val key: String, val label: String, val wire: RewriteAsk) {
    SHORTER("shorter", "短一點", RewriteAsk.REWRITE_ASK_SHORTER),
    MORE_FORMAL("more_formal", "語氣正式一點", RewriteAsk.REWRITE_ASK_MORE_FORMAL),
}

private fun latestRewriteKey(letterId: String) = "latest_rewrite:$letterId"

/** 記下這封信最後一次改出的是哪一筆：建議編號是亂數，看不出先後。鍵帶信稿編號，刪草稿時一起清。 */
fun Vault.markLatestRewrite(suggestion: Suggestion) =
    setSetting(latestRewriteKey(suggestion.letterId), suggestion.suggestionId)

/** 畫面要看的建議（票 #347）：改寫過的信只看最新那一筆，它決定掉了舊的也不再冒出來。 */
fun Vault.latestSuggestions(draftId: String): List<Suggestion> = suggestions(draftId).filter {
    val latest = setting(latestRewriteKey(it.letterId))
    latest == null || latest == it.suggestionId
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
