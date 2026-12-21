package com.toptomcruise.missy.v2.data.calendar

import com.toptomcruise.missy.v2.data.db.Vault
import org.json.JSONArray
import org.json.JSONObject

internal const val KEY_CALENDAR_SELECTION = "calendar_selection_v1"
internal const val KEY_CALENDAR_CATALOG = "calendar_catalog_v1"
internal const val KEY_CALENDAR_SNAPSHOT = "calendar_snapshot_v1"
internal const val KEY_CALENDAR_STATUS = "calendar_status_v1"

/** 開機從本機金庫讀回來的行事曆狀態；壞欄位或壞列略過，不讓整份不能用。 */
internal data class StoredCalendar(
    /** 勾選綁定來源身分（帳號欄位）；只存 ID 的舊格式或無法證實同來源時不還原勾選。 */
    val selected: Map<String, CalendarSourceIdentity> = emptyMap(),
    val catalog: List<DeviceCalendar> = emptyList(),
    val catalogLoaded: Boolean = false,
    val events: List<CalendarEvent> = emptyList(),
    val snapshotReadAtMs: Long? = null,
    val lastSuccessAtMs: Long? = null,
    val readFailed: Boolean = false,
    val hasPersistedData: Boolean = false,
)

/**
 * 行事曆的本機快照（票 #185）：存在每個帳號自己的 Vault（local_setting，跟其他本機偏好同一套機制），
 * 換帳號就是換資料庫檔，不改既有資料隔離策略、不動 schema。一次成功讀取會在同一個交易更新
 * 勾選、行事曆清單、行程快照與成功時間；失敗只寫狀態，保留上次成功的資料。
 */
internal class CalendarStore(private val vault: Vault) {
    fun load(): StoredCalendar {
        val selection = runCatching { decodeSelection(vault.setting(KEY_CALENDAR_SELECTION)) }.getOrDefault(emptyMap())
        val catalogRaw = vault.setting(KEY_CALENDAR_CATALOG)
        val snapshotRaw = vault.setting(KEY_CALENDAR_SNAPSHOT)
        val statusRaw = vault.setting(KEY_CALENDAR_STATUS)
        val catalog = runCatching { decodeCatalog(catalogRaw) }.getOrDefault(emptyList())
        val snapshot = runCatching { decodeSnapshot(snapshotRaw) }.getOrNull()
        val status = runCatching { decodeStatus(statusRaw) }.getOrNull()
        val lastSuccess = status?.lastSuccessAtMs ?: snapshot?.readAtMs
        return StoredCalendar(
            selected = selection,
            catalog = catalog,
            catalogLoaded = status?.catalogLoaded ?: (catalogRaw != null && lastSuccess != null),
            events = snapshot?.events.orEmpty(),
            snapshotReadAtMs = snapshot?.readAtMs,
            lastSuccessAtMs = lastSuccess,
            readFailed = status?.readFailed == true,
            hasPersistedData = catalogRaw != null || snapshotRaw != null || statusRaw != null,
        )
    }

    fun saveSuccess(
        selected: Map<String, CalendarSourceIdentity>,
        catalog: List<DeviceCalendar>,
        events: List<CalendarEvent>,
        nowMs: Long,
    ) {
        val persistedSelection = persistableSelection(selected)
        val persistedEvents = events.filter { it.calendarId in persistedSelection.keys }
        vault.transaction {
            vault.putSetting(KEY_CALENDAR_SELECTION, encodeSelection(persistedSelection))
            vault.putSetting(KEY_CALENDAR_CATALOG, encodeCatalog(catalog))
            vault.putSetting(KEY_CALENDAR_SNAPSHOT, encodeSnapshot(persistedEvents, nowMs))
            vault.putSetting(KEY_CALENDAR_STATUS, encodeStatus(readFailed = false, lastSuccessAtMs = nowMs, catalogLoaded = true))
        }
    }

    fun saveFailure(selected: Map<String, CalendarSourceIdentity>, failedAtMs: Long, lastSuccessAtMs: Long?, catalogLoaded: Boolean) {
        vault.transaction {
            vault.putSetting(KEY_CALENDAR_SELECTION, encodeSelection(selected))
            vault.putSetting(
                KEY_CALENDAR_STATUS,
                encodeStatus(
                    readFailed = true,
                    lastSuccessAtMs = lastSuccessAtMs,
                    catalogLoaded = catalogLoaded,
                    failedAtMs = failedAtMs,
                ),
            )
        }
    }

