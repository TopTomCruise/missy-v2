package com.toptomcruise.missy.v2.data.calendar

import android.app.Application
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.IOException
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #185：CalendarContract 的唯讀投影與映射照 V0 CalendarReader：
 * 行事曆只讀 metadata；行程走 Instances range URI（明確帶勾選的 CALENDAR_ID，不用會偷加 VISIBLE=1 的 query）、
 * 一筆事件用 (calendar, event, instance start) 當識別；改期的例外用 ORIGINAL_ID／ORIGINAL_SYNC_ID 找回母系列；
 * 刪除列跳過、辨識不出來的列不算事件，與會者跟著事件帶回。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CalendarContractReaderTest {
    private class QueryCall(val uri: Uri, val projection: List<String>, val selection: String?, val args: List<String>?)

    private class FakeQuery(private val responder: (QueryCall) -> Cursor?) : CalendarQuery {
        val calls = mutableListOf<QueryCall>()
        override fun query(uri: Uri, projection: Array<String>, selection: String?, args: Array<String>?): Cursor? {
            val call = QueryCall(uri, projection.toList(), selection, args?.toList())
            calls += call
            return responder(call)
        }
    }

    private fun cursor(projection: List<String>, rows: List<Map<String, Any?>>): Cursor {
        val matrix = MatrixCursor(projection.toTypedArray())
        rows.forEach { row ->
            matrix.addRow(projection.map { row[it] }.toTypedArray())
        }
        return matrix
    }

    private fun calendarRow(
        id: Long,
        account: String = "tom@toptom.example",
        accountType: String = "com.google",
        owner: String? = account,
        displayName: String? = "工作",
    ): Map<String, Any?> = mapOf(
        CalendarContract.Calendars._ID to id,
        CalendarContract.Calendars.ACCOUNT_NAME to account,
        CalendarContract.Calendars.ACCOUNT_TYPE to accountType,
        CalendarContract.Calendars.OWNER_ACCOUNT to owner,
        CalendarContract.Calendars.CALENDAR_DISPLAY_NAME to displayName,
    )

    private fun instanceRow(
        eventId: Long,
        calendarId: Long,
        begin: Long,
        end: Long,
        title: String = "行程",
        allDay: Int? = 0,
        status: Int? = 0,
        selfStatus: Int? = 1,
        originalId: Long? = null,
        originalSyncId: String? = null,
        originalInstanceTime: Long? = null,
        rrule: String? = null,
        rdate: String? = null,
        deleted: Int? = 0,
        description: String? = null,
        location: String? = null,
    ): Map<String, Any?> = mapOf(
        CalendarContract.Instances.EVENT_ID to eventId,
        CalendarContract.Instances.CALENDAR_ID to calendarId,
        CalendarContract.Instances.BEGIN to begin,
        CalendarContract.Instances.END to end,
        CalendarContract.Instances.TITLE to title,
        CalendarContract.Instances.ALL_DAY to allDay,
        CalendarContract.Instances.STATUS to status,
        CalendarContract.Instances.SELF_ATTENDEE_STATUS to selfStatus,
        CalendarContract.Instances.ORIGINAL_ID to originalId,
        CalendarContract.Instances.ORIGINAL_SYNC_ID to originalSyncId,
        CalendarContract.Instances.ORIGINAL_INSTANCE_TIME to originalInstanceTime,
        CalendarContract.Instances.RRULE to rrule,
        CalendarContract.Instances.RDATE to rdate,
        CalendarContract.Events.DELETED to deleted,
        CalendarContract.Instances.DESCRIPTION to description,
        CalendarContract.Instances.EVENT_LOCATION to location,
    )

    @Test
    fun calendarsReadOnlyMetadataAndFallBackToAccountNameWhenDisplayNameMissing() {
        val query = FakeQuery { call ->
            assertEquals(CalendarContract.Calendars.CONTENT_URI, call.uri)
            val expected = listOf(
                CalendarContract.Calendars._ID,
                CalendarContract.Calendars.ACCOUNT_NAME,
                CalendarContract.Calendars.ACCOUNT_TYPE,
                CalendarContract.Calendars.OWNER_ACCOUNT,
                CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            )
            assertEquals(expected, call.projection)
            assertNull(call.selection)
            assertNull(call.args)
            cursor(
                call.projection,
                listOf(
                    calendarRow(1, displayName = "工作"),
                    calendarRow(2, account = "tom@personal.example", owner = null, displayName = null),
                ),
            )
        }
        val calendars = CalendarContractReader(query).calendars()
        assertEquals(
            listOf(
                DeviceCalendar("1", "工作", "tom@toptom.example", "com.google", "tom@toptom.example"),
                DeviceCalendar("2", "tom@personal.example", "tom@personal.example", "com.google", null),
            ),
            calendars,
        )
    }

    @Test
    fun occurrencesFollowV0IdentityMappingAndSkipDeletedOrUnidentifiedRows() {
        val from = Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()
        val until = Instant.parse("2026-12-21T00:00:00Z").toEpochMilli()
        val oneOffStart = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        val oneOffEnd = oneOffStart + 3_600_000
        val recurringStart = Instant.parse("2026-12-15T06:00:00Z").toEpochMilli()
        val movedStart = Instant.parse("2026-12-16T07:00:00Z").toEpochMilli()
        val originalStart = Instant.parse("2026-12-16T06:00:00Z").toEpochMilli()
        val syncStart = Instant.parse("2026-12-17T06:00:00Z").toEpochMilli()
        val syncOriginal = Instant.parse("2026-12-17T05:00:00Z").toEpochMilli()

        val query = FakeQuery { call ->
            when {
                call.uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()) -> {
                    assertEquals(listOf(from.toString(), until.toString()), call.uri.pathSegments.takeLast(2))
                    assertEquals("${CalendarContract.Instances.CALENDAR_ID} IN (?,?)", call.selection)
                    assertEquals(listOf("1", "3"), call.args)
                    assertTrue(call.projection.contains(CalendarContract.Events.DELETED))
                    assertTrue(call.projection.contains(CalendarContract.Instances.ORIGINAL_INSTANCE_TIME))
                    cursor(
                        call.projection,
                        listOf(
                            instanceRow(
                                10, 1, oneOffStart, oneOffEnd, title = "晴禾選品・需求訪談",
                                description = "合約", location = "台北", selfStatus = 1,
                            ),
                            instanceRow(11, 1, recurringStart, recurringStart + 2_700_000, title = "團隊週會", rrule = "FREQ=WEEKLY"),
                            instanceRow(
                                12, 1, movedStart, movedStart + 3_600_000, title = "改期的週會",
                                originalId = 11L, originalInstanceTime = originalStart, rrule = "FREQ=WEEKLY",
                            ),
                            instanceRow(
                                13, 3, syncStart, syncStart + 3_600_000, title = "同步例外",
                                originalSyncId = "sync-123", originalInstanceTime = syncOriginal,
                            ),
                            instanceRow(14, 1, recurringStart, recurringStart + 1_000, title = "已刪除", deleted = 1),
                            instanceRow(
                                15, 1, recurringStart, recurringStart + 1_000, title = "找不到母系列",
                                originalSyncId = "missing-sync", originalInstanceTime = originalStart,
                            ),
                            instanceRow(
                                16, 3, oneOffStart, oneOffStart + 1_800_000, title = "全天取消", allDay = 1,
                                status = CalendarContract.Events.STATUS_CANCELED, selfStatus = CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED,
                            ),
                        ),
                    )
                }
                call.uri == CalendarContract.Events.CONTENT_URI -> {
                    assertEquals(
                        "${CalendarContract.Events._SYNC_ID} = ? AND ${CalendarContract.Events.CALENDAR_ID} = ? AND ${CalendarContract.Events.DELETED} = 0",
                        call.selection,
                    )
                    when (call.args) {
                        listOf("sync-123", "3") -> cursor(call.projection, listOf(mapOf(CalendarContract.Events._ID to 7L)))
                        listOf("missing-sync", "1") -> cursor(call.projection, emptyList())
                        else -> error("unexpected series lookup ${call.args}")
                    }
                }
                call.uri == CalendarContract.Attendees.CONTENT_URI -> {
                    assertTrue(call.args.orEmpty().containsAll(listOf("10", "11", "13", "16")))
                    cursor(
                        call.projection,
                        listOf(
                            mapOf(
                                CalendarContract.Attendees.EVENT_ID to 10L,
                                CalendarContract.Attendees.ATTENDEE_EMAIL to " amy@brand-a.example ",
                                CalendarContract.Attendees.ATTENDEE_TYPE to 1,
                                CalendarContract.Attendees.ATTENDEE_NAME to "Amy",
                            ),
                            mapOf(
                                CalendarContract.Attendees.EVENT_ID to 10L,
                                CalendarContract.Attendees.ATTENDEE_EMAIL to "room@brand-a.example",
                                CalendarContract.Attendees.ATTENDEE_TYPE to CalendarContract.Attendees.TYPE_RESOURCE,
                                CalendarContract.Attendees.ATTENDEE_NAME to null,
                            ),
                            mapOf(
                                CalendarContract.Attendees.EVENT_ID to 10L,
                                CalendarContract.Attendees.ATTENDEE_EMAIL to "  ",
                                CalendarContract.Attendees.ATTENDEE_TYPE to 1,
                                CalendarContract.Attendees.ATTENDEE_NAME to "沒有信箱",
                            ),
                        ),
                    )
                }
                else -> error("unexpected query ${call.uri}")
            }
        }

        val events = CalendarContractReader(query).events(setOf("1", "3"), from, until)

        assertEquals(
            listOf(
                "1:10:0",
                "1:11:$recurringStart",
                "1:11:$originalStart",
                "3:7:$syncOriginal",
                "3:16:0",
            ),
            events.map { "${it.calendarId}:${it.eventId}:${it.instanceStartMs}" },
        )
        val interview = events.first()
        assertEquals("晴禾選品・需求訪談", interview.title)
        assertEquals(oneOffStart, interview.startMs)
        assertEquals(oneOffEnd, interview.endMs)
        assertEquals("合約", interview.description)
        assertEquals("台北", interview.location)
        assertFalse(interview.allDay)
        assertEquals(
            listOf(
                CalendarAttendee("amy@brand-a.example", "Amy", false),
                CalendarAttendee("room@brand-a.example", null, true),
            ),
            interview.attendees,
        )
        assertEquals("3:16:0", events.last().let { "${it.calendarId}:${it.eventId}:${it.instanceStartMs}" })
        assertTrue(events.last().allDay)
        assertTrue(events.last().cancelled)
        assertTrue(events.last().declined)
        assertEquals(4, query.calls.size)
    }

    @Test
    fun `改期例外沒有 RRULE 仍標成重複系列`() {
        val from = Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()
        val until = Instant.parse("2026-12-21T00:00:00Z").toEpochMilli()
        val start = Instant.parse("2026-12-15T06:00:00Z").toEpochMilli()
        val original = Instant.parse("2026-12-15T05:00:00Z").toEpochMilli()
        val query = FakeQuery { call ->
            when {
                call.uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()) -> cursor(
                    call.projection,
                    listOf(
                        instanceRow(12, 1, start, start + 3_600_000, title = "改期", originalId = 11L, originalInstanceTime = original),
                        instanceRow(13, 1, start, start + 3_600_000, title = "改期2", originalSyncId = "sync-9", originalInstanceTime = original),
                    ),
                )
                call.uri == CalendarContract.Events.CONTENT_URI -> cursor(call.projection, listOf(mapOf(CalendarContract.Events._ID to 14L)))
                call.uri == CalendarContract.Attendees.CONTENT_URI -> cursor(call.projection, emptyList())
                else -> error("unexpected ${call.uri}")
            }
        }
        val events = CalendarContractReader(query).events(setOf("1"), from, until)
        assertEquals(2, events.size)
        assertTrue(events[0].recurring)
        assertTrue(events[1].recurring)
    }

    @Test
    fun invalidationDuringInstancesQueryStopsBeforeAttendeesAndSeriesLookups() {
        val from = Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()
        val until = Instant.parse("2026-12-21T00:00:00Z").toEpochMilli()
        val start = Instant.parse("2026-12-15T06:00:00Z").toEpochMilli()
        var valid = true
        val query = FakeQuery { call ->
            assertTrue(call.uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()))
            valid = false // 取消勾選／撤權在 Instances 查詢途中生效
            cursor(
                call.projection,
                listOf(
                    instanceRow(11, 1, start, start + 2_700_000, title = "團隊週會", rrule = "FREQ=WEEKLY"),
                    instanceRow(
                        12, 1, start, start + 3_600_000, title = "改期例外",
                        originalId = 11L, originalInstanceTime = start, rrule = "FREQ=WEEKLY",
                    ),
                ),
            )
        }
        val events = CalendarContractReader(query).events(setOf("1"), from, until) { valid }
        assertEquals(emptyList<CalendarEvent>(), events)
        assertEquals("失效後不得再查與會者或母系列", 1, query.calls.size)
        assertTrue(query.calls.single().uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()))
    }

    @Test
    fun invalidationDuringAttendeesQueryStopsBeforeSeriesLookup() {
        val from = Instant.parse("2026-12-14T00:00:00Z").toEpochMilli()
        val until = Instant.parse("2026-12-21T00:00:00Z").toEpochMilli()
        val start = Instant.parse("2026-12-15T06:00:00Z").toEpochMilli()
        var valid = true
        val query = FakeQuery { call ->
            when {
                call.uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()) -> cursor(
                    call.projection,
                    listOf(
                        instanceRow(
                            12, 1, start, start + 3_600_000, title = "改期例外",
                            originalSyncId = "sync-1", originalInstanceTime = start, rrule = "FREQ=WEEKLY",
                        ),
                    ),
                )
                call.uri == CalendarContract.Attendees.CONTENT_URI -> {
                    valid = false
                    cursor(call.projection, emptyList())
                }
                else -> error("失效後不得再查母系列或任何 provider：${call.uri}")
            }
        }
        val events = CalendarContractReader(query).events(setOf("1"), from, until) { valid }
        assertEquals(emptyList<CalendarEvent>(), events)
        assertEquals(2, query.calls.size)
        assertTrue(query.calls[0].uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()))
        assertEquals(CalendarContract.Attendees.CONTENT_URI, query.calls[1].uri)
    }

    @Test
    fun invalidationBeforeEventsStartsNoProviderQueryAtAll() {
        val query = FakeQuery { error("失效時不該查任何 provider") }
        val events = CalendarContractReader(query).events(setOf("1"), 0, 1) { false }
        assertEquals(emptyList<CalendarEvent>(), events)
        assertTrue(query.calls.isEmpty())
    }

    @Test
    fun sourceIdentityIsVerifiableOnlyWithNonBlankAccountNameOrOwner() {
        assertFalse(DeviceCalendar("1", "空白帳號", "   ", "com.google", null).sourceIdentity().isVerifiable())
        assertFalse(DeviceCalendar("1", "只有類型", "", "com.google", null).sourceIdentity().isVerifiable())
        assertFalse(DeviceCalendar("1", "空白 owner", "", "", "   ").sourceIdentity().isVerifiable())
        assertTrue(DeviceCalendar("1", "具名帳號", "tom@toptom.example", "", null).sourceIdentity().isVerifiable())
        assertTrue(DeviceCalendar("1", "owner 帳號", "", "", "owner@toptom.example").sourceIdentity().isVerifiable())
    }

    @Test
    fun emptySelectionReadsNoEventsAndNullCursorIsAnErrorNotAnEmptyCalendar() {
        val query = FakeQuery { error("未勾選就不該查 provider") }
        assertEquals(emptyList<CalendarEvent>(), CalendarContractReader(query).events(emptySet(), 0, 1))
        assertTrue(query.calls.isEmpty())

        val failing = CalendarContractReader(FakeQuery { null })
        try {
            failing.calendars()
            fail("null cursor 應該丟 IOException")
        } catch (expected: IOException) {
            assertTrue(expected.message.orEmpty().isNotEmpty())
        }
        try {
            CalendarContractReader(FakeQuery { throw SecurityException("revoked") }).events(setOf("1"), 0, 1)
            fail("SecurityException 要讓上層知道權限被收回")
        } catch (expected: SecurityException) {
            assertEquals("revoked", expected.message)
        }
    }
}
