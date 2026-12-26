package com.toptomcruise.missy.v2.data.prep

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice
import org.json.JSONArray
import org.json.JSONObject

/**
 * 票 #435：每個帳號自己的會前簡報設定、追蹤中的未來會議，以及已取消待放進隔天早報的清單。
 * 全數存在該帳號 Vault 的 `local_setting`（不改 SQLDelight schema，換帳號不外流）。
 */
class MeetingPrepSettingsStore(private val vault: Vault) {
    fun leadMinutes(): Int =
        vault.setting(KEY_LEAD_MINUTES)?.toIntOrNull()?.coerceAtLeast(0)
            ?: MeetingPrepNotice.DEFAULT_LEAD_MINUTES

    fun setLeadMinutes(minutes: Int) {
        vault.setSetting(KEY_LEAD_MINUTES, minutes.coerceAtLeast(0).toString())
    }

    fun knownMeetings(): List<MeetingPrepNotice.KnownMeeting> {
        val raw = vault.setting(KEY_KNOWN_MEETINGS) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val key = obj.optString("occurrenceKey").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MeetingPrepNotice.KnownMeeting(
                    occurrenceKey = key,
                    title = obj.optString("title"),
                    startMs = obj.optLong("startMs"),
                    dealId = obj.optString("dealId"),
                    calendarId = obj.optString("calendarId"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun saveKnownMeetings(meetings: List<MeetingPrepNotice.KnownMeeting>) {
        val array = JSONArray()
        for (meeting in meetings) {
            array.put(
                JSONObject()
                    .put("occurrenceKey", meeting.occurrenceKey)
                    .put("title", meeting.title)
                    .put("startMs", meeting.startMs)
                    .put("dealId", meeting.dealId)
                    .put("calendarId", meeting.calendarId),
            )
        }
        vault.setSetting(KEY_KNOWN_MEETINGS, array.toString())
    }

    fun pendingCancelled(): List<MeetingPrepNotice.CancelledMeeting> {
        val raw = vault.setting(KEY_CANCELLED_QUEUE) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val obj = array.optJSONObject(i) ?: return@mapNotNull null
                val key = obj.optString("occurrenceKey").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                MeetingPrepNotice.CancelledMeeting(
                    occurrenceKey = key,
                    title = obj.optString("title"),
                    startMs = obj.optLong("startMs"),
                    showOnDay = obj.optString("showOnDay"),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun recordCancelled(meetings: List<MeetingPrepNotice.CancelledMeeting>) {
        if (meetings.isEmpty()) return
        val existing = pendingCancelled().associateByTo(linkedMapOf()) { it.occurrenceKey }
        for (meeting in meetings) existing[meeting.occurrenceKey] = meeting
        writeCancelled(existing.values.toList())
    }

    fun clearCancelled(keys: Set<String>? = null) {
        if (keys == null) {
            vault.setSetting(KEY_CANCELLED_QUEUE, "[]")
            return
        }
        val kept = pendingCancelled().filterNot { it.occurrenceKey in keys }
        writeCancelled(kept)
    }

    private fun writeCancelled(meetings: List<MeetingPrepNotice.CancelledMeeting>) {
        val array = JSONArray()
        for (meeting in meetings) {
            array.put(
                JSONObject()
                    .put("occurrenceKey", meeting.occurrenceKey)
                    .put("title", meeting.title)
                    .put("startMs", meeting.startMs)
                    .put("showOnDay", meeting.showOnDay),
            )
        }
        vault.setSetting(KEY_CANCELLED_QUEUE, array.toString())
    }

    companion object {
        const val KEY_LEAD_MINUTES = "meeting_prep_lead_minutes_v1"
        const val KEY_KNOWN_MEETINGS = "meeting_prep_known_meetings_v1"
        const val KEY_CANCELLED_QUEUE = "meeting_prep_cancelled_for_brief_v1"
    }
}
