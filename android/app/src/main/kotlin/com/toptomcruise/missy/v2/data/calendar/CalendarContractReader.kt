package com.toptomcruise.missy.v2.data.calendar

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import java.io.IOException

/** 手機行事曆的唯讀來源：只有查詢，沒有寫入 API（票 #185）。 */
fun interface CalendarQuery {
    fun query(uri: Uri, projection: Array<String>, selection: String?, args: Array<String>?): Cursor?
}

/** 一支手機已同步的行事曆；欄位沿用 V0 DeviceCalendar 的 provider 映射。 */
data class DeviceCalendar(
    val id: String,
    val displayName: String,
    val accountName: String,
    val accountType: String = "",
    val ownerAccount: String? = null,
)

/** 行事曆的來源身分：勾選綁定這組帳號欄位；只有 ID 相同無法證實同來源時不可繼承勾選。 */
data class CalendarSourceIdentity(
    val accountName: String,
    val accountType: String,
    val ownerAccount: String?,
)

fun DeviceCalendar.sourceIdentity(): CalendarSourceIdentity =
    CalendarSourceIdentity(accountName, accountType, ownerAccount)

/** 要有非空白帳號或 owner 才算可證實來源；accountType 只是提供者類型，空值不能彼此當成同來源。 */
fun CalendarSourceIdentity.isVerifiable(): Boolean =
    accountName.isNotBlank() || !ownerAccount.isNullOrBlank()

data class CalendarAttendee(
    val email: String,
    val name: String? = null,
    val resource: Boolean = false,
)

/** 一筆行程實例；(calendarId, eventId, instanceStartMs) 是跨重讀穩定的 occurrence 識別。 */
data class CalendarEvent(
    val calendarId: String,
    val eventId: String,
    val instanceStartMs: Long,
    val title: String,
    val startMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val location: String? = null,
    val description: String? = null,
    val cancelled: Boolean = false,
    val declined: Boolean = false,
    val attendees: List<CalendarAttendee> = emptyList(),
    val recurring: Boolean = false,
)

interface CalendarSource {
    /** 只讀行事曆 metadata（名稱、帳號），不讀任何行程。 */
    fun calendars(): List<DeviceCalendar>

    /** 只回勾選的 [calendarIds] 在 [fromMs, untilMs] 內重疊的行程實例；查不到要丟例外，不可回空清單冒充成功。 */
    fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent>

    /** 可在每個獨立 provider 查詢前確認仍有效；失效即停，不再查行程、與會者或母系列。 */
    fun events(
        calendarIds: Set<String>,
        fromMs: Long,
        untilMs: Long,
        canContinue: () -> Boolean,
    ): List<CalendarEvent> = if (canContinue()) events(calendarIds, fromMs, untilMs) else emptyList()
}

/**
 * 唯讀的 CalendarContract 讀取器（唯讀對照 V0 CalendarReader，票 #185）：
 * 行事曆 metadata 只查 Calendars；行程查 Instances range URI 並明確帶勾選的 CALENDAR_ID
 * （不用 Instances.query，它會偷加 VISIBLE=1 而不是使用者的勾選）。
 * 識別沿用 V0：一次性的行程是 (calendar, event, 0)，重複行程是 (calendar, series event, original start)；
 * 改期的例外用 ORIGINAL_ID／ORIGINAL_SYNC_ID 在同一個行事曆找回母系列，找不到的列不算事件。
 */
class CalendarContractReader(private val query: CalendarQuery) : CalendarSource {
    constructor(resolver: ContentResolver) : this(
        CalendarQuery { uri, projection, selection, args ->
            resolver.query(uri, projection, selection, args, null)
        },
    )

