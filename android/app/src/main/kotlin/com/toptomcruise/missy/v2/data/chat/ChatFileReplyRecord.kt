package com.toptomcruise.missy.v2.data.chat

import org.json.JSONArray
import org.json.JSONObject

/** 一個看不太清楚的值；他確認或改過才算數。 */
data class ChatUnclearValue(val label: String, val value: String, val hint: String, val confirmed: Boolean = false)

/**
 * 票 #527：Missy 看過檔案講的那一則（存在 [ChatEntry.actions]，整則只留一天）。
 * [ask]＝在問他要記成公司資料還是只看這次；[chosen]＝他選過了，鈕收掉。
 */
data class ChatFileReplyRecord(
    val points: List<String> = emptyList(),
    val unclear: List<ChatUnclearValue> = emptyList(),
    val ask: Boolean = false,
    val chosen: Boolean = false,
    /** 那句回覆是讀出來的回答（不是「讀不出來」之類的提示）。 */
    val answered: Boolean = false,
) {
    fun write(): String = JSONObject()
        .put("points", JSONArray(points))
        .put(
            "unclear",
            JSONArray(unclear.map { JSONObject().put("label", it.label).put("value", it.value).put("hint", it.hint).put("confirmed", it.confirmed) }),
        )
        .put("ask", ask)
        .put("chosen", chosen)
        .put("answered", answered)
        .toString()

    companion object {
        fun parse(json: String?): ChatFileReplyRecord? = runCatching {
            val saved = JSONObject(checkNotNull(json))
            val points = saved.getJSONArray("points")
            val unclear = saved.getJSONArray("unclear")
            ChatFileReplyRecord(
                points = List(points.length()) { points.getString(it) },
                unclear = List(unclear.length()) { index ->
                    val row = unclear.getJSONObject(index)
                    ChatUnclearValue(row.getString("label"), row.getString("value"), row.optString("hint"), row.optBoolean("confirmed"))
                },
                ask = saved.optBoolean("ask"),
                chosen = saved.optBoolean("chosen"),
                answered = saved.optBoolean("answered"),
            )
        }.getOrNull()
    }
}
