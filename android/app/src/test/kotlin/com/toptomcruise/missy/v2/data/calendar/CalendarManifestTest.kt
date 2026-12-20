package com.toptomcruise.missy.v2.data.calendar

import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #185：讀手機行事曆只要 READ_CALENDAR，不要寫入權限，也不碰 Google Calendar API 權限。 */
class CalendarManifestTest {
    private val main: File = sequenceOf(File("src/main"), File("app/src/main"))
        .firstOrNull { it.isDirectory } ?: File("src/main")

    @Test
    fun manifestRequestsReadCalendarButNeverWriteCalendar() {
        val manifest = File(main, "AndroidManifest.xml").readText()
        val calendarPermissions = Regex("android\\.permission\\.[A-Z_]*CALENDAR[A-Z_]*")
            .findAll(manifest)
            .map { it.value }
            .toSet()
        assertTrue("android.permission.READ_CALENDAR" in calendarPermissions, "manifest 缺少 READ_CALENDAR")
        assertFalse("android.permission.WRITE_CALENDAR" in calendarPermissions, "manifest 不得要求寫入行事曆")
        assertEquals(setOf("android.permission.READ_CALENDAR"), calendarPermissions)
    }
}
