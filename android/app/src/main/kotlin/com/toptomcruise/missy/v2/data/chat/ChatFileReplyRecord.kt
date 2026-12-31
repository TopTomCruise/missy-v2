package com.toptomcruise.missy.v2.data.chat

import org.json.JSONArray
import org.json.JSONObject

/** 一個看不太清楚的值；他確認或改過才算數。 */
data class ChatUnclearValue(val label: String, val value: String, val hint: String, val confirmed: Boolean = false, val page: Int = 0)

/**
 * PDF 讀到哪裡。[remaining]＝還沒讀到的頁（含送了但模型沒看到的）；[save]＝這次是要記成公司資料；
 * [plan]＝讀完（或停下）才做的那一份動作（proto JSON），做完清掉。
 */
data class ChatPdfRead(
    val total: Int,
    val remaining: List<Int>,
    val save: Boolean,
    val plan: String? = null,
    /** 他按了「先不讀了」。 */
    val stopped: Boolean = false,
    /** 停下來是因為供應商這陣子讀不了。 */
    val later: Boolean = false,
    /** 讀到過可以記的條目。 */
    val found: Boolean = false,
    /** 前幾輪已經做過幾個動作：之後的動作往後排，卡片編號才不會撞到做過的。 */
    val done: Int = 0,
    /** 記公司資料時各批的提醒（沒記成的、看不清楚的）。 */
    val notes: List<String> = emptyList(),
    /** [notes] 裡前幾則已經寫在結果卡那句話裡。 */
    val told: Int = 0,
)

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
    /** 與 [points] 平行：PDF 出自第幾頁（0＝說不準）；圖片是空的。 */
    val pages: List<Int> = emptyList(),
    val pdf: ChatPdfRead? = null,
) {
    fun write(): String = JSONObject()
        .put("points", JSONArray(points))
        .put(
            "unclear",
            JSONArray(
                unclear.map {
                    JSONObject().put("label", it.label).put("value", it.value).put("hint", it.hint).put("confirmed", it.confirmed).put("page", it.page)
                },
            ),
        )
        .put("pages", JSONArray(pages))
        .putOpt(
            "pdf",
            pdf?.let {
                JSONObject().put("total", it.total).put("remaining", JSONArray(it.remaining)).put("save", it.save)
                    .putOpt("plan", it.plan).put("stopped", it.stopped).put("later", it.later).put("found", it.found).put("done", it.done).put("notes", JSONArray(it.notes)).put("told", it.told)
            },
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
                    ChatUnclearValue(row.getString("label"), row.getString("value"), row.optString("hint"), row.optBoolean("confirmed"), row.optInt("page"))
                },
                ask = saved.optBoolean("ask"),
                chosen = saved.optBoolean("chosen"),
                answered = saved.optBoolean("answered"),
                pages = ints(saved.optJSONArray("pages")),
                pdf = saved.optJSONObject("pdf")?.let {
                    ChatPdfRead(
                        total = it.getInt("total"),
                        remaining = ints(it.getJSONArray("remaining")),
                        save = it.getBoolean("save"),
                        plan = it.optString("plan").takeIf(String::isNotEmpty),
                        stopped = it.optBoolean("stopped"),
                        later = it.optBoolean("later"),
                        found = it.optBoolean("found"),
                        done = it.optInt("done"),
                        notes = it.optJSONArray("notes")?.let { array -> List(array.length(), array::getString) }.orEmpty(),
                        told = it.optInt("told"),
                    )
                },
            )
        }.getOrNull()

        private fun ints(array: JSONArray?): List<Int> = array?.let { List(it.length()) { index -> it.getInt(index) } }.orEmpty()
    }
}