    override fun calendars(): List<DeviceCalendar> = query(
        CalendarContract.Calendars.CONTENT_URI,
        arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.OWNER_ACCOUNT,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
        ),
        null,
        null,
    ) { cursor ->
        val calendars = mutableListOf<DeviceCalendar>()
        while (cursor.moveToNext()) {
            calendars += DeviceCalendar(
                id = cursor.getLong(0).toString(),
                accountName = cursor.getString(1).orEmpty(),
                accountType = cursor.getString(2).orEmpty(),
                ownerAccount = cursor.getString(3),
                displayName = cursor.getString(4) ?: cursor.getString(1).orEmpty(),
            )
        }
        calendars
    }

    override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> =
        events(calendarIds, fromMs, untilMs) { true }

    override fun events(
        calendarIds: Set<String>,
        fromMs: Long,
        untilMs: Long,
        canContinue: () -> Boolean,
    ): List<CalendarEvent> {
        if (calendarIds.isEmpty() || !canContinue()) return emptyList()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
            .appendPath(fromMs.toString())
            .appendPath(untilMs.toString())
            .build()
        val ids = calendarIds.toList()
        val instances = query(
            uri,
            INSTANCE_PROJECTION,
            "${CalendarContract.Instances.CALENDAR_ID} IN (${ids.joinToString(",") { "?" }})",
            ids.toTypedArray(),
        ) { cursor ->
            val rows = mutableListOf<InstanceRow>()
            while (cursor.moveToNext()) {
                if (cursor.getIntOrNull(I_DELETED) == 1) continue
                val exception = cursor.getLongOrNull(I_ORIGINAL_ID) != null || cursor.getString(I_ORIGINAL_SYNC_ID) != null || cursor.getLongOrNull(I_ORIGINAL_INSTANCE_TIME) != null
                rows += InstanceRow(
                    eventId = cursor.getLong(I_EVENT_ID),
                    calendarId = cursor.getLong(I_CALENDAR_ID).toString(),
                    begin = cursor.getLong(I_BEGIN),
                    end = cursor.getLong(I_END),
                    title = cursor.getString(I_TITLE).orEmpty(),
                    description = cursor.getString(I_DESCRIPTION),
                    location = cursor.getString(I_EVENT_LOCATION),
                    allDay = cursor.getIntOrNull(I_ALL_DAY) == 1,
                    cancelled = cursor.getIntOrNull(I_STATUS) == CalendarContract.Events.STATUS_CANCELED,
                    declined = cursor.getIntOrNull(I_SELF_STATUS) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                    originalId = cursor.getLongOrNull(I_ORIGINAL_ID),
                    originalSyncId = cursor.getString(I_ORIGINAL_SYNC_ID),
                    originalInstanceTime = cursor.getLongOrNull(I_ORIGINAL_INSTANCE_TIME),
                    recurring = !cursor.getString(I_RRULE).isNullOrEmpty() || !cursor.getString(I_RDATE).isNullOrEmpty() || exception,
                )
            }
            rows
        }
        if (!canContinue()) return emptyList()
        val attendees = attendees(instances.map { it.eventId }.distinct(), canContinue)
        if (!canContinue()) return emptyList()
        val events = mutableListOf<CalendarEvent>()
        for (row in instances) {
            // 每個獨立查詢（母系列）之前都重新確認；失效就丟掉整份，不把舊選取結果交給上層。
            if (!canContinue()) return emptyList()
            val identity = identity(row, canContinue) ?: continue
            if (!canContinue()) return emptyList()
            val people = attendees[row.eventId].orEmpty()
            events += CalendarEvent(
                calendarId = row.calendarId,
                eventId = identity.first,
                instanceStartMs = identity.second,
                title = row.title,
                startMs = row.begin,
                endMs = row.end,
                allDay = row.allDay,
                location = row.location,
                description = row.description,
                cancelled = row.cancelled,
                declined = row.declined,
                attendees = people.map { CalendarAttendee(it.email, it.name, it.resource) },
                recurring = row.recurring,
            )
        }
        return events
    }

    /** (event key, instance key)，或改期例外接不回母系列時回 null（那一筆不算事件）。 */
    private fun identity(row: InstanceRow, canContinue: () -> Boolean): Pair<String, Long>? {
        val exception = row.originalId != null || row.originalSyncId != null || row.originalInstanceTime != null
        if (!exception) return row.eventId.toString() to (if (row.recurring) row.begin else ONE_OFF_INSTANCE)
        val series = row.originalId
            ?: row.originalSyncId?.let { syncId ->
                if (!canContinue()) return null
                seriesBySyncId(row.calendarId, syncId)
            }
            ?: return null
        val originalStart = row.originalInstanceTime ?: return null
        return series.toString() to originalStart
    }

    private fun seriesBySyncId(calendarId: String, syncId: String): Long? = query(
        CalendarContract.Events.CONTENT_URI,
        arrayOf(CalendarContract.Events._ID),
        "${CalendarContract.Events._SYNC_ID} = ? AND ${CalendarContract.Events.CALENDAR_ID} = ? AND ${CalendarContract.Events.DELETED} = 0",
        arrayOf(syncId, calendarId),
    ) { cursor -> if (cursor.count == 1 && cursor.moveToFirst()) cursor.getLong(0) else null }

    private class Attendee(val email: String, val name: String?, val resource: Boolean)

    private fun attendees(eventIds: List<Long>, canContinue: () -> Boolean): Map<Long, List<Attendee>> {
        val byEvent = mutableMapOf<Long, MutableList<Attendee>>()
        for (chunk in eventIds.chunked(ATTENDEE_CHUNK)) {
            if (!canContinue()) return emptyMap()
            query(
                CalendarContract.Attendees.CONTENT_URI,
                arrayOf(
                    CalendarContract.Attendees.EVENT_ID,
                    CalendarContract.Attendees.ATTENDEE_EMAIL,
                    CalendarContract.Attendees.ATTENDEE_TYPE,
                    CalendarContract.Attendees.ATTENDEE_NAME,
                ),
                "${CalendarContract.Attendees.EVENT_ID} IN (${chunk.joinToString(",") { "?" }})",
                chunk.map { it.toString() }.toTypedArray(),
            ) { cursor ->
                while (cursor.moveToNext()) {
                    val email = cursor.getString(1)?.trim().orEmpty()
                    if (email.isEmpty()) continue
                    val name = cursor.getString(3)?.trim()?.takeIf { it.isNotEmpty() }
                    byEvent.getOrPut(cursor.getLong(0)) { mutableListOf() } +=
                        Attendee(email, name, cursor.getIntOrNull(2) == CalendarContract.Attendees.TYPE_RESOURCE)
                }
            }
        }
        return byEvent
    }

    private fun <T> query(
        uri: Uri,
        projection: Array<String>,
        selection: String?,
        args: Array<String>?,
        read: (Cursor) -> T,
    ): T {
        val cursor = query.query(uri, projection, selection, args)
            ?: throw IOException("calendar provider answered nothing")
        return cursor.use(read)
    }

    private class InstanceRow(
        val eventId: Long,
        val calendarId: String,
        val begin: Long,
        val end: Long,
        val title: String,
        val description: String?,
        val location: String?,
        val allDay: Boolean,
        val cancelled: Boolean,
        val declined: Boolean,
        val originalId: Long?,
        val originalSyncId: String?,
        val originalInstanceTime: Long?,
        val recurring: Boolean,
    )

    private companion object {
        /** 一次性行程的 instance key，改時間仍保有同一個識別。 */
        const val ONE_OFF_INSTANCE = 0L
        const val ATTENDEE_CHUNK = 200

        val INSTANCE_PROJECTION = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.CALENDAR_ID,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.SELF_ATTENDEE_STATUS,
            CalendarContract.Instances.ORIGINAL_ID,
            CalendarContract.Instances.ORIGINAL_SYNC_ID,
            CalendarContract.Instances.ORIGINAL_INSTANCE_TIME,
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.RDATE,
            CalendarContract.Events.DELETED,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.EVENT_LOCATION,
        )
        const val I_EVENT_ID = 0
        const val I_CALENDAR_ID = 1
        const val I_BEGIN = 2
        const val I_END = 3
        const val I_TITLE = 4
        const val I_ALL_DAY = 5
        const val I_STATUS = 6
        const val I_SELF_STATUS = 7
        const val I_ORIGINAL_ID = 8
        const val I_ORIGINAL_SYNC_ID = 9
        const val I_ORIGINAL_INSTANCE_TIME = 10
        const val I_RRULE = 11
        const val I_RDATE = 12
        const val I_DELETED = 13
        const val I_DESCRIPTION = 14
        const val I_EVENT_LOCATION = 15

        fun Cursor.getIntOrNull(index: Int): Int? = if (isNull(index)) null else getInt(index)
        fun Cursor.getLongOrNull(index: Int): Long? = if (isNull(index)) null else getLong(index)
    }
}
