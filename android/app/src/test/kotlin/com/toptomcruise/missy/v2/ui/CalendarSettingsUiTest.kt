package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.CalendarSource
import com.toptomcruise.missy.v2.data.calendar.DeviceCalendar
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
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
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 票 #185 設定畫面 Compose 驗收：真的 MissyRepository／T1Presenter／T1App，只把
 * 手機行事曆來源與系統權限換成合成替身，不碰真實行程與手機。C10 設定列、C11 未允許、
 * C12 已允許勾選、C13 讀取失敗、撤銷與換帳號都在這裡走真的路。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class CalendarSettingsUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:40:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val permission = AtomicBoolean(false)
    private val source = FakeSource()
    private var permissionRequests = 0

    private lateinit var vault: Vault
    private lateinit var auth: AuthRepository
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        vault = Vault(testDatabase(), clock, { taipei })
        val built = newRepo(vault, source, { permission.get() }, "ws_a")
        repository = built.first
        auth = built.second
        presenter = T1Presenter(repository, auth, context, scope, clock)
        presenter.requestCalendarPermission = {
            permissionRequests++
            permission.set(true)
            presenter.finishCalendarPermission(true)
        }
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun settingsShowsNotAllowedRowAndOpensNotAllowedPageWithAuthorizeEntryNoEmptyList() {
        show()
        openSettings()
        assertTrue("設定頁要有行事曆分組", textExists("行事曆"))
        assertTrue("設定列要寫讀取的行事曆", textExists("讀取的行事曆"))
        assertTrue("未授權的設定列要寫未允許", textExists("未允許"))
        assertEquals("未授權不讀 provider", 0, source.calendarCalls.get())

        clickTag("settings-calendar")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.NOT_ALLOWED }
        compose.waitForIdle()
        assertTrue(textExists("未允許"))
        assertTrue(textExists("只讀不寫，也不連到 Google 行事曆"))
        assertTrue("要有允許讀取入口", countTag("calendar-allow") == 1)
        assertEquals("未允許不顯示空的行事曆清單", 0, countCalendarRows())
        assertEquals(0, permissionRequests)
        assertEquals(0, source.calendarCalls.get())
    }

    @Test
    fun allowRequestsPermissionListsPhoneCalendarsAndOnlyCheckedBooksAreReadAndKept() {
        show()
        openSettings()
        clickTag("settings-calendar")
        clickTag("calendar-allow")
        awaitPresenter {
            presenter.ui.value.calendarPage == CalendarPage.SELECTION &&
                repository.calendar.value.catalogLoaded &&
                presenter.ui.value.calendar.calendars.isNotEmpty()
        }
        compose.waitForIdle()

        assertEquals("按允許讀取才向系統要權限", 1, permissionRequests)
        assertTrue(textExists("手機上的行事曆"))
        assertTrue(textExists("只讀這支手機上已同步的行事曆，不會寫回"))
        assertEquals(4, countCalendarRows())
        assertTrue(textExists("工作"))
        assertTrue(textExists("個人"))
        assertTrue(textExists("tom@personal.example"))
        assertTrue("預設不替使用者勾選", textExists("已選 0 個"))
        compose.onNodeWithTag("calendar-row:work").assertIsOff()
        assertTrue("沒有勾選就不讀行程", source.eventRequests.isEmpty())

        clickTag("calendar-row:work")
        awaitRepository { repository.calendarSnapshot()?.events?.map { it.title } == listOf("晴禾選品・五店擴點討論") }
        compose.waitForIdle()
        compose.onNodeWithTag("calendar-row:work").assertIsOn()
        assertTrue(textExists("已選 1 個"))
        assertEquals("只讀已勾選的工作行事曆", setOf("work"), source.eventRequests.last())

        clickTag("calendar-row:personal")
        awaitRepository { repository.calendarSnapshot()?.events?.map { it.calendarId }?.toSet() == setOf("work", "personal") }
        compose.waitForIdle()
        assertTrue(textExists("已選 2 個"))
        assertEquals(setOf("work", "personal"), source.eventRequests.last())

        clickTag("calendar-row:work")
        awaitRepository {
            repository.calendarSnapshot()?.events?.map { it.calendarId } == listOf("personal") &&
                source.eventRequests.last() == setOf("personal")
        }
        compose.waitForIdle()
        compose.onNodeWithTag("calendar-row:work").assertIsOff()
        compose.onNodeWithTag("calendar-row:personal").assertIsOn()
        assertTrue(textExists("已選 1 個"))
        assertEquals("取消勾選後不再出現該本，其他保留", listOf("牙醫回診"), repository.calendarSnapshot()?.events?.map { it.title })

        clickTag("calendar-done")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.NONE && presenter.ui.value.screen == T1Screen.Settings }
        compose.waitForIdle()
        assertTrue("回到設定總覽顯示已選數量", textExists("已選 1 個") || textExists("1 個"))
        assertEquals(1, presenter.ui.value.calendar.selectedCount)

        // 重新進入仍記得剛才手動選的那本（個人）。
        clickTag("settings-calendar")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.SELECTION && repository.calendar.value.catalogLoaded }
        compose.waitForIdle()
        compose.onNodeWithTag("calendar-row:personal").assertIsOn()
        compose.onNodeWithTag("calendar-row:work").assertIsOff()
        assertTrue(textExists("已選 1 個"))

        // 主動全部取消：記住 0 個；完成後設定列顯示 0 個（不是未允許），再進入仍全部未勾。
        clickTag("calendar-row:personal")
        awaitRepository {
            repository.calendar.value.selectedCount == 0 &&
                repository.calendarSnapshot()?.events.orEmpty().isEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithTag("calendar-row:personal").assertIsOff()
        assertTrue(textExists("已選 0 個"))
        clickTag("calendar-done")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.NONE && presenter.ui.value.screen == T1Screen.Settings }
        compose.waitForIdle()
        assertTrue("全部取消後設定列顯示 0 個", textExists("0 個"))
        assertFalse("0 個不可寫成未允許", textExists("未允許"))
        clickTag("settings-calendar")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.SELECTION && repository.calendar.value.catalogLoaded }
        compose.waitForIdle()
        assertEquals(4, countCalendarRows())
        compose.onNodeWithTag("calendar-row:personal").assertIsOff()
        compose.onNodeWithTag("calendar-row:work").assertIsOff()
        assertTrue(textExists("已選 0 個"))
    }

    @Test
    fun readFailureShowsFailureWithLastSuccessfulListAndRetryRecovers() {
        show()
        openSettings()
        clickTag("settings-calendar")
        clickTag("calendar-allow")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.SELECTION && repository.calendar.value.catalogLoaded }
        clickTag("calendar-row:work")
        awaitRepository { repository.calendarSnapshot()?.events?.isNotEmpty() == true }
        compose.waitForIdle()

        source.calendarsHandler = { throw IOException("provider down") }
        presenter.retryCalendar()
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.READ_FAILED && presenter.ui.value.calendar.readFailed }
        compose.waitForIdle()
        assertTrue("失敗要明示", textExists("讀取失敗"))
        assertTrue(textExists("這次沒有讀成功"))
        assertTrue(textExists("上次成功"))
        assertTrue(textExists("上次讀到的行事曆"))
        assertEquals("失敗保留上次成功資料", listOf("晴禾選品・五店擴點討論"), repository.calendarSnapshot()?.events?.map { it.title })
        compose.onNodeWithTag("calendar-row:work").assertIsOn()

        source.calendarsHandler = { source.calendars }
        clickTag("calendar-retry")
        awaitPresenter {
            presenter.ui.value.calendarPage == CalendarPage.SELECTION &&
                !repository.calendar.value.readFailed &&
                repository.calendar.value.catalogLoaded
        }
        compose.waitForIdle()
        assertTrue(textExists("手機上的行事曆"))
        assertEquals("重試成功才恢復成功狀態", listOf("晴禾選品・五店擴點討論"), repository.calendarSnapshot()?.events?.map { it.title })
    }

    @Test
    fun revokingPermissionStopsReadingHidesOldEventsAndReturnsToNotAllowed() {
        show()
        openSettings()
        clickTag("settings-calendar")
        clickTag("calendar-allow")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.SELECTION && repository.calendar.value.catalogLoaded }
        clickTag("calendar-row:work")
        awaitRepository { repository.calendarSnapshot()?.events?.isNotEmpty() == true }
        compose.waitForIdle()
        val reads = source.calendarCalls.get()
        val eventReads = source.eventRequests.size

        permission.set(false)
        presenter.refreshCalendarPermission()
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.NOT_ALLOWED && !presenter.ui.value.calendar.allowed }
        compose.waitForIdle()
        assertTrue(textExists("未允許"))
        assertEquals(1, countTag("calendar-allow"))
        assertEquals("撤銷後不顯示舊清單", 0, countCalendarRows())
        assertNull("撤銷後不顯示舊行程", repository.calendarSnapshot())
        assertEquals("撤銷後不再讀", reads, source.calendarCalls.get())
        assertEquals("撤銷後不再讀行程", eventReads, source.eventRequests.size)

        presenter.closeCalendarSettings()
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.NONE }
        compose.waitForIdle()
        assertTrue("設定列回到未允許", textExists("未允許"))
        assertTrue(textExists("讀取的行事曆"))
    }

    @Test
    fun oldAccountInFlightReadCannotOverwriteNewAccountSelectionOrSnapshot() {
        show()
        openSettings()
        clickTag("settings-calendar")
        clickTag("calendar-allow")
        awaitPresenter { presenter.ui.value.calendarPage == CalendarPage.SELECTION && repository.calendar.value.catalogLoaded }
        compose.waitForIdle()

        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        source.eventsHandler = { ids ->
            if ("work" in ids) {
                started.countDown()
                assertTrue(release.await(5, TimeUnit.SECONDS))
                listOf(workEvent)
            } else {
                ids.flatMap { source.events[it].orEmpty() }
            }
        }
        clickTag("calendar-row:work")
        assertTrue("舊帳號的讀取已開始", started.await(5, TimeUnit.SECONDS))
        awaitPresenter { presenter.ui.value.calendar.calendars.firstOrNull { it.id == "work" }?.selected == true }

        val vaultB = Vault(testDatabase(), clock, { taipei })
        val sourceB = FakeSource()
        val (repoB, _) = newRepo(vaultB, sourceB, { true }, "ws_b")
        awaitRepository { repoB.calendar.value.catalogLoaded }
        presenter.bind(repoB)
        awaitPresenter { presenter.boundWorkspace.value == "ws_b" && presenter.ui.value.calendar.catalogLoaded }
        repoB.setCalendarSelected("personal", true)
        awaitRepository { repoB.calendarSnapshot()?.events?.map { it.calendarId } == listOf("personal") }

        release.countDown()
        awaitRepository { repository.calendarSnapshot()?.events?.map { it.calendarId } == listOf("work") }
        Thread.sleep(120)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()

        val shown = presenter.ui.value.calendar
        assertEquals("換帳號後畫面只顯示乙的勾選", 1, shown.selectedCount)
        assertEquals(
            mapOf("work" to false, "personal" to true, "family" to false, "holiday" to false),
            shown.calendars.associate { it.id to it.selected },
        )
        assertEquals("乙的快照不被甲晚到的結果蓋掉", listOf("personal"), repoB.calendarSnapshot()?.events?.map { it.calendarId })
        assertEquals("甲晚到的結果只留在甲自己的金庫", listOf("work"), repository.calendarSnapshot()?.events?.map { it.calendarId })
    }

    private fun show() {
        compose.setContent { MissyTheme { T1App(presenter, onOpenSettings = { presenter.openSettings() }) } }
        compose.waitForIdle()
    }

    private fun openSettings() {
        presenter.openSettings()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Settings }
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-calendar"), 10_000)
        compose.waitForIdle()
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun awaitRepository(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("逾時未滿足條件", predicate())
    }

    private fun textExists(text: String): Boolean =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun countText(text: String): Int =
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().size

    private fun countTag(tag: String): Int =
        compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().size

    private fun countCalendarRows(): Int =
        compose.onAllNodes(
            SemanticsMatcher("行事曆勾選列") { node ->
                node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("calendar-row:") == true
            },
        ).fetchSemanticsNodes().size

    private fun clickTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
        runCatching { compose.onNodeWithTag(tag).performScrollTo() }
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun hasText(text: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $text") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(text)
            }
        }

    private fun newRepo(
        vault: Vault,
        source: CalendarSource,
        permission: () -> Boolean,
        workspaceId: String,
    ): Pair<MissyRepository, AuthRepository> {
        val dir = TestDatabaseDirs.newDir("calendar-ui-")
        cleanup += { dir.deleteRecursively() }
        val api = FakeCloudApi()
        val session = FakeSession(workspaceId)
        val authRepo = AuthRepository(api, session, { _, _ -> "id-token" }, "client-id")
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val repo = MissyRepository(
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
            auth = authRepo,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            calendarSource = source,
            calendarPermission = permission,
        )
        return repo to authRepo
    }

    private inner class FakeSource : CalendarSource {
        val calendars = listOf(
            DeviceCalendar("work", "工作", "tom@toptom.example"),
            DeviceCalendar("personal", "個人", "tom@personal.example"),
            DeviceCalendar("family", "家庭", "shared@family.example"),
            DeviceCalendar("holiday", "假日", "tom@toptom.example"),
        )
        val events: Map<String, List<CalendarEvent>> = mapOf(
            "work" to listOf(event("work", "ev_work", "晴禾選品・五店擴點討論")),
            "personal" to listOf(event("personal", "ev_personal", "牙醫回診")),
            "family" to listOf(event("family", "ev_family", "家庭晚餐")),
            "holiday" to listOf(event("holiday", "ev_holiday", "國定假日")),
        )
        val calendarCalls = AtomicInteger()
        val eventRequests = CopyOnWriteArrayList<Set<String>>()
        @Volatile var calendarsHandler: () -> List<DeviceCalendar> = { calendars }
        @Volatile var eventsHandler: (Set<String>) -> List<CalendarEvent> = { ids -> ids.flatMap { events[it].orEmpty() } }

        override fun calendars(): List<DeviceCalendar> {
            calendarCalls.incrementAndGet()
            return calendarsHandler()
        }

        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> {
            eventRequests += calendarIds.toSet()
            return eventsHandler(calendarIds)
        }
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

    private val workEvent: CalendarEvent = event("work", "ev_work", "晴禾選品・五店擴點討論")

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
