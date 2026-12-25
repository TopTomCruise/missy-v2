package com.toptomcruise.missy.v2.data.armed

import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.DraftState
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
import com.toptomcruise.missy.v2.data.platform.DeviceSurfaces
import com.toptomcruise.missy.v2.data.platform.DraftNotifier
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.data.platform.SurfaceOwnership
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.recording.RecordingService
import com.toptomcruise.missy.v2.data.recording.RecordingStart
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/** 票 #257：真的 Vault、真的 MissyRepository、真的行事曆協調器；只換合成行事曆、時鐘與系統權限。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ArmedRepositoryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli()) // 台北 13:35
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val source = FakeSource()
    private var api = FakeCloudApi()
    private lateinit var vault: Vault
    private lateinit var repository: MissyRepository

    private val title = "晴禾選品・五店擴點討論"
    private val event = CalendarEvent(
        calendarId = "work",
        eventId = "ev1",
        instanceStartMs = 0,
        title = title,
        startMs = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli(),
        endMs = Instant.parse("2026-12-18T07:00:00Z").toEpochMilli(),
        allDay = false,
    )

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        RecorderState.standby = false
        RecorderState.standbyWorkspaceId = null
        ShadowLog.clear()
        shadowOf(context).grantPermissions(
            android.Manifest.permission.RECORD_AUDIO,
            android.Manifest.permission.POST_NOTIFICATIONS,
        )
        source.events = listOf(event)
        vault = Vault(testDatabase(), clock, { taipei })
        repository = newRepo(vault, source)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        await { repository.calendarSnapshot()?.events?.singleOrNull()?.title == title }
    }

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
        RecorderState.standby = false
        RecorderState.standbyWorkspaceId = null
    }

    @Test
    fun `啟用勾選到點重讀開錄草稿認得這一場，重複鬧鐘只開一次`() = runBlocking {
        assertTrue("首頁未啟用且有未開始行程時要提示", repository.home().first().armedPrompt)
        assertTrue("預設關，全部齊了才啟用", repository.enableArmed())
        assertTrue("可見 Activity 啟動待命前景服務", drainServices().any { it.action == RecordingService.ACTION_ARM })

        val page = repository.armedPage()
        assertTrue(page.enabled)
        assertEquals(listOf(title), page.attention.map { it.title })
        assertEquals("14:00–15:00 · 工作", page.attention.single().meta.replace('\u00A0', ' '))

        assertEquals(title, repository.toggleArmedEvent("work|ev1|0", true))
        assertEquals(listOf(title), repository.armedPage().willRecord.map { it.title })
        val alarms = shadowOf(context.getSystemService(AlarmManager::class.java)).scheduledAlarms
        assertTrue(alarms.any { it.triggerAtTime == Instant.parse("2026-12-18T06:00:00Z").toEpochMilli() })

        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        repository.onArmedAlarm(clock.now)

        val started = drainServices().single { it.action == RecordingService.ACTION_START }
        assertEquals("work|ev1|0", started.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertEquals(Instant.parse("2026-12-18T07:10:00Z").toEpochMilli(), started.getLongExtra(RecordingService.EXTRA_AUTO_STOP_AT_MS, 0))
        assertTrue(started.getBooleanExtra(RecordingService.EXTRA_ARMED_AUTO, false))

        val recId = started.getStringExtra(RecordingService.EXTRA_RECORDING_ID).orEmpty()
        val authorized = RecordingStart.beginAuthorized(
            accountWorkspaceId = "ws_a",
            accountVault = vault,
            startWorkspaceId = "ws_a",
            recordingId = recId,
            deviceId = "dev_test",
            meetingId = started.getStringExtra(RecordingService.EXTRA_MEETING_ID).orEmpty(),
            brandId = "",
            consentVersion = 0,
            nowMs = clock.now,
        )
        assertTrue(authorized != null)
        assertEquals(title, vault.meetingLabel(recId)?.title)
        assertEquals(event.startMs, vault.meetingLabel(recId)?.start_ms)
        assertEquals(event.endMs, vault.meetingLabel(recId)?.end_ms)

        // 草稿從同一份 meeting_label 認得這一場。
        vault.saveDraft(
            draft {
                workspaceId = "ws_a"
                draftId = "draft_1"
                recordingId = recId
                revision = 1
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "想先試兩家門市。" }
            },
        )
        assertEquals(title, repository.draft("draft_1").first()?.meetingTitle)

        // 鬧鐘重送：同一場只開一次。
        drainServices()
        repository.onArmedAlarm(clock.now)
        assertTrue(drainServices().none { it.action == RecordingService.ACTION_START })
    }

    @Test
    fun `晚於開始 2 分鐘才觸發不錄並發未錄通知`() = runBlocking {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        drainServices()
        clock.now = Instant.parse("2026-12-18T06:02:00Z").toEpochMilli()

        repository.onArmedAlarm(clock.now)

        assertTrue(drainServices().none { it.action == RecordingService.ACTION_START })
        val notification = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("這次沒有錄音", notification.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertTrue(notification.extras.getString(android.app.Notification.EXTRA_TEXT).orEmpty().replace('\u00A0', ' ').contains("超過開始 2 分鐘"))
        assertTrue("晚到只跳過這一場，不關待錄", repository.armedActiveForService(clock.now))
    }

    @Test
    fun `重讀失敗不用舊資料開麥並發未錄通知`() = runBlocking {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        source.failure = IOException("provider down")
        drainServices()
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()

        repository.onArmedAlarm(clock.now)

        assertTrue(drainServices().none { it.action == RecordingService.ACTION_START })
        val notification = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("這次沒有錄音", notification.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertTrue(notification.extras.getString(android.app.Notification.EXTRA_TEXT).orEmpty().contains("行事曆沒有重新讀到"))
        assertTrue(repository.armedActiveForService(clock.now))
    }

    @Test
    fun `App 被殺後重開先成功重讀才恢復排程，已開始的不補錄`() = runBlocking {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        // 模擬新程序的新 Repository，同一個帳號 Vault。
        val restarted = newRepo(vault, source)
        awaitCalendarReady(restarted)
        source.failure = IOException("down")
        val alarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
        restarted.restoreArmed(clock.now, startStandby = true)
        assertTrue(alarmManager.scheduledAlarms.none { it.triggerAtTime == event.startMs })

        source.failure = null
        restarted.restoreArmed(clock.now, startStandby = true)
        assertTrue(alarmManager.scheduledAlarms.any { it.triggerAtTime == event.startMs })
        assertTrue("重開只恢復排程，不直接開麥", drainServices().none { it.action == RecordingService.ACTION_START })

        // 已經開始的場次不補錄：14:05 重開只剩午夜。
        clock.now = Instant.parse("2026-12-18T06:05:00Z").toEpochMilli()
        val late = newRepo(vault, source)
        awaitCalendarReady(late)
        late.restoreArmed(clock.now, startStandby = true)
        assertTrue(drainServices().none { it.action == RecordingService.ACTION_START })
        assertTrue(alarmManager.scheduledAlarms.none { it.triggerAtTime == event.startMs })
    }

    @Test
    fun `未接行程判斷端點時不呼叫上傳修改草稿等其他雲端，日誌不記標題`() = runBlocking {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        repository.onArmedAlarm(clock.now)

        assertTrue(api.uploads.isEmpty())
        assertTrue(api.sentMutations.isEmpty())
        assertTrue(api.draftCalls.isEmpty())
        assertTrue(api.receivedIds.isEmpty())
        assertTrue(ShadowLog.getLogs().none { it.msg?.contains(title) == true })
    }

    @Test
    fun `服務被系統拒絕開麥時發未錄通知並關閉待錄`() = runBlocking {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        repository.onArmedAlarm(clock.now)
        drainServices()
        repository.onArmedServiceStartFailed()

        val n = shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals("這次沒有錄音", n.extras.getString(android.app.Notification.EXTRA_TITLE))
        assertTrue(n.extras.getString(android.app.Notification.EXTRA_TEXT).orEmpty().contains("不允許背景開麥克風"))
        assertFalse(repository.armedActiveForService(clock.now))
    }

    @Test
    fun `換帳號或登出時待錄清除選擇留在原本的 Vault`() {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        assertTrue(repository.armedActiveForService(clock.now))

        repository.disarmArmedForAccountChange()

        assertFalse(repository.armedActiveForService(clock.now))
        assertNull(vault.setting(ArmedStore.KEY_UNTIL))
        val other = Vault(testDatabase(), clock, { taipei })
        val otherRepo = newRepo(other, source)
        awaitCalendarReady(otherRepo)
        assertTrue(otherRepo.armedPage(clock.now).willRecord.isEmpty())
        assertFalse(otherRepo.armedActiveForService(clock.now))
        // 甲的選擇還在甲的 Vault，登回來仍保留；乙看不到。
        assertTrue(vault.setting(ArmedStore.KEY_CHOICES).orEmpty().contains("work|ev1|0"))
        assertNull(other.setting(ArmedStore.KEY_CHOICES))
    }

    @Test
    fun `行事曆刷新改時間或刪除就重排待錄鬧鐘`() = runBlocking {
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        val alarmManager = shadowOf(context.getSystemService(AlarmManager::class.java))
        assertTrue(alarmManager.scheduledAlarms.any { it.triggerAtTime == event.startMs })

        val earlier = Instant.parse("2026-12-18T05:50:00Z").toEpochMilli()
        source.events = listOf(event.copy(startMs = earlier, endMs = earlier + 3_600_000))
        repository.refreshCalendar()
        await { alarmManager.scheduledAlarms.any { it.triggerAtTime == earlier } }
        assertTrue(alarmManager.scheduledAlarms.none { it.triggerAtTime == event.startMs })

        source.events = emptyList()
        repository.refreshCalendar()
        await { alarmManager.scheduledAlarms.none { it.triggerAtTime == earlier } }
        assertTrue(alarmManager.scheduledAlarms.any { it.triggerAtTime == Instant.parse("2026-12-18T16:00:00Z").toEpochMilli() })
    }

    @Test
    fun `換帳號後舊帳號讀失敗不貼通知`() = runBlocking {
        val repo = armedRepoWithSurfaces()
        source.failure = IOException("provider down")
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        repo.onArmedAlarm(clock.now)
        assertTrue("舊帳號的重讀失敗不可貼到新帳號的通知列", shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
        assertTrue(drainServices().none { it.action == RecordingService.ACTION_START })
    }

    @Test
    fun `換帳號後舊帳號讀成功也不送開錄`() = runBlocking {
        val repo = armedRepoWithSurfaces()
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        repo.onArmedAlarm(clock.now)
        assertTrue("舊帳號的重讀成功也不可送出開錄請求", drainServices().none { it.action == RecordingService.ACTION_START })
        assertTrue(shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
    }

    /** 票 #435：確認過商機的會議，到點自動開錄也要帶入同一個品牌與商機。 */
    @Test
    fun `到點自動開錄帶入確認過的品牌與商機`() = runBlocking {
        com.toptomcruise.missy.v2.data.prep.MeetingMappingStore(vault).confirm(
            event,
            com.toptomcruise.missy.v2.data.prep.ConfirmedMeetingDeal("brand_1", "晴禾選品", "deal_1", "五店導入", 1L),
        )
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        drainServices()
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        repository.onArmedAlarm(clock.now)
        val started = drainServices().single { it.action == RecordingService.ACTION_START }
        val session = RecordingStart.beginAuthorized(
            accountWorkspaceId = "ws_a",
            accountVault = vault,
            startWorkspaceId = "ws_a",
            recordingId = started.getStringExtra(RecordingService.EXTRA_RECORDING_ID).orEmpty(),
            deviceId = "dev_test",
            meetingId = started.getStringExtra(RecordingService.EXTRA_MEETING_ID).orEmpty(),
            brandId = started.getStringExtra(RecordingService.EXTRA_BRAND_ID).orEmpty(),
            consentVersion = 0,
            nowMs = clock.now,
        )?.session
        assertEquals("brand_1", session?.brand_id)
    }

    private suspend fun armedRepoWithSurfaces(): MissyRepository {
        val prefs = context.getSharedPreferences("armed_surfaces_${System.nanoTime()}", Context.MODE_PRIVATE)
        val surfaces = DeviceSurfaces(DraftNotifier(context), ReminderNotifier(context), ReminderAlarms(context), SurfaceOwnership(prefs))
        surfaces.switchTo("ws_a")
        val otherVault = Vault(testDatabase(), clock, { taipei })
        val repo = newRepo(otherVault, source, surfaces)
        awaitCalendarReady(repo)
        repo.setCalendarSelected("work", true)
        await { repo.calendarSnapshot()?.events?.singleOrNull()?.title == title }
        assertTrue(repo.enableArmed())
        repo.toggleArmedEvent("work|ev1|0", true)
        drainServices()
        surfaces.switchTo("ws_b")
        return repo
    }

    private fun newRepo(v: Vault, cal: CalendarSource, surfaces: DeviceSurfaces? = null): MissyRepository {
        val dir = TestDatabaseDirs.newDir("armed-repo-")
        cleanup += { dir.deleteRecursively() }
        val session = FakeSession("ws_a")
        val auth = AuthRepository(api, session, { _, _ -> "id-token" }, "client-id")
        val editor = DraftEditor(v, api, clock, schedule = {})
        return MissyRepository(
            vault = v,
            editor = editor,
            processor = ProcessingCoordinator(
                vault = v,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { taipei.id },
                onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = FakeNetwork(),
            workspaceId = "ws_a",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, v),
            scope = scope,
            zone = { taipei },
            surfaces = surfaces,
            calendarSource = cal,
            calendarPermission = { true },
            storageAvailableBytes = { Long.MAX_VALUE / 4 },
        )
    }

    private fun drainServices(): List<Intent> {
        val shadow = shadowOf(context)
        val out = mutableListOf<Intent>()
        while (true) {
            val next = shadow.nextStartedService ?: break
            out += next
        }
        return out
    }

    private fun awaitCalendarReady(repo: MissyRepository) {
        val shadow = shadowOf(Looper.getMainLooper())
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            shadow.idle()
            if (repo.calendar.value.catalogLoaded) return
            Thread.sleep(10)
        }
        assertTrue("行事曆清單逾時", repo.calendar.value.catalogLoaded)
    }

    private fun await(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("等候條件逾時", predicate())
    }

    private class FakeSource : CalendarSource {
        val calendars = listOf(DeviceCalendar("work", "工作", "tom@toptom.example"))
        @Volatile var events: List<CalendarEvent> = emptyList()
        @Volatile var failure: Exception? = null
        override fun calendars(): List<DeviceCalendar> {
            failure?.let { throw it }
            return calendars
        }
        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> {
            failure?.let { throw it }
            return events.filter { it.calendarId in calendarIds }
        }
    }

    private class FakeNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
    }

    private class FakeSession(private val workspaceId: String) : SessionAccess {
        private var current: SessionPair? = SessionPair("tok", workspaceId)
        private var expired = false
        override fun session(): SessionPair? = current
        override fun deviceId(): String = "dev_test"
        override fun save(session: SessionPair) {
            current = session
            expired = false
        }
        override fun clear() { current = null }
        override fun markExpired() { expired = true }
        override fun expired(): Boolean = expired
    }
}
