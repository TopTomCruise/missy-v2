package com.toptomcruise.missy.v2.data.prep

import com.toptomcruise.missy.v2.MeetingPrepResponse
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson
import org.json.JSONArray
import org.json.JSONObject

/** 使用者明確確認過的「會議 → 商機」對應。系統建議絕對不可直接寫進這個結構。 */
data class ConfirmedMeetingDeal(
    val brandId: String,
    val brandName: String,
    val dealId: String,
    val dealName: String,
    val confirmedAtMs: Long,
)

/**
 * 票 #435／#200：會議對應商機與離線簡報快取。
 * - 存在各帳號自己的 Vault `local_setting`（跟 `CalendarStore`、`ArmedStore`、`ToldNotices` 同樣隔離、免升 SQLDelight schema）。
 * - 只存使用者確認過的對應：單次行程用 occurrenceKey，重複會議另存 seriesKey `(calendarId|eventId)` 讓下一場自動帶入。
 * - 雲端回的建議永遠只放記憶體，按確認才呼叫 [confirm]。
 * - 簡報快取（最多 20 場）供斷網時顯示上次成功讀到的「上次談到哪」與「這次要問」。
 */
class MeetingMappingStore(private val vault: Vault) {
    /** 依 occurrence 優先、其次同系列重複會議。 */
    fun resolve(event: CalendarEvent): ConfirmedMeetingDeal? {
        val occ = occurrences()
        occ[event.storageString()]?.let { return it }
        val seriesKey = seriesKeyOf(event) ?: return null
        return series()[seriesKey]
    }

    /** 只有 occurrenceKey（例如開始錄音或只有字串鍵時）查確認過的對應。 */
    fun resolveByKey(occurrenceKey: String, recurringSeriesKey: String? = null): ConfirmedMeetingDeal? {
        if (occurrenceKey.isNotBlank()) {
            occurrences()[occurrenceKey]?.let { return it }
        }
        if (!recurringSeriesKey.isNullOrBlank()) {
            series()[recurringSeriesKey]?.let { return it }
        }
        // 退回從 occurrenceKey（calendarId|eventId|instanceStartMs）解析 seriesKey，只在曾存過 series 時命中。
        val parts = occurrenceKey.split('|')
        if (parts.size == 3) {
            series()["${parts[0]}|${parts[1]}"]?.let { return it }
        }
        return null
    }

    fun confirm(event: CalendarEvent, mapping: ConfirmedMeetingDeal) {
        vault.transaction {
            val occ = occurrences().toMutableMap()
            occ[event.storageString()] = mapping
            saveMap(KEY_OCCURRENCES, occ)
            seriesKeyOf(event)?.let { sKey ->
                val ser = series().toMutableMap()
                ser[sKey] = mapping
                saveMap(KEY_SERIES, ser)
            }
        }
    }

    fun clear(event: CalendarEvent) {
        vault.transaction {
            val occ = occurrences().toMutableMap()
            occ.remove(event.storageString())
            saveMap(KEY_OCCURRENCES, occ)
            seriesKeyOf(event)?.let { sKey ->
                val ser = series().toMutableMap()
                ser.remove(sKey)
                saveMap(KEY_SERIES, ser)
            }
        }
    }

    fun saveCachedResponse(occurrenceKey: String, response: MeetingPrepResponse) {
        if (occurrenceKey.isBlank()) return
        val map = cacheRaw().toMutableMap()
        map.remove(occurrenceKey)
        map[occurrenceKey] = ProtoJson.write(response)
        while (map.size > MAX_CACHE) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
        val obj = JSONObject()
        map.forEach { (k, v) -> obj.put(k, v) }
        vault.putSetting(KEY_CACHE, obj.toString())
    }

    fun cachedResponse(occurrenceKey: String): MeetingPrepResponse? {
        val raw = cacheRaw()[occurrenceKey] ?: return null
        return runCatching {
            MeetingPrepResponse.newBuilder().also { ProtoJson.parseInto(raw, it) }.build()
        }.getOrNull()
    }

    private fun occurrences(): Map<String, ConfirmedMeetingDeal> = loadMap(KEY_OCCURRENCES)
    private fun series(): Map<String, ConfirmedMeetingDeal> = loadMap(KEY_SERIES)

    private fun loadMap(key: String): Map<String, ConfirmedMeetingDeal> {
        val raw = vault.setting(key) ?: return emptyMap()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyMap()
        val out = linkedMapOf<String, ConfirmedMeetingDeal>()
        for (entryKey in obj.keys()) {
            val item = obj.optJSONObject(entryKey) ?: continue
            val brandId = item.optString("brandId")
            val dealId = item.optString("dealId")
            if (brandId.isBlank() || dealId.isBlank()) continue
            out[entryKey] = ConfirmedMeetingDeal(
                brandId = brandId,
                brandName = item.optString("brandName"),
                dealId = dealId,
                dealName = item.optString("dealName"),
                confirmedAtMs = item.optLong("confirmedAtMs", 0L),
            )
        }
        return out
    }

    private fun saveMap(key: String, map: Map<String, ConfirmedMeetingDeal>) {
        val obj = JSONObject()
        map.forEach { (k, v) ->
            obj.put(
                k,
                JSONObject()
                    .put("brandId", v.brandId)
                    .put("brandName", v.brandName)
                    .put("dealId", v.dealId)
                    .put("dealName", v.dealName)
                    .put("confirmedAtMs", v.confirmedAtMs),
            )
        }
        vault.putSetting(key, obj.toString())
    }

    private fun cacheRaw(): LinkedHashMap<String, String> {
        val raw = vault.setting(KEY_CACHE) ?: return linkedMapOf()
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return linkedMapOf()
        val out = linkedMapOf<String, String>()
        for (k in obj.keys()) {
            val v = obj.optString(k)
            if (v.isNotBlank()) out[k] = v
        }
        return out
    }

    companion object {
        internal const val KEY_OCCURRENCES = "meeting_deal_occurrences_v1"
        internal const val KEY_SERIES = "meeting_deal_series_v1"
        internal const val KEY_CACHE = "meeting_prep_cache_v1"
        private const val MAX_CACHE = 20

        fun seriesKeyOf(event: CalendarEvent): String? =
            if (event.recurring) "${event.calendarId}|${event.eventId}" else null
    }
}