    /** 取消勾選時立刻把不再勾選的行事曆行程從快照移除，其餘保留；跟勾選同一個交易。 */
    fun saveSelectionAndSnapshot(selected: Map<String, CalendarSourceIdentity>, snapshot: CalendarSnapshot?) {
        val persistedSelection = persistableSelection(selected)
        vault.transaction {
            vault.putSetting(KEY_CALENDAR_SELECTION, encodeSelection(persistedSelection))
            if (snapshot != null) {
                val persistedEvents = snapshot.events.filter { it.calendarId in persistedSelection.keys }
                vault.putSetting(KEY_CALENDAR_SNAPSHOT, encodeSnapshot(persistedEvents, snapshot.readAtMs))
            }
        }
    }

    /** 未授權／撤銷：清掉舊清單與舊行程，不保留上次快照；勾選留著，重新允許後不用重勾。 */
    fun clearForDenied() {
        vault.transaction {
            vault.clearSetting(KEY_CALENDAR_CATALOG)
            vault.clearSetting(KEY_CALENDAR_SNAPSHOT)
            vault.clearSetting(KEY_CALENDAR_STATUS)
        }
    }

    /** 只保存可證實來源的勾選；行程快照也只留這些勾選的行程，當次無法證實的手選不寫進金庫。 */
    private fun persistableSelection(selected: Map<String, CalendarSourceIdentity>): Map<String, CalendarSourceIdentity> =
        selected.filterValues { it.isVerifiable() }

    private fun encodeSelection(selected: Map<String, CalendarSourceIdentity>): String {
        val array = JSONArray()
        persistableSelection(selected).forEach { (id, identity) ->
            array.put(
                JSONObject()
                    .put("id", id)
                    .put("accountName", identity.accountName)
                    .put("accountType", identity.accountType)
                    .put("ownerAccount", identity.ownerAccount ?: JSONObject.NULL),
            )
        }
        return array.toString()
    }

