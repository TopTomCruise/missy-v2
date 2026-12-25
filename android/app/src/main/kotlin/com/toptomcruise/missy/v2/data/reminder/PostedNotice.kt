package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.DueReminderKey
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import org.json.JSONArray
import org.json.JSONObject

/**
 * 最後貼出去的那一則早上通知裡有什麼：之後做完哪一件，才知道要怎麼換掉它。
 * 只記編號與指紋，不記待辦內容或客戶名（那些每次都從現在的資料重取）。
 */
internal class PostedNotice(private val vault: Vault) {
    data class Entry(
        /** YYYY-MM-DD。 */
        val day: String,
        val due: List<DueReminderKey>,
        /** 「今天先追」那一段的指紋；沒有這一段是空字串。 */
        val chase: String,
    )

    fun read(): Entry? {
        val raw = vault.setting(KEY)?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val json = JSONObject(raw)
            val due = json.getJSONArray("due")
            Entry(
                day = json.getString("day"),
                due = (0 until due.length()).map { due.getJSONObject(it).let { item -> DueReminderKey(item.getString("todo"), item.getString("date")) } },
                chase = json.getString("chase"),
            )
        }.getOrNull()
    }

    fun write(notice: MorningNotice) {
        val due = JSONArray()
        notice.due.forEach { due.put(JSONObject().put("todo", it.todoId).put("date", it.dueDate)) }
        vault.setSetting(KEY, JSONObject().put("day", notice.day).put("due", due).put("chase", fingerprint(notice)).toString())
    }

    fun clear() = vault.setSetting(KEY, "")

    fun fingerprint(notice: MorningNotice): String = notice.chase?.hashCode()?.toString().orEmpty()

    private companion object {
        const val KEY = "morning_posted"
    }
}
