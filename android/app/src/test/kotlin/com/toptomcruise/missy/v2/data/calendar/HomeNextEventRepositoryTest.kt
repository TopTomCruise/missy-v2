package com.toptomcruise.missy.v2.data.calendar

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.NextEventUi
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 票 #186 第一半：MissyRepository 對外的首頁「下一場」狀態（HomeUi.nextEvent）。
 * 真的 Vault／MissyRepository，只把行事曆來源與系統權限換成合成替身；守撤權、取消勾選、重讀失敗、
 * 時間到點／跨午夜／換時區，以及行程改時間的「已更新」記憶體標記。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class HomeNextEventRepositoryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val la = ZoneId.of("America/Los_Angeles")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli()) // 台北 13:35
    private val scopes = mutableListOf<CoroutineScope>()
    private val cleanup = mutableListOf<() -> Unit>()

    private val work = DeviceCalendar("work", "工作", "tom@toptom.example")
    private val personal = DeviceCalendar("personal", "個人", "tom@personal.example")
    private val calendars = listOf(work, personal)

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun revokingPermissionRemovesNextEventImmediatelyWithoutShowingOldEventOrNone() {
        val permission = AtomicBoolean(true)
        val source = FakeSource(calendars, listOf(event("work", "ev_next", "晴禾選品・五店擴點討論")))
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { permission.get() }
        awaitCalendarReady(repo)

        repo.setCalendarSelected("work", true)
        awaitHome(repo) { it.nextEvent is NextEventUi.Present && it.nextEvent.title == "晴禾選品・五店擴點討論" }

        permission.set(false)
        repo.refreshCalendarPermission()
        val home = awaitHome(repo) { it.nextEvent == NextEventUi.Absent }
        assertEquals(NextEventUi.Absent, home.nextEvent)
        await { !repo.calendar.value.allowed }
        assertNull("撤權後不可有舊快照", repo.calendarSnapshot())
    }

    @Test
    fun choosingNoCalendarWithPermissionIsAbsentNotNoneAndUncheckingAllBecomesAbsent() {
        val source = FakeSource(calendars, listOf(event("work", "ev_next", "晴禾選品・五店擴點討論")))
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)

        // 有權限但一個行事曆都沒勾：C3（Absent），不可以說「今天沒有下一場了」。
        assertEquals("首次允許全不勾", NextEventUi.Absent, latestHome(repo).nextEvent)
        assertTrue(repo.calendar.value.allowed)
        assertEquals(0, repo.calendar.value.selectedCount)

        repo.setCalendarSelected("work", true)
        awaitHome(repo) { it.nextEvent is NextEventUi.Present }

        // 主動取消唯一勾選：立刻回到 Absent（不是 None），快照也不能留下該本行程。
        repo.setCalendarSelected("work", false)
        awaitHome(repo) { it.nextEvent == NextEventUi.Absent }
        await { repo.calendar.value.selectedCount == 0 && repo.calendarSnapshot()?.events.orEmpty().isEmpty() }
        assertEquals(NextEventUi.Absent, latestHome(repo).nextEvent)
    }

    @Test
    fun uncheckingOneCalendarDropsItsEventImmediatelyAndKeepsOther() {
        val source = FakeSource(
            calendars,
            listOf(
                event("work", "ev_work", "工作會議", start = "2026-12-18T06:00:00Z", end = "2026-12-18T07:00:00Z"),
                event("personal", "ev_personal", "牙醫回診", start = "2026-12-18T07:00:00Z", end = "2026-12-18T08:00:00Z"),
            ),
        )
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "工作會議" }
        repo.setCalendarSelected("personal", true)
        awaitHome(repo) { repo.calendarSnapshot()?.events?.map { e -> e.title }?.toSet() == setOf("工作會議", "牙醫回診") }

        // 取消勾選工作：工作會議立刻從下一場消失，換成個人的牙醫回診。
        repo.setCalendarSelected("work", false)
        val home = awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "牙醫回診" }
        val next = home.nextEvent as NextEventUi.Present
        assertEquals("個人", next.calendarName)
        assertEquals(setOf("牙醫回診"), repo.calendarSnapshot()?.events?.map { it.title }?.toSet())
    }

    @Test
    fun readFailureKeepsLastSuccessfulEventAndNeverTurnsFailureIntoNone() {
        val source = FakeSource(calendars, listOf(event("work", "ev_next", "晴禾選品・五店擴點討論")))
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        val shown = awaitHome(repo) { it.nextEvent is NextEventUi.Present }
        val shownNext = shown.nextEvent as NextEventUi.Present

        // 讀取失敗：保留上次成功快照的那一場，不變成 C2。
        source.calendarsHandler = { throw IOException("provider down") }
        clock.now += 60_000
        repo.refreshCalendar()
        await { repo.calendar.value.readFailed }
        val failedWithEvent = awaitHome(repo) { it.nextEvent is NextEventUi.Present }.nextEvent as NextEventUi.Present
        assertEquals(shownNext.title, failedWithEvent.title)
        assertEquals(shownNext.occurrenceKey, failedWithEvent.occurrenceKey)
        assertEquals(shownNext.timeLabel, failedWithEvent.timeLabel)
        assertFalse(failedWithEvent.updated)
        assertEquals("上次成功時間保留", clock.now - 60_000, repo.calendar.value.lastSuccessAtMs)

        // 上次成功快照本來就沒有可顯示的下一場：成功時是 None（C2），失敗時必須變 Absent（不冒充今天沒有）。
        source.calendarsHandler = { calendars }
        source.eventsHandler = { emptyList() }
        clock.now += 60_000
        repo.refreshCalendar()
        await { !repo.calendar.value.readFailed && repo.calendarSnapshot()?.events?.isEmpty() == true }
        awaitHome(repo) { it.nextEvent == NextEventUi.None }

        source.calendarsHandler = { throw IOException("provider down again") }
        clock.now += 60_000
        repo.refreshCalendar()
        await { repo.calendar.value.readFailed }
        val failedWithoutEvent = awaitHome(repo) { it.nextEvent == NextEventUi.Absent }
        assertEquals("讀取失敗且無快照行程不可寫成今天沒有下一場", NextEventUi.Absent, failedWithoutEvent.nextEvent)
    }

    @Test
    fun clockPassingEventEndSwitchesToNextThenNoneWithoutReopen() {
        val source = FakeSource(
            calendars,
            listOf(
                event("work", "ev_a", "第一場", start = "2026-12-18T06:00:00Z", end = "2026-12-18T07:00:00Z"),
                event("work", "ev_b", "第二場", start = "2026-12-18T08:30:00Z", end = "2026-12-18T09:30:00Z"),
            ),
        )
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "第一場" }

        // 停在首頁時 15:00 第一場結束：換到 16:30 第二場。
        clock.now = Instant.parse("2026-12-18T07:00:00Z").toEpochMilli()
        repo.refreshHome()
        val second = awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "第二場" }.nextEvent as NextEventUi.Present
        assertEquals("16:30–17:30", second.timeLabel)
        assertEquals("還有 1\u00A0小時 30\u00A0分鐘", second.countdownLabel)

        // 第二場也結束：今天沒有下一場了（C2）。
        clock.now = Instant.parse("2026-12-18T09:30:00Z").toEpochMilli()
        repo.refreshHome()
        awaitHome(repo) { it.nextEvent == NextEventUi.None }
    }

    @Test
    fun crossingMidnightRecomputesTodayAndDropsYesterdaysCrossMidnightEvent() {
        val source = FakeSource(
            calendars,
            listOf(
                event("work", "ev_cross", "夜間盤點", start = "2026-12-18T15:00:00Z", end = "2026-12-18T17:00:00Z"),
                event("work", "ev_new_day", "隔天早會", start = "2026-12-19T01:00:00Z", end = "2026-12-19T02:00:00Z"),
            ),
        )
        clock.now = Instant.parse("2026-12-18T15:30:00Z").toEpochMilli() // 台北 12/18 23:30
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "夜間盤點" }

        // 跨午夜（12/19 00:30）：昨天開始的續段不算今天，換成 12/19 的早會。
        clock.now = Instant.parse("2026-12-18T16:30:00Z").toEpochMilli()
        repo.refreshHome()
        val after = awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "隔天早會" }.nextEvent as NextEventUi.Present
        assertEquals("09:00–10:00", after.timeLabel)
    }

    @Test
    fun changingTimezoneRecomputesTodayBeforeShowingNextEvent() {
        val onlyInTaipeiToday = event(
            "work",
            "ev_taipei_evening",
            "台北晚上",
            start = "2026-12-19T12:00:00Z", // 台北 12/19 20:00；洛杉磯 12/19 04:00（明天）
            end = "2026-12-19T13:00:00Z",
        )
        var zone = taipei
        clock.now = Instant.parse("2026-12-18T18:00:00Z").toEpochMilli() // 台北 12/19 02:00；洛杉磯 12/18 10:00
        val repo = repository(
            Vault(testDatabase(), clock, { zone }),
            FakeSource(calendars, listOf(onlyInTaipeiToday)),
            zoneProvider = { zone },
        ) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "台北晚上" }

        // 手機時區換到洛杉磯：同一個時鐘下，該場變成明天，今天沒有下一場（C2）。
        zone = la
        repo.refreshHome()
        awaitHome(repo) { it.nextEvent == NextEventUi.None }
    }

    @Test
    fun refreshCalendarPermissionWhenAlreadyAllowedRereadsSoRescheduledEventShowsUpdated() {
        val source = FakeSource(calendars, listOf(event("work", "ev_next", "晴禾選品・五店擴點討論")))
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        awaitHome(repo) { it.nextEvent is NextEventUi.Present }
        val readsBefore = source.eventRequests.size

        // 在別的 App 改時間後回到前景：權限仍允許，MainActivity.onResume 只呼叫 refreshCalendarPermission()。
        source.events = listOf(
            event(
                "work",
                "ev_next",
                "晴禾選品・五店擴點討論",
                start = "2026-12-18T07:30:00Z",
                end = "2026-12-18T08:30:00Z",
            ),
        )
        repo.refreshCalendarPermission()
        await { source.eventRequests.size > readsBefore }
        await { repo.calendarSnapshot()?.events?.singleOrNull()?.startMs == Instant.parse("2026-12-18T07:30:00Z").toEpochMilli() }
        val moved = awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.updated == true }.nextEvent as NextEventUi.Present
        assertEquals("15:30–16:30", moved.timeLabel)
        assertEquals("15:30", moved.startClock)
    }

    @Test
    fun rescheduleMarksSameEventUpdatedClearsOnUnchangedReadAndIsMemoryOnlyOnReopen() {
        val db = testDatabase()
        val source = FakeSource(calendars, listOf(event("work", "ev_next", "晴禾選品・五店擴點討論")))
        val repo = repository(Vault(db, clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        val initial = awaitHome(repo) { it.nextEvent is NextEventUi.Present }.nextEvent as NextEventUi.Present
        assertEquals("14:00–15:00", initial.timeLabel)
        assertFalse(initial.updated)

        // 同一場改到 15:30–16:30（同 eventId、同 instanceStart）：原地更新並標「已更新」。
        source.events = listOf(
            event(
                "work",
                "ev_next",
                "晴禾選品・五店擴點討論",
                start = "2026-12-18T07:30:00Z",
                end = "2026-12-18T08:30:00Z",
            ),
        )
        clock.now += 60_000 // 13:36
        repo.refreshCalendar()
        val moved = awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.updated == true }.nextEvent as NextEventUi.Present
        assertEquals("晴禾選品・五店擴點討論", moved.title)
        assertEquals("15:30–16:30", moved.timeLabel)
        assertEquals("15:30", moved.startClock)
        assertEquals("還有 1\u00A0小時 54\u00A0分鐘", moved.countdownLabel)
        assertEquals(initial.occurrenceKey, moved.occurrenceKey)

        // 下一次成功重讀相同內容：標記收掉。
        clock.now += 60_000
        repo.refreshCalendar()
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.let { p -> !p.updated && p.startClock == "15:30" } == true }

        // 再改一次時間讓標記出現，然後模擬重開 App（新的 Vault／Repository，同一顆資料庫與來源）：標記不在。
        source.events = listOf(
            event("work", "ev_next", "晴禾選品・五店擴點討論", start = "2026-12-18T07:00:00Z", end = "2026-12-18T08:00:00Z"),
        )
        clock.now += 60_000
        repo.refreshCalendar()
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.updated == true }

        val reopened = repository(Vault(db, clock, { taipei }), source) { true }
        val afterReopen = awaitHome(reopened) { it.nextEvent is NextEventUi.Present }.nextEvent as NextEventUi.Present
        assertEquals("15:00–16:00", afterReopen.timeLabel)
        assertFalse("重開 App 不保留「已更新」標記", afterReopen.updated)
    }

    @Test
    fun switchingToAnotherEventWhoseTimeChangedIsNotMarkedUpdated() {
        val source = FakeSource(
            calendars,
            listOf(
                event("work", "ev_a", "甲會議", start = "2026-12-18T06:00:00Z", end = "2026-12-18T07:00:00Z"),
                event("work", "ev_b", "乙會議", start = "2026-12-18T08:30:00Z", end = "2026-12-18T09:30:00Z"),
            ),
        )
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "甲會議" }

        // 甲取消、乙往前改到 15:00：下一場換成另一個行程乙，不算「甲已更新」。
        source.events = listOf(
            event("work", "ev_a", "甲會議", start = "2026-12-18T06:00:00Z", end = "2026-12-18T07:00:00Z", cancelled = true),
            event("work", "ev_b", "乙會議", start = "2026-12-18T07:00:00Z", end = "2026-12-18T08:00:00Z"),
        )
        clock.now += 60_000
        repo.refreshCalendar()
        val switched = awaitHome(repo) { (it.nextEvent as? NextEventUi.Present)?.title == "乙會議" }.nextEvent as NextEventUi.Present
        assertEquals("15:00–16:00", switched.timeLabel)
        assertFalse("換成另一個行程不算已更新", switched.updated)
    }

    @Test
    fun twoAccountsKeepSeparateNextEvents() {
        val repoA = repository(Vault(testDatabase(), clock, { taipei }), FakeSource(calendars, listOf(event("work", "ev_a", "甲的會議"))), workspaceId = "ws_a") { true }
        val repoB = repository(Vault(testDatabase(), clock, { taipei }), FakeSource(calendars, listOf(event("work", "ev_b", "乙的會議"))), workspaceId = "ws_b") { true }
        awaitCalendarReady(repoA)
        awaitCalendarReady(repoB)
        repoA.setCalendarSelected("work", true)
        repoB.setCalendarSelected("work", true)
        awaitHome(repoA) { (it.nextEvent as? NextEventUi.Present)?.title == "甲的會議" }
        awaitHome(repoB) { (it.nextEvent as? NextEventUi.Present)?.title == "乙的會議" }
        assertEquals("甲的會議", (latestHome(repoA).nextEvent as NextEventUi.Present).title)
        assertEquals("乙的會議", (latestHome(repoB).nextEvent as NextEventUi.Present).title)
    }

    private fun event(
        calendarId: String,
        eventId: String,
        title: String,
        start: String = "2026-12-18T06:00:00Z",
        end: String = "2026-12-18T07:00:00Z",
        instanceStartMs: Long = 0,
        allDay: Boolean = false,
        cancelled: Boolean = false,
        declined: Boolean = false,
    ) = CalendarEvent(
        calendarId = calendarId,
        eventId = eventId,
        instanceStartMs = instanceStartMs,
        title = title,
        startMs = Instant.parse(start).toEpochMilli(),
        endMs = Instant.parse(end).toEpochMilli(),
        allDay = allDay,
        cancelled = cancelled,
        declined = declined,
    )

    private class FakeSource(
        var calendars: List<DeviceCalendar>,
        var events: List<CalendarEvent>,
    ) : CalendarSource {
        val calendarCalls = AtomicInteger()
        val eventRequests = CopyOnWriteArrayList<Set<String>>()
        @Volatile var calendarsHandler: () -> List<DeviceCalendar> = { calendars }
        @Volatile var eventsHandler: (Set<String>) -> List<CalendarEvent> = { ids -> events.filter { it.calendarId in ids } }

        override fun calendars(): List<DeviceCalendar> {
            calendarCalls.incrementAndGet()
            return calendarsHandler()
        }

        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> {
            eventRequests += calendarIds.toSet()
            return eventsHandler(calendarIds)
        }
    }

    private fun repository(
        vault: Vault,
        source: CalendarSource,
        workspaceId: String = "ws_a",
        zoneProvider: () -> ZoneId = { taipei },
        permission: () -> Boolean,
    ): MissyRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        scopes += scope
        val dir = tempDir()
        cleanup += { dir.deleteRecursively() }
        val api = FakeCloudApi()
        val auth = AuthRepository(api, FakeSession(workspaceId), { _, _ -> "id-token" }, "client-id")
        val editor = DraftEditor(vault, api, clock, schedule = {})
        return MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { zoneProvider().id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = FakeNetwork(),
            workspaceId = workspaceId,
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = zoneProvider,
            calendarSource = source,
            calendarPermission = permission,
        )
    }

    private fun awaitCalendarReady(repo: MissyRepository) =
        await { repo.calendar.value.catalogLoaded }

    private fun latestHome(repo: MissyRepository): com.toptomcruise.missy.v2.data.state.HomeUi =
        awaitHome(repo) { true }

    private fun awaitHome(
        repo: MissyRepository,
        predicate: (com.toptomcruise.missy.v2.data.state.HomeUi) -> Boolean,
    ): com.toptomcruise.missy.v2.data.state.HomeUi = runBlocking {
        withTimeout(10_000) { repo.home().first(predicate) }
    }

    private fun await(timeoutMs: Long = 8_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("等候條件逾時", predicate())
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        private var markedExpired = false
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
            markedExpired = false
        }

        override fun clear() {
            current = null
            markedExpired = false
        }

        override fun markExpired() {
            markedExpired = true
        }

        override fun expired(): Boolean = markedExpired
    }
}
