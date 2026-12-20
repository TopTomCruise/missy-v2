package com.toptomcruise.missy.v2.data.calendar

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.CalendarSettingsUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.tempDir
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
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
 * 票 #185 本機快照與選取公開入口：真的 Vault（同一顆 SQLite）＋真的 MissyRepository，
 * 手機行事曆來源與系統權限換成合成替身；不碰任何真實行程。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class CalendarRepositoryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:40:00Z").toEpochMilli())
    private val repositoryScopes = mutableListOf<CoroutineScope>()
    private val cleanup = mutableListOf<() -> Unit>()

    private val work = DeviceCalendar("work", "工作", "tom@toptom.example")
    private val personal = DeviceCalendar("personal", "個人", "tom@personal.example")
    private val family = DeviceCalendar("family", "家庭", "shared@family.example")
    private val holiday = DeviceCalendar("holiday", "假日", "tom@toptom.example")
    private val allCalendars = listOf(work, personal, family, holiday)

    private val workEvent = event("work", "ev_work", "晴禾選品・五店擴點討論")
    private val personalEvent = event("personal", "ev_personal", "牙醫回診")
    private val familyEvent = event("family", "ev_family", "家庭晚餐")
    private val holidayEvent = event("holiday", "ev_holiday", "國定假日")
    private val allEvents = listOf(workEvent, personalEvent, familyEvent, holidayEvent)

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @After
    fun tearDown() {
        repositoryScopes.forEach { it.cancel() }
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun unauthorizedDoesNotReadOrExposeOldEventsAndRevocationClearsSnapshot() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        val permission = AtomicBoolean(false)
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(vault, source) { permission.get() }

        assertFalse(repo.calendar.value.allowed)
        assertEquals(0, source.calendarCalls.get())
        assertNull("未授權不能有舊行程快照", repo.calendarSnapshot())

        permission.set(true)
        repo.refreshCalendarPermission()
        await { repo.calendar.value.catalogLoaded }
        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.map { it.title } == listOf("晴禾選品・五店擴點討論") }
        assertEquals(listOf("work"), repo.calendarSnapshot()?.events?.map { it.calendarId })
        val readsAfterSuccess = source.calendarCalls.get()
        val eventsAfterSuccess = source.eventRequests.size

        permission.set(false)
        repo.refreshCalendarPermission()
        await { !repo.calendar.value.allowed }
        assertFalse(repo.calendar.value.allowed)
        assertEquals(0, repo.calendar.value.selectedCount)
        assertTrue(repo.calendar.value.calendars.isEmpty())
        assertEquals("撤銷後不再讀", readsAfterSuccess, source.calendarCalls.get())
        assertEquals("撤銷後不再讀行程", eventsAfterSuccess, source.eventRequests.size)
        assertNull("撤銷後不顯示舊行程", repo.calendarSnapshot())

        // 重開：舊快照已被清掉；就算重新允許且這次讀取失敗，也不能把撤銷前的行程搬回來。
        val failing = FakeSource(allCalendars, allEvents)
        failing.calendarsHandler = { throw IOException("provider down") }
        val reopened = repository(Vault(db, clock, { taipei }), failing) { true }
        await { reopened.calendar.value.readFailed }
        assertNull("重開讀取失敗不可顯示撤銷前的舊行程", reopened.calendarSnapshot())
        assertTrue(reopened.calendarSnapshot()?.events.orEmpty().isEmpty())
        assertEquals(0, reopened.calendar.value.calendars.size)
    }

    @Test
    fun readsOnlyCheckedCalendarsAndUncheckingRemovesThatBookKeepsOthersAndSurvivesReopen() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(vault, source) { true }

        await { repo.calendar.value.catalogLoaded }
        assertEquals(4, repo.calendar.value.calendars.size)
        assertEquals("預設不替使用者勾選", 0, repo.calendar.value.selectedCount)
        assertTrue("沒有勾選就不讀任何行程", source.eventRequests.isEmpty())

        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.map { it.title } == listOf("晴禾選品・五店擴點討論") }
        assertEquals(setOf("work"), source.eventRequests.last())

        repo.setCalendarSelected("personal", true)
        await { repo.calendarSnapshot()?.events?.map { it.title }?.toSet() == setOf("晴禾選品・五店擴點討論", "牙醫回診") }
        assertEquals(setOf("work", "personal"), source.eventRequests.last())

        repo.setCalendarSelected("work", false)
        await { repo.calendar.value.calendars.first { it.id == "work" }.selected == false && source.eventRequests.last() == setOf("personal") }
        val filtered = repo.calendarSnapshot()
        assertEquals("取消勾選那本不再出現，其他保留", listOf("牙醫回診"), filtered?.events?.map { it.title })
        assertFalse(repo.calendar.value.calendars.first { it.id == "work" }.selected)
        assertTrue(repo.calendar.value.calendars.first { it.id == "personal" }.selected)
        assertEquals(1, repo.calendar.value.selectedCount)
        assertTrue("從未勾選的家庭、假日不被讀", source.eventRequests.flatten().none { it == "family" || it == "holiday" })

        // 重開：同一個資料庫檔開新的 Vault／Repository；這次 provider 讀失敗，仍要看得到上次成功的資料與勾選。
        val failing = FakeSource(allCalendars, allEvents)
        failing.calendarsHandler = { throw IOException("provider down") }
        val reopened = repository(Vault(db, clock, { taipei }), failing) { true }
        await { reopened.calendar.value.readFailed }
        assertTrue(reopened.calendar.value.allowed)
        assertEquals(listOf("牙醫回診"), reopened.calendarSnapshot()?.events?.map { it.title })
        assertEquals(1, reopened.calendar.value.selectedCount)
        assertEquals(
            mapOf("work" to false, "personal" to true, "family" to false, "holiday" to false),
            reopened.calendar.value.calendars.associate { it.id to it.selected },
        )
    }

    @Test
    fun firstGrantStartsEmptyAndManualChoiceIncludingUncheckingAllIsRememberedAcrossReopen() {
        val db = testDatabase()
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(Vault(db, clock, { taipei }), source) { true }

        // 首次允許：全部未勾、零行程讀取（只讀行事曆 metadata）。
        await { repo.calendar.value.catalogLoaded }
        assertTrue(repo.calendar.value.allowed)
        assertEquals(0, repo.calendar.value.selectedCount)
        assertEquals(4, repo.calendar.value.calendars.size)
        assertTrue("首次授權不可預先勾選", repo.calendar.value.calendars.none { it.selected })
        assertTrue("首次授權不自動讀任何行程", source.eventRequests.isEmpty())

        // 使用者手動勾一本：只讀那一本的行程，選過就記住。
        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.map { it.calendarId } == listOf("work") }
        assertEquals(1, repo.calendar.value.selectedCount)
        assertEquals("work", repo.calendar.value.calendars.single { it.selected }.id)
        assertEquals(setOf("work"), source.eventRequests.last())

        // 重開（同一個資料庫的新 Vault／Repository）：仍記住手選的工作，也只讀那一本。
        val reopenedSource = FakeSource(allCalendars, allEvents)
        val reopened = repository(Vault(db, clock, { taipei }), reopenedSource) { true }
        await {
            reopened.calendar.value.catalogLoaded &&
                reopenedSource.eventRequests.isNotEmpty() &&
                reopened.calendarSnapshot()?.events?.map { it.calendarId } == listOf("work")
        }
        assertEquals(1, reopened.calendar.value.selectedCount)
        assertEquals(
            mapOf("work" to true, "personal" to false, "family" to false, "holiday" to false),
            reopened.calendar.value.calendars.associate { it.id to it.selected },
        )
        assertTrue(reopenedSource.eventRequests.isNotEmpty())
        assertTrue("重開後只讀手選的那一本", reopenedSource.eventRequests.all { it == setOf("work") })
        assertEquals(listOf("晴禾選品・五店擴點討論"), reopened.calendarSnapshot()?.events?.map { it.title })

        // 主動全部取消：立刻 0 個、不讀行程；再重開仍是 0 個、零行程讀取，且是已允許不是未允許。
        val eventReadsBeforeUncheck = reopenedSource.eventRequests.size
        reopened.setCalendarSelected("work", false)
        await {
            reopened.calendar.value.selectedCount == 0 &&
                reopened.calendarSnapshot()?.events.orEmpty().isEmpty()
        }
        assertTrue(reopened.calendar.value.allowed)
        assertTrue(reopened.calendar.value.calendars.none { it.selected })
        assertEquals("全部取消後不再讀行程", eventReadsBeforeUncheck, reopenedSource.eventRequests.size)

        val zeroSource = FakeSource(allCalendars, allEvents)
        val zeroReopened = repository(Vault(db, clock, { taipei }), zeroSource) { true }
        await { zeroReopened.calendar.value.catalogLoaded }
        assertTrue("0 個是已允許，要與權限被撤銷的未允許區分", zeroReopened.calendar.value.allowed)
        assertEquals(4, zeroReopened.calendar.value.calendars.size)
        assertEquals(0, zeroReopened.calendar.value.selectedCount)
        assertTrue("全部取消重開仍全部未勾", zeroReopened.calendar.value.calendars.none { it.selected })
        assertTrue("全部取消重開後零行程讀取", zeroSource.eventRequests.isEmpty())
        assertTrue(zeroReopened.calendarSnapshot()?.events.orEmpty().isEmpty())
    }

    @Test
    fun readFailureKeepsLastSuccessfulSnapshotAndClearlyReportsFailure() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(vault, source) { true }
        await { repo.calendar.value.catalogLoaded }
        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.isNotEmpty() == true }
        val successAt = clock.now
        val snapshotBefore = repo.calendarSnapshot()

        clock.now += 60_000
        source.calendarsHandler = { throw IOException("provider down") }
        repo.refreshCalendar()
        await { repo.calendar.value.readFailed }
        assertTrue(repo.calendar.value.allowed)
        assertEquals("失敗要明示，不冒充成功", true, repo.calendar.value.readFailed)
        assertEquals(successAt, repo.calendar.value.lastSuccessAtMs)
        assertEquals(snapshotBefore, repo.calendarSnapshot())
        assertEquals(4, repo.calendar.value.calendars.size)
        assertEquals(1, repo.calendar.value.selectedCount)

        // 失敗後重開 App 仍如實顯示失敗與上次成功資料。
        val reopened = repository(Vault(db, clock, { taipei }), source) { true }
        await { reopened.calendar.value.readFailed }
        assertEquals(successAt, reopened.calendar.value.lastSuccessAtMs)
        assertEquals(listOf("晴禾選品・五店擴點討論"), reopened.calendarSnapshot()?.events?.map { it.title })

        // 下次成功才恢復成功狀態。
        source.calendarsHandler = { allCalendars }
        clock.now += 60_000
        reopened.refreshCalendar()
        await { !reopened.calendar.value.readFailed && reopened.calendar.value.lastSuccessAtMs == clock.now }
        assertEquals(listOf("晴禾選品・五店擴點討論"), reopened.calendarSnapshot()?.events?.map { it.title })
    }

    @Test
    fun simultaneousRefreshRequestsCollapseIntoOneReadAndOneStateUpdate() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        val permission = AtomicBoolean(false)
        val source = FakeSource(allCalendars, allEvents)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        source.calendarsHandler = {
            started.countDown()
            assertTrue(release.await(5, TimeUnit.SECONDS))
            allCalendars
        }
        val repo = repository(vault, source) { permission.get() }
        val seen = CopyOnWriteArrayList<CalendarSettingsUi>()
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        repositoryScopes += collectorScope
        collectorScope.launch { repo.calendar.collect { seen += it } }

        permission.set(true)
        repo.refreshCalendarPermission()
        assertTrue(started.await(5, TimeUnit.SECONDS))
        repo.refreshCalendar()
        repo.refreshCalendar()
        repo.refreshCalendar()
        release.countDown()
        await { repo.calendar.value.catalogLoaded }
        await { seen.any { it.catalogLoaded } }
        Thread.sleep(120)

        assertEquals("同時重讀只讀一次", 1, source.calendarCalls.get())
        assertEquals("畫面只收到一次成功更新", 1, seen.count { it.catalogLoaded })
        assertTrue(repo.calendar.value.allowed && repo.calendar.value.catalogLoaded)
    }

    @Test
    fun oldReadCannotOverwriteNewerSelection() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(vault, source) { true }
        await { repo.calendar.value.catalogLoaded }
        val initialSuccessAt = repo.calendar.value.lastSuccessAtMs
        clock.now += 60_000

        val workReadStarted = CountDownLatch(1)
        val releaseWorkRead = CountDownLatch(1)
        val personalReadStarted = CountDownLatch(1)
        val releasePersonalRead = CountDownLatch(1)
        source.eventsHandler = { ids ->
            if (ids == setOf("work")) {
                workReadStarted.countDown()
                assertTrue(releaseWorkRead.await(5, TimeUnit.SECONDS))
                listOf(workEvent)
            } else {
                personalReadStarted.countDown()
                assertTrue(releasePersonalRead.await(5, TimeUnit.SECONDS))
                allEvents.filter { it.calendarId in ids }
            }
        }

        repo.setCalendarSelected("work", true)
        assertTrue(workReadStarted.await(5, TimeUnit.SECONDS))
        // 讀取還在路上：取消工作、改勾個人。等選取真的套用後，舊請求回來只能被丟掉，不能把工作行程或成功時間蓋回來。
        repo.setCalendarSelected("work", false)
        repo.setCalendarSelected("personal", true)
        await {
            !repo.calendar.value.calendars.first { it.id == "work" }.selected &&
                repo.calendar.value.calendars.first { it.id == "personal" }.selected
        }
        releaseWorkRead.countDown()
        assertTrue("取消舊選取後要用最新選取重讀", personalReadStarted.await(5, TimeUnit.SECONDS))

        assertEquals("舊請求不算成功，不更新上次成功時間", initialSuccessAt, repo.calendar.value.lastSuccessAtMs)
        assertTrue("舊請求不得把取消勾選的工作行程帶回快照", repo.calendarSnapshot()?.events.orEmpty().isEmpty())
        releasePersonalRead.countDown()

        await {
            repo.calendar.value.calendars.first { it.id == "personal" }.selected &&
                !repo.calendar.value.calendars.first { it.id == "work" }.selected &&
                repo.calendarSnapshot()?.events?.map { it.calendarId } == listOf("personal")
        }
        Thread.sleep(120)
        val snapshot = repo.calendarSnapshot()
        assertEquals("舊請求不得蓋回取消勾選的行事曆", listOf("personal"), snapshot?.events?.map { it.calendarId })
        assertEquals("牙醫回診", snapshot?.events?.single()?.title)
        assertEquals(setOf("personal"), source.eventRequests.last())
        assertEquals(clock.now, repo.calendar.value.lastSuccessAtMs)
    }

    @Test
    fun uncheckingDuringCalendarsQueryStopsBeforeAnyEventQueryAndStillRereadsZeroSelection() {
        val permission = AtomicBoolean(true)
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { permission.get() }
        await { repo.calendar.value.catalogLoaded }

        val calendarsStarted = CountDownLatch(1)
        val releaseCalendars = CountDownLatch(1)
        val eventAttempted = CountDownLatch(1)
        source.eventsHandler = {
            eventAttempted.countDown()
            listOf(workEvent)
        }
        source.calendarsHandler = {
            calendarsStarted.countDown()
            check(releaseCalendars.await(10, TimeUnit.SECONDS))
            allCalendars
        }
        clock.now += 60_000
        repo.setCalendarSelected("work", true)
        assertTrue("清單查詢已開始", calendarsStarted.await(5, TimeUnit.SECONDS))
        repo.setCalendarSelected("work", false)
        await { repo.calendar.value.selectedCount == 0 }
        releaseCalendars.countDown()

        await { repo.calendar.value.lastSuccessAtMs == clock.now }
        assertFalse("放行舊清單後不得再啟動行程讀取", eventAttempted.await(1, TimeUnit.SECONDS))
        assertEquals("取消勾選後不得有任何行程請求", emptyList<Set<String>>(), source.eventRequests.toList())
        assertTrue(repo.calendarSnapshot()?.events.orEmpty().isEmpty())
    }

    @Test
    fun revokingDuringCalendarsQueryStopsBeforeAnyEventQuery() {
        val permission = AtomicBoolean(true)
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { permission.get() }
        await { repo.calendar.value.catalogLoaded }

        val calendarsStarted = CountDownLatch(1)
        val releaseCalendars = CountDownLatch(1)
        val eventAttempted = CountDownLatch(1)
        source.eventsHandler = {
            eventAttempted.countDown()
            listOf(workEvent)
        }
        source.calendarsHandler = {
            calendarsStarted.countDown()
            check(releaseCalendars.await(10, TimeUnit.SECONDS))
            allCalendars
        }
        repo.setCalendarSelected("work", true)
        assertTrue("清單查詢已開始", calendarsStarted.await(5, TimeUnit.SECONDS))
        permission.set(false)
        repo.refreshCalendarPermission()
        await { !repo.calendar.value.allowed }
        releaseCalendars.countDown()

        assertFalse("撤權後放行舊清單不得再啟動行程讀取", eventAttempted.await(1, TimeUnit.SECONDS))
        assertEquals("撤權後不得有任何行程請求", emptyList<Set<String>>(), source.eventRequests.toList())
        assertNull("撤權後不顯示舊行程", repo.calendarSnapshot())
    }

    @Test
    fun changingSelectionToAnotherBookDuringCalendarsQueryReadsOnlyNewSelection() {
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        await { repo.calendar.value.catalogLoaded }

        val calendarsStarted = CountDownLatch(1)
        val releaseCalendars = CountDownLatch(1)
        source.calendarsHandler = {
            calendarsStarted.countDown()
            check(releaseCalendars.await(10, TimeUnit.SECONDS))
            allCalendars
        }
        repo.setCalendarSelected("work", true)
        assertTrue("清單查詢已開始", calendarsStarted.await(5, TimeUnit.SECONDS))
        repo.setCalendarSelected("work", false)
        repo.setCalendarSelected("personal", true)
        await {
            !repo.calendar.value.calendars.first { it.id == "work" }.selected &&
                repo.calendar.value.calendars.first { it.id == "personal" }.selected
        }
        releaseCalendars.countDown()

        await { repo.calendarSnapshot()?.events?.map { it.calendarId } == listOf("personal") }
        assertEquals("舊工作請求不得啟動，只讀新的個人行事曆", listOf(setOf("personal")), source.eventRequests.toList())
        assertEquals("牙醫回診", repo.calendarSnapshot()?.events?.single()?.title)
    }

    @Test
    fun replacedDeviceAccountWithSameCalendarIdDoesNotInheritSelectionEvenAfterReopen() {
        val db = testDatabase()
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(Vault(db, clock, { taipei }), source) { true }
        await { repo.calendar.value.catalogLoaded }
        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.size == 1 }

        val otherAccount = listOf(work.copy(accountName = "other@example.invalid", displayName = "Other"))
        source.calendarsHandler = { otherAccount }
        source.eventRequests.clear()
        repo.refreshCalendar()
        await {
            repo.calendar.value.calendars.singleOrNull()?.accountName == "other@example.invalid" &&
                repo.calendar.value.selectedCount == 0
        }
        Thread.sleep(120)
        assertEquals("同 ID 但來源帳號換了不可繼承舊勾選", emptyList<Set<String>>(), source.eventRequests.toList())
        assertTrue(repo.calendar.value.calendars.none { it.selected })
        assertTrue(repo.calendarSnapshot()?.events.orEmpty().isEmpty())

        val reopenedSource = FakeSource(otherAccount, allEvents)
        val reopened = repository(Vault(db, clock, { taipei }), reopenedSource) { true }
        await { reopened.calendar.value.catalogLoaded }
        assertEquals("重開也不可繼承已被換掉的來源勾選", 0, reopened.calendar.value.selectedCount)
        assertTrue(reopened.calendar.value.calendars.none { it.selected })
        assertTrue("重開不可替新來源讀行程", reopenedSource.eventRequests.isEmpty())
        assertTrue(reopened.calendarSnapshot()?.events.orEmpty().isEmpty())
    }

    @Test
    fun sameSourceRenameKeepsSelectionWhileLegacyIdOnlySelectionMustReselect() {
        val source = FakeSource(allCalendars, allEvents)
        val repo = repository(Vault(testDatabase(), clock, { taipei }), source) { true }
        await { repo.calendar.value.catalogLoaded }
        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.size == 1 }

        val renamedSameSource = allCalendars.map { if (it.id == "work") it.copy(displayName = "工作（改名）") else it }
        source.calendarsHandler = { renamedSameSource }
        source.eventRequests.clear()
        repo.refreshCalendar()
        await { repo.calendar.value.calendars.first { it.id == "work" }.displayName == "工作（改名）" }
        await { repo.calendarSnapshot()?.events?.size == 1 }
        assertTrue("同帳號同 ID 改名仍是同來源，保留勾選", repo.calendar.value.calendars.first { it.id == "work" }.selected)
        assertEquals(listOf(setOf("work")), source.eventRequests.toList())

        // 舊版只存 ID 的清單無法證實來源，必須重新選，且不替它讀任何行程。
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        vault.putSetting(KEY_CALENDAR_SELECTION, """["work"]""")
        vault.putSetting(
            KEY_CALENDAR_CATALOG,
            """[{"id":"work","displayName":"工作","accountName":"tom@toptom.example","accountType":"","ownerAccount":null}]""",
        )
        vault.putSetting(
            KEY_CALENDAR_SNAPSHOT,
            """{"readAtMs":123,"events":[{"calendarId":"work","eventId":"ev_old","instanceStartMs":0,"title":"舊行程","startMs":1,"endMs":2,"allDay":false}]}""",
        )
        vault.putSetting(KEY_CALENDAR_STATUS, """{"state":"ok","lastSuccessAtMs":456,"catalogLoaded":true}""")
        val legacySource = FakeSource(allCalendars, allEvents)
        val legacyRepo = repository(Vault(db, clock, { taipei }), legacySource) { true }
        await { legacyRepo.calendar.value.catalogLoaded }
        assertEquals("無法證實同來源的舊勾選要重新選", 0, legacyRepo.calendar.value.selectedCount)
        assertTrue(legacyRepo.calendar.value.calendars.none { it.selected })
        assertTrue("不可替無法證實來源的舊勾選讀行程", legacySource.eventRequests.isEmpty())
        assertTrue(legacyRepo.calendarSnapshot()?.events.orEmpty().isEmpty())
    }

    @Test
    fun unidentifiableSourceRequiresReselectionOnReopenAndExplicitSelectionStillReads() {
        val db = testDatabase()
        val old = DeviceCalendar("7", "A", "", "", null)
        val firstSource = FakeSource(listOf(old), listOf(event("7", "1", "A-event")))
        val first = repository(Vault(db, clock, { taipei }), firstSource) { true }
        await { first.calendar.value.catalogLoaded }
        first.setCalendarSelected("7", true)
        await { first.calendarSnapshot()?.events?.singleOrNull()?.title == "A-event" }
        assertTrue(first.calendar.value.calendars.single().selected)

        clock.now += 60_000
        val nextSource = FakeSource(listOf(old.copy(displayName = "B")), listOf(event("7", "2", "B-event")))
        val next = repository(Vault(db, clock, { taipei }), nextSource) { true }
        await {
            next.calendar.value.catalogLoaded &&
                next.calendar.value.calendars.singleOrNull()?.displayName == "B" &&
                next.calendar.value.lastSuccessAtMs == clock.now
        }
        assertEquals("無法證實來源的舊勾選不可替替代來源讀行程", emptyList<Set<String>>(), nextSource.eventRequests.toList())
        assertEquals(0, next.calendar.value.selectedCount)
        assertTrue(next.calendar.value.calendars.none { it.selected })
        assertTrue(next.calendarSnapshot()?.events.orEmpty().isEmpty())

        // 當次明確手選仍可讀該本，但不能把無法證實來源的勾選或行程存成下次自動沿用。
        next.setCalendarSelected("7", true)
        await {
            next.calendar.value.calendars.single().selected &&
                next.calendarSnapshot()?.events?.singleOrNull()?.title == "B-event"
        }
        assertEquals(listOf(setOf("7")), nextSource.eventRequests.toList())
        val persisted = Vault(db, clock, { taipei })
        val persistedSelection = JSONArray(persisted.setting(KEY_CALENDAR_SELECTION).orEmpty())
        assertEquals("無法證實來源的當次手選不可持久化", 0, persistedSelection.length())
        val persistedEvents = JSONObject(persisted.setting(KEY_CALENDAR_SNAPSHOT).orEmpty()).getJSONArray("events")
        assertEquals("無法證實來源的行程不可寫進快照", 0, persistedEvents.length())

        clock.now += 60_000
        val thirdSource = FakeSource(listOf(DeviceCalendar("7", "C", "", "", null)), listOf(event("7", "3", "C-event")))
        val third = repository(Vault(db, clock, { taipei }), thirdSource) { true }
        await {
            third.calendar.value.catalogLoaded &&
                third.calendar.value.calendars.singleOrNull()?.displayName == "C" &&
                third.calendar.value.lastSuccessAtMs == clock.now
        }
        assertEquals(emptyList<Set<String>>(), thirdSource.eventRequests.toList())
        assertEquals(0, third.calendar.value.selectedCount)
        assertTrue(third.calendarSnapshot()?.events.orEmpty().isEmpty())
    }

    @Test
    fun storedUnidentifiableSelectionIsRejectedOnRestoreWhileVerifiableSelectionSurvives() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        vault.putSetting(
            KEY_CALENDAR_SELECTION,
            """[{"id":"7","accountName":"","accountType":"","ownerAccount":null},""" +
                """{"id":"work","accountName":"tom@toptom.example","accountType":"","ownerAccount":null}]""",
        )
        vault.putSetting(
            KEY_CALENDAR_CATALOG,
            """[{"id":"7","displayName":"A","accountName":"","accountType":"","ownerAccount":null},""" +
                """{"id":"work","displayName":"工作","accountName":"tom@toptom.example","accountType":"","ownerAccount":null}]""",
        )
        vault.putSetting(
            KEY_CALENDAR_SNAPSHOT,
            """{"readAtMs":123,"events":[""" +
                """{"calendarId":"7","eventId":"ev_old","instanceStartMs":0,"title":"舊行程","startMs":1,"endMs":2,"allDay":false},""" +
                """{"calendarId":"work","eventId":"ev_work","instanceStartMs":0,"title":"晴禾選品・五店擴點討論","startMs":1,"endMs":2,"allDay":false}""" +
                """]}""",
        )
        vault.putSetting(KEY_CALENDAR_STATUS, """{"state":"ok","lastSuccessAtMs":456,"catalogLoaded":true}""")

        clock.now += 60_000
        val source = FakeSource(listOf(DeviceCalendar("7", "B", "", "", null), work), allEvents)
        val repo = repository(Vault(db, clock, { taipei }), source) { true }
        await {
            repo.calendar.value.catalogLoaded &&
                repo.calendar.value.lastSuccessAtMs == clock.now
        }
        assertEquals("舊檔裡空身分的勾選不可還原或替替代來源查詢", listOf(setOf("work")), source.eventRequests.toList())
        assertEquals(1, repo.calendar.value.selectedCount)
        assertTrue(repo.calendar.value.calendars.first { it.id == "work" }.selected)
        assertFalse(repo.calendar.value.calendars.first { it.id == "7" }.selected)
        assertEquals(listOf("晴禾選品・五店擴點討論"), repo.calendarSnapshot()?.events?.map { it.title })
    }

    @Test
    fun unidentifiableExplicitSelectionKeepsVerifiableCalendarButStopsWhenEntryChanges() {
        val db = testDatabase()
        val unknown = DeviceCalendar("7", "A", "", "", null)
        val source = FakeSource(
            listOf(work, unknown),
            listOf(workEvent, event("7", "ev_a", "A-event")),
        )
        val repo = repository(Vault(db, clock, { taipei }), source) { true }
        await { repo.calendar.value.catalogLoaded }
        repo.setCalendarSelected("work", true)
        await {
            repo.calendar.value.calendars.first { it.id == "work" }.selected &&
                repo.calendarSnapshot()?.events?.map { it.calendarId } == listOf("work")
        }
        repo.setCalendarSelected("7", true)
        await {
            repo.calendar.value.calendars.first { it.id == "7" }.selected &&
                repo.calendarSnapshot()?.events?.map { it.title }?.toSet() ==
                setOf("晴禾選品・五店擴點討論", "A-event")
        }
        assertEquals(setOf("work", "7"), source.eventRequests.last())

        val persisted = Vault(db, clock, { taipei })
        val storedSelection = JSONArray(persisted.setting(KEY_CALENDAR_SELECTION).orEmpty())
        assertEquals(
            "可識別日曆的勾選仍保存，無法證實來源的當次手選不保存",
            listOf("work"),
            (0 until storedSelection.length()).map { storedSelection.getJSONObject(it).getString("id") },
        )
        val storedEvents = JSONObject(persisted.setting(KEY_CALENDAR_SNAPSHOT).orEmpty()).getJSONArray("events")
        assertEquals(
            "可識別日曆的行程仍保存，無法證實來源的行程不保存",
            listOf("ev_work"),
            (0 until storedEvents.length()).map { storedEvents.getJSONObject(it).getString("eventId") },
        )

        val rotated = listOf(work.copy(displayName = "工作（改名）"), unknown.copy(displayName = "B"))
        val rotatedEvents = listOf(workEvent, event("7", "ev_b", "B-event"))
        source.calendarsHandler = { rotated }
        source.eventsHandler = { ids -> rotatedEvents.filter { it.calendarId in ids } }
        source.eventRequests.clear()
        clock.now += 60_000
        repo.refreshCalendar()
        await {
            repo.calendar.value.calendars.firstOrNull { it.id == "7" }?.displayName == "B" &&
                repo.calendar.value.calendars.first { it.id == "work" }.displayName == "工作（改名）" &&
                repo.calendar.value.lastSuccessAtMs == clock.now
        }
        assertEquals("清單項目變了只讀仍可識別的工作日曆", listOf(setOf("work")), source.eventRequests.toList())
        assertEquals(1, repo.calendar.value.selectedCount)
        assertTrue(repo.calendar.value.calendars.first { it.id == "work" }.selected)
        assertFalse(repo.calendar.value.calendars.first { it.id == "7" }.selected)
        assertEquals(listOf("晴禾選品・五店擴點討論"), repo.calendarSnapshot()?.events?.map { it.title })

        clock.now += 60_000
        val reopenedSource = FakeSource(rotated, rotatedEvents)
        val reopened = repository(Vault(db, clock, { taipei }), reopenedSource) { true }
        await {
            reopened.calendar.value.catalogLoaded &&
                reopened.calendar.value.lastSuccessAtMs == clock.now
        }
        assertEquals("重開只還原可識別且仍有效的日曆", listOf(setOf("work")), reopenedSource.eventRequests.toList())
        assertEquals(1, reopened.calendar.value.selectedCount)
        assertTrue(reopened.calendar.value.calendars.first { it.id == "work" }.selected)
        assertFalse(reopened.calendar.value.calendars.first { it.id == "7" }.selected)
        assertEquals(listOf("晴禾選品・五店擴點討論"), reopened.calendarSnapshot()?.events?.map { it.title })
    }

    @Test
    fun verifiableSourceIdentityRequiresAccountOrOwnerAndRestoresOnlyVerifiedCalendars() {
        val blankAccount = DeviceCalendar("blank", "空白帳號", "   ", "com.google", null)
        val typeOnly = DeviceCalendar("type_only", "只有類型", "", "com.google", null)
        val ownerCal = DeviceCalendar("owner", "擁有者", "", "", "owner@toptom.example")
        val calendars = listOf(blankAccount, typeOnly, ownerCal, work)
        val events = listOf(
            event("blank", "ev_blank", "blank-event"),
            event("type_only", "ev_type", "type-event"),
            event("owner", "ev_owner", "owner-event"),
            workEvent,
        )
        val db = testDatabase()
        val firstSource = FakeSource(calendars, events)
        val first = repository(Vault(db, clock, { taipei }), firstSource) { true }
        await { first.calendar.value.catalogLoaded }
        listOf("blank", "type_only", "owner", "work").forEach { first.setCalendarSelected(it, true) }
        await {
            first.calendarSnapshot()?.events?.map { it.calendarId }?.toSet() ==
                setOf("blank", "type_only", "owner", "work")
        }
        assertEquals(setOf("blank", "type_only", "owner", "work"), firstSource.eventRequests.last())

        clock.now += 60_000
        val reopenedSource = FakeSource(calendars, events)
        val reopened = repository(Vault(db, clock, { taipei }), reopenedSource) { true }
        await {
            reopened.calendar.value.catalogLoaded &&
                reopened.calendar.value.lastSuccessAtMs == clock.now
        }
        assertEquals(
            "重開只沿用有非空白帳號或 owner 的可識別來源",
            listOf(setOf("owner", "work")),
            reopenedSource.eventRequests.toList(),
        )
        assertEquals(2, reopened.calendar.value.selectedCount)
        assertEquals(
            mapOf("blank" to false, "type_only" to false, "owner" to true, "work" to true),
            reopened.calendar.value.calendars.associate { it.id to it.selected },
        )
        assertEquals(
            setOf("owner-event", "晴禾選品・五店擴點討論"),
            reopened.calendarSnapshot()?.events?.map { it.title }?.toSet(),
        )
    }

    @Test
    fun corruptStoredRowsAreDroppedWithoutLosingTheRestAndOnlySelectedBooksAreExposed() {
        val db = testDatabase()
        val vault = Vault(db, clock, { taipei })
        vault.putSetting(
            KEY_CALENDAR_SELECTION,
            """[{"id":"work","accountName":"tom@toptom.example","accountType":"","ownerAccount":null}]""",
        )
        vault.putSetting(
            KEY_CALENDAR_CATALOG,
            """[{"id":"work","displayName":"工作","accountName":"tom@toptom.example"},{"displayName":"缺識別"},{"id":"personal","accountName":"tom@personal.example"}]""",
        )
        vault.putSetting(
            KEY_CALENDAR_SNAPSHOT,
            """{"readAtMs":123,"events":[""" +
                """{"calendarId":"work","eventId":"ev_good","instanceStartMs":0,"title":"好行程","startMs":1,"endMs":2,"allDay":false},""" +
                """{"calendarId":"work","title":"缺必要欄位"},""" +
                """{"calendarId":"personal","eventId":"ev_other","instanceStartMs":0,"title":"沒勾選的本","startMs":1,"endMs":2,"allDay":false}""" +
                """]}""",
        )
        vault.putSetting(KEY_CALENDAR_STATUS, """{"state":"ok","lastSuccessAtMs":456,"catalogLoaded":true}""")

        val failing = FakeSource(allCalendars, allEvents)
        failing.calendarsHandler = { throw IOException("provider down") }
        val repo = repository(vault, failing) { true }
        await { repo.calendar.value.readFailed }

        assertEquals(listOf("work", "personal"), repo.calendar.value.calendars.map { it.id })
        assertEquals(mapOf("work" to true, "personal" to false), repo.calendar.value.calendars.associate { it.id to it.selected })
        assertEquals("壞列略過、只留已勾選那本的好行程", listOf("好行程"), repo.calendarSnapshot()?.events?.map { it.title })
        assertEquals(456L, repo.calendar.value.lastSuccessAtMs)
        assertEquals(456L, repo.calendarSnapshot()?.lastSuccessAtMs)
    }

    @Test
    fun twoAccountsKeepSeparateCalendarSnapshots() {
        val dbA = testDatabase()
        val dbB = testDatabase()
        val sourceA = FakeSource(allCalendars, allEvents)
        val sourceB = FakeSource(allCalendars, allEvents)
        val repoA = repository(Vault(dbA, clock, { taipei }), sourceA, workspaceId = "ws_a") { true }
        val repoB = repository(Vault(dbB, clock, { taipei }), sourceB, workspaceId = "ws_b") { true }
        await { repoA.calendar.value.catalogLoaded && repoB.calendar.value.catalogLoaded }

        repoA.setCalendarSelected("work", true)
        repoB.setCalendarSelected("personal", true)
        await { repoA.calendarSnapshot()?.events?.map { it.title } == listOf("晴禾選品・五店擴點討論") }
        await { repoB.calendarSnapshot()?.events?.map { it.title } == listOf("牙醫回診") }

        assertEquals(listOf("work"), repoA.calendar.value.calendars.filter { it.selected }.map { it.id })
        assertEquals(listOf("personal"), repoB.calendar.value.calendars.filter { it.selected }.map { it.id })
        assertEquals(listOf("晴禾選品・五店擴點討論"), repoA.calendarSnapshot()?.events?.map { it.title })
        assertEquals(listOf("牙醫回診"), repoB.calendarSnapshot()?.events?.map { it.title })
    }

    private fun event(calendarId: String, eventId: String, title: String): CalendarEvent {
        val start = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        return CalendarEvent(
            calendarId = calendarId,
            eventId = eventId,
            instanceStartMs = 0,
            title = title,
            startMs = start,
            endMs = start + 3_600_000,
            allDay = false,
        )
    }

    private class FakeSource(
        val calendars: List<DeviceCalendar>,
        val events: List<CalendarEvent>,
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
        permission: () -> Boolean,
    ): MissyRepository {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        repositoryScopes += scope
        val dir = tempDir()
        cleanup += { dir.deleteRecursively() }
        val api = FakeCloudApi()
        val session = FakeSession(workspaceId)
        val auth = AuthRepository(api, session, { _, _ -> "id-token" }, "client-id")
        val editor = DraftEditor(vault, api, clock, schedule = {})
        return MissyRepository(
            vault = vault,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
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
            zone = { taipei },
            calendarSource = source,
            calendarPermission = permission,
        )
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