    /** 只還原能證實來源身分的勾選；舊版只有 ID、欄位不全或身分全空的列一律略過（重選）。 */
    private fun decodeSelection(raw: String?): Map<String, CalendarSourceIdentity> {
        if (raw.isNullOrBlank()) return emptyMap()
        val array = JSONArray(raw)
        val out = linkedMapOf<String, CalendarSourceIdentity>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.string("id")?.takeIf { it.isNotBlank() } ?: continue
            if (!item.has("accountName") || !item.has("accountType") || !item.has("ownerAccount")) continue
            val accountName = item.string("accountName") ?: continue
            val accountType = item.string("accountType") ?: continue
            val ownerAccount = if (item.isNull("ownerAccount")) null else item.string("ownerAccount") ?: continue
            val identity = CalendarSourceIdentity(accountName, accountType, ownerAccount)
            if (!identity.isVerifiable()) continue
            out[id] = identity
        }
        return out
    }

    private fun encodeCatalog(catalog: List<DeviceCalendar>): String {
        val array = JSONArray()
        catalog.forEach { calendar ->
            array.put(
                JSONObject()
                    .put("id", calendar.id)
                    .put("displayName", calendar.displayName)
                    .put("accountName", calendar.accountName)
                    .put("accountType", calendar.accountType)
                    .apply { calendar.ownerAccount?.let { put("ownerAccount", it) } },
            )
        }
        return array.toString()
    }

    private fun decodeCatalog(raw: String?): List<DeviceCalendar> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = JSONArray(raw)
        val out = mutableListOf<DeviceCalendar>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.string("id")?.takeIf { it.isNotBlank() } ?: continue
            val accountName = item.string("accountName").orEmpty()
            val displayName = item.string("displayName")?.takeIf { it.isNotBlank() } ?: accountName
            out += DeviceCalendar(
                id = id,
                displayName = displayName,
                accountName = accountName,
                accountType = item.string("accountType").orEmpty(),
                ownerAccount = item.string("ownerAccount"),
            )
        }
        return out
    }

    private fun encodeSnapshot(events: List<CalendarEvent>, readAtMs: Long): String {
        val array = JSONArray()
        events.forEach { event ->
            val attendees = JSONArray()
            event.attendees.forEach { attendee ->
                attendees.put(
                    JSONObject()
                        .put("email", attendee.email)
                        .put("resource", attendee.resource)
                        .apply { attendee.name?.let { put("name", it) } },
                )
            }
            array.put(
                JSONObject()
                    .put("calendarId", event.calendarId)
                    .put("eventId", event.eventId)
                    .put("instanceStartMs", event.instanceStartMs)
                    .put("title", event.title)
                    .put("startMs", event.startMs)
                    .put("endMs", event.endMs)
                    .put("allDay", event.allDay)
                    .put("cancelled", event.cancelled)
                    .put("declined", event.declined)
                    .put("recurring", event.recurring)
                    .apply {
                        event.location?.let { put("location", it) }
                        event.description?.let { put("description", it) }
                        if (attendees.length() > 0) put("attendees", attendees)
                    },
            )
        }
        return JSONObject().put("readAtMs", readAtMs).put("events", array).toString()
    }

    private class DecodedSnapshot(val events: List<CalendarEvent>, val readAtMs: Long)

    private fun decodeSnapshot(raw: String?): DecodedSnapshot? {
        if (raw.isNullOrBlank()) return null
        val root = JSONObject(raw)
        if (!root.has("readAtMs")) return null
        val readAtMs = root.optLong("readAtMs")
        val array = root.optJSONArray("events") ?: return DecodedSnapshot(emptyList(), readAtMs)
        val events = mutableListOf<CalendarEvent>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val calendarId = item.string("calendarId")?.takeIf { it.isNotBlank() } ?: continue
            val eventId = item.string("eventId")?.takeIf { it.isNotBlank() } ?: continue
            if (!item.has("startMs") || !item.has("endMs") || !item.has("instanceStartMs")) continue
            val attendees = mutableListOf<CalendarAttendee>()
            item.optJSONArray("attendees")?.let { list ->
                for (j in 0 until list.length()) {
                    val person = list.optJSONObject(j) ?: continue
                    val email = person.string("email")?.trim().orEmpty()
                    if (email.isEmpty()) continue
                    attendees += CalendarAttendee(
                        email = email,
                        name = person.string("name")?.takeIf { it.isNotBlank() },
                        resource = person.optBoolean("resource", false),
                    )
                }
            }
            events += CalendarEvent(
                calendarId = calendarId,
                eventId = eventId,
                instanceStartMs = item.optLong("instanceStartMs"),
                title = item.string("title").orEmpty(),
                startMs = item.optLong("startMs"),
                endMs = item.optLong("endMs"),
                allDay = item.optBoolean("allDay", false),
                location = item.string("location"),
                description = item.string("description"),
                cancelled = item.optBoolean("cancelled", false),
                declined = item.optBoolean("declined", false),
                attendees = attendees,
                recurring = item.optBoolean("recurring", false),
            )
        }
        return DecodedSnapshot(events, readAtMs)
    }

    private class Status(val readFailed: Boolean, val lastSuccessAtMs: Long?, val catalogLoaded: Boolean)

    private fun encodeStatus(readFailed: Boolean, lastSuccessAtMs: Long?, catalogLoaded: Boolean, failedAtMs: Long? = null): String =
        JSONObject()
            .put("state", if (readFailed) "read_failed" else "ok")
            .put("catalogLoaded", catalogLoaded)
            .apply {
                lastSuccessAtMs?.let { put("lastSuccessAtMs", it) }
                failedAtMs?.let { put("failedAtMs", it) }
            }
            .toString()

    private fun decodeStatus(raw: String?): Status? {
        if (raw.isNullOrBlank()) return null
        val root = JSONObject(raw)
        val state = root.string("state") ?: return null
        return Status(
            readFailed = state == "read_failed",
            lastSuccessAtMs = if (root.has("lastSuccessAtMs") && !root.isNull("lastSuccessAtMs")) root.optLong("lastSuccessAtMs") else null,
            catalogLoaded = root.optBoolean("catalogLoaded", false),
        )
    }

    private fun JSONObject.string(key: String): String? =
        if (has(key) && !isNull(key)) optString(key) else null
}
