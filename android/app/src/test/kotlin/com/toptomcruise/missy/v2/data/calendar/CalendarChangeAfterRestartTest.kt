package com.toptomcruise.missy.v2.data.calendar

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testDatabase
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 票 #434：App 被系統關掉的期間會議改了時間，重開後第一次讀到就要比得出來。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CalendarChangeAfterRestartTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T01:00:00Z").toEpochMilli())
    private val vault = Vault(testDatabase(), clock, { taipei })
    private val scopes = mutableListOf<CoroutineScope>()
    private val changes = CopyOnWriteArrayList<Pair<String, String>>()

    private class Source(@Volatile var start: String) : CalendarSource {
        override fun calendars() = listOf(DeviceCalendar("work", "工作", "tom@toptom.example", "com.google", "tom@toptom.example"))
        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> {
            val at = Instant.parse(start).toEpochMilli()
            return listOf(CalendarEvent(calendarId = "work", eventId = "ev", instanceStartMs = 0, title = "小島餐飲 POS 導入", startMs = at, endMs = at + 3_600_000, allDay = false, cancelled = false, declined = false))
                .filter { it.calendarId in calendarIds }
        }
    }

    @After
    fun tearDown() = scopes.forEach { it.cancel() }

    private fun open(source: Source): CalendarCoordinator {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        return CalendarCoordinator(vault, source, clock, { taipei }, scope) { true }.also {
            it.onCalendarChanged = { old, new -> if (old != new) changes += old.single().startMs.toString() to new.single().startMs.toString() }
        }
    }

    private fun await(what: String, ok: () -> Boolean) {
        repeat(400) { if (ok()) return; Thread.sleep(10) }
        error("等不到：$what")
    }

    private fun started(c: CalendarCoordinator, iso: String) = c.snapshot()?.events?.singleOrNull()?.startMs == Instant.parse(iso).toEpochMilli()

    /** 對照組：App 一直活著就比得出來。 */
    @Test
    fun app_alive_reports_reschedule() = run(restart = false)

    @Test
    fun app_restarted_reports_reschedule() = run(restart = true)

    private fun run(restart: Boolean) {
        val before = "2026-12-18T06:00:00Z"
        val after = "2026-12-18T08:00:00Z"
        val source = Source(before)
        val first = open(source)
        await("清單") { first.state.value.catalogLoaded }
        first.setSelected("work", true)
        await("第一次讀") { started(first, before) }
        source.start = after
        if (restart) scopes.forEach { it.cancel() }
        val current = if (restart) open(source) else first.also { it.requestRefresh() }
        await("改時間後讀到") { started(current, after) }
        Thread.sleep(200)
        assertEquals(listOf(Instant.parse(before).toEpochMilli().toString() to Instant.parse(after).toEpochMilli().toString()), changes.toList())
    }
}
