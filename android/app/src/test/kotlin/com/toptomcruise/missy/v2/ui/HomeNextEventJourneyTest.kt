package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import com.toptomcruise.missy.v2.data.net.GoogleSession
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.recording.RecordingStart
import com.toptomcruise.missy.v2.data.recording.RecordingService
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.NextEventUi
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.draft
import com.toptomcruise.missy.v2.summary
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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
 * 票 #186 第一半：從 CalendarSource 假資料 → CalendarCoordinator 快照 → MissyRepository → T1Presenter → T1App 首頁。
 * 只把行事曆來源與系統權限換成合成替身；守 C1–C4、撤權、取消勾選、換帳號、重讀失敗與時間到點，
 * 以及「開始錄音／現在錄一場」走既有錄音流程。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeNextEventJourneyTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli()) // 台北 13:35
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val permission = AtomicBoolean(true)
    private val source = FakeSource()
    private var microphoneRequests = 0

    private lateinit var vault: Vault
    private lateinit var repository: MissyRepository
    private lateinit var auth: AuthRepository
    private lateinit var authApi: FakeCloudApi
    private lateinit var presenter: T1Presenter

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        source.events = listOf(event("ev_next", "晴禾選品・五店擴點討論"))
        installAccount(acceptedConsent = false)
    }

    private fun installAccount(
        acceptedConsent: Boolean,
        storageAvailableBytes: () -> Long = { Long.MAX_VALUE / 4 },
    ) {
        vault = Vault(testDatabase(), clock, { taipei })
        if (acceptedConsent) vault.putSetting("consent_version", "3")
        val built = newRepo(vault, source, { permission.get() }, "ws_a", clock, storageAvailableBytes)
        repository = built.repo
        auth = built.auth
        authApi = built.api
        presenter = newPresenter(repository, auth)
        presenter.requestMicrophone = { microphoneRequests++ }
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
    fun calendarSourceToHomeC1ShowsRealEventAndStartButtonUsesCurrentRecordingFlow() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()

        waitForText("晴禾選品・五店擴點討論")
        waitForText("14:00–15:00")
        waitForText("工作")
        waitForText("還有 25 分鐘")
        waitForText("下一場")
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(1)
        compose.onNode(textContains("開始錄音") and hasClickAction()).assertExists()
        compose.onNode(textContains("不在行事曆上？現在錄一場") and hasClickAction()).performScrollTo().assertExists()
        compose.onAllNodes(textContains("會議要開始了")).assertCountEquals(0)
        compose.onAllNodes(textContains("目前沒有要錄的會議")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)

        // 「開始錄音」走既有流程：目前沒有麥克風權限 → 既有提示與向系統要權限的路徑。
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("開始錄音走既有麥克風權限流程", 1, microphoneRequests)
        assertEquals("先開啟麥克風權限才能錄音", presenter.ui.value.notice?.message)
        assertNull("沒有權限不開面板也不開始錄音", presenter.ui.value.sheet)
        assertNull("沒有權限不啟動錄音服務", shadowOf(context).nextStartedService)
        compose.onNode(textContains("沒有麥克風權限，無法錄音")).assertExists()
    }

    @Test
    fun freshInstallStartsRecordingDirectlyFromHomeWithoutPanel() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertNull("按開始錄音不能經過說明面板", presenter.ui.value.sheet)
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals(0, started?.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, -1))
        assertNull("一次只開一場", shadowOf(context).nextStartedService)
    }

    @Test
    fun previouslyAcceptedAccountStartsRecordingDirectlyFromHomeWithoutPanel() {
        installAccount(acceptedConsent = true)
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertNull("舊帳號也不能經過說明面板", presenter.ui.value.sheet)
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("沒有說明後新錄音固定寫 0", 0, started?.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, -1))
        assertNull("一次只開一場", shadowOf(context).nextStartedService)
    }

    @Test
    fun insufficientStorageShowsSameSheetAndStartsOnlyAfterContinue() {
        installAccount(acceptedConsent = false, storageAvailableBytes = { 5L * 16_000L * 2 * 60 })
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals(SheetKind.Storage, presenter.ui.value.sheet?.kind)
        assertEquals(T1Screen.Home, presenter.ui.value.screen)
        assertNull("空間不足面板時還沒開始錄音", shadowOf(context).nextStartedService)
        waitForText("手機空間不太夠")
        compose.onNode(textContains("仍要開始") and hasClickAction()).performClick()
        compose.waitForIdle()
        assertNull(presenter.ui.value.sheet)
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals(0, started?.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, -1))
        assertNull("一次只開一場", shadowOf(context).nextStartedService)
    }

    @Test
    fun stoppingBeforeLiveFrameDoesNotPermanentlyBlockNextRecording() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        assertEquals(RecordingService.ACTION_START, shadowOf(context).nextStartedService?.action)

        presenter.openStopConfirm()
        assertEquals(SheetKind.StopConfirm, presenter.ui.value.sheet?.kind)
        presenter.stopRecording()
        while (shadowOf(context).nextStartedService != null) Unit
        presenter.backHome()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("停止後回首頁再按開始錄音應進入錄音頁", T1Screen.Recording, presenter.ui.value.screen)
        assertEquals(RecordingService.ACTION_START, shadowOf(context).nextStartedService?.action)
    }

    @Test
    fun nextEventStartPassesOccurrenceKeyToServiceIntentWithoutTitle() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertFalse(
            "行程標題不能放進啟動錄音服務的 intent",
            started?.extras?.toString()?.contains("晴禾選品・五店擴點討論") == true,
        )
        assertNull("一次只開一場", shadowOf(context).nextStartedService)
    }

    @Test
    fun nextCardNotOnCalendarRowDoesNotCarryOccurrence() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()

        compose.onNode(textContains("不在行事曆上？現在錄一場") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertFalse(started?.extras?.toString()?.contains("晴禾選品") == true)
    }

    @Test
    fun todayNoNextManualEntryDoesNotCarryOccurrence() {
        source.events = emptyList()
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.None }
        show()
        waitForText("現在錄一場")

        compose.onNode(textContains("現在錄一場") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
    }

    @Test
    fun noCalendarPermissionManualEntryDoesNotCarryOccurrence() {
        permission.set(false)
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        repository.refreshCalendarPermission()
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.Absent && !presenter.ui.value.calendar.allowed }
        show()
        waitForText("現在錄一場")

        compose.onNode(textContains("現在錄一場") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
    }

    @Test
    fun pressingNextEventFixesOccurrenceAcrossNotificationPermissionAndNextEventChange() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        var notificationRequests = 0
        presenter.requestNotifications = { notificationRequests++ }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, notificationRequests)
        assertNull("通知權限回來前還沒送出開始錄音", shadowOf(context).nextStartedService)
        assertEquals(T1Screen.Home, presenter.ui.value.screen)

        // 通知權限對話框期間行事曆重讀，下一場換成另一場。
        source.events = listOf(
            event("ev_later", "後來的下一場", start = "2026-12-18T07:30:00Z", end = "2026-12-18T08:30:00Z"),
        )
        repository.refreshCalendar()
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "後來的下一場" }

        presenter.finishNotificationPermission()
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("按下那一刻的行程", "work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertNull("一次只開一場", shadowOf(context).nextStartedService)
    }

    @Test
    fun storagePanelKeepsPressedOccurrenceWhenNextEventChanges() {
        installAccount(acceptedConsent = false, storageAvailableBytes = { 5L * 16_000L * 2 * 60 })
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SheetKind.Storage, presenter.ui.value.sheet?.kind)
        assertNull(shadowOf(context).nextStartedService)

        source.events = listOf(
            event("ev_later", "後來的下一場", start = "2026-12-18T07:30:00Z", end = "2026-12-18T08:30:00Z"),
        )
        repository.refreshCalendar()
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "後來的下一場" }
        waitForText("仍要開始")
        compose.onNode(textContains("仍要開始") and hasClickAction()).performClick()
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("按下那一刻的行程", "work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
    }

    @Test
    fun microphoneGrantKeepsPressedOccurrenceWhenNextEventChanges() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, microphoneRequests)
        assertNull(shadowOf(context).nextStartedService)

        source.events = listOf(
            event("ev_later", "後來的下一場", start = "2026-12-18T07:30:00Z", end = "2026-12-18T08:30:00Z"),
        )
        repository.refreshCalendar()
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "後來的下一場" }
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        presenter.finishMicrophonePermission(true)
        compose.waitForIdle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("按下那一刻的行程", "work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
    }

    @Test
    fun resumeInterruptedRecordingKeepsOriginalMeetingAndDoesNotRewriteTitle() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        val startIntent = shadowOf(context).nextStartedService!!
        val recordingId = startIntent.getStringExtra(RecordingService.EXTRA_RECORDING_ID)!!
        val created = RecordingStart.begin(
            vault = vault,
            recordingId = recordingId,
            workspaceId = startIntent.getStringExtra(RecordingService.EXTRA_WORKSPACE_ID)!!,
            deviceId = "dev_test",
            meetingId = startIntent.getStringExtra(RecordingService.EXTRA_MEETING_ID).orEmpty(),
            brandId = startIntent.getStringExtra(RecordingService.EXTRA_BRAND_ID).orEmpty(),
            consentVersion = startIntent.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, 0),
            nowMs = clock.now,
        )

        source.events = listOf(event("ev_next", "改名後的會議"))
        repository.refreshCalendar()
        awaitPresenter { repository.calendarSnapshot()?.events?.singleOrNull()?.title == "改名後的會議" }
        presenter.backHome()
        compose.waitForIdle()
        waitForText("接著錄")
        compose.onNode(textContains("接著錄") and hasClickAction()).performClick()
        compose.waitForIdle()

        val resumedIntent = shadowOf(context).nextStartedService!!
        assertEquals(RecordingService.ACTION_START, resumedIntent.action)
        assertEquals(recordingId, resumedIntent.getStringExtra(RecordingService.EXTRA_RECORDING_ID))
        assertEquals("work|ev_next|0", resumedIntent.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertFalse(resumedIntent.extras?.toString()?.contains("改名後的會議") == true)
        val resumed = RecordingStart.begin(
            vault = vault,
            recordingId = recordingId,
            workspaceId = resumedIntent.getStringExtra(RecordingService.EXTRA_WORKSPACE_ID)!!,
            deviceId = "dev_test",
            meetingId = resumedIntent.getStringExtra(RecordingService.EXTRA_MEETING_ID).orEmpty(),
            brandId = resumedIntent.getStringExtra(RecordingService.EXTRA_BRAND_ID).orEmpty(),
            consentVersion = resumedIntent.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, 0),
            nowMs = clock.now + 60_000,
        )
        assertEquals(created.started_at, resumed.started_at)
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel(recordingId)?.title)
    }

    @Test
    fun retryAfterStartFailureClearsPreviousErrorMessage() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(RecordingService.ACTION_START, shadowOf(context).nextStartedService?.action)

        RecordingRuntime.fail("ws_a", "麥克風打不開")
        awaitPresenter { repository.recordingError.value == "麥克風打不開" }
        presenter.backHome()
        compose.waitForIdle()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertNull("重新按開始錄音不能還看到上一次的錯誤", repository.recordingError.value)
        assertFalse(presenter.ui.value.home.microphoneDenied)
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        val retryIntent = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, retryIntent?.action)
        val retryId = retryIntent!!.getStringExtra(RecordingService.EXTRA_RECORDING_ID)!!
        RecordingRuntime.begin(retryId)
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = retryId,
                workspaceId = "ws_a",
                startedAtMs = clock.now,
                elapsedMs = 0,
                segmentsSaved = 0,
                silencedSinceMs = null,
                levels = emptyList(),
                autoStopAtMs = clock.now + 60_000,
            ),
        )
        awaitPresenter { presenter.ui.value.recording?.recordingId == retryId }
        assertNull("新的錄音畫面不能帶著上一次的失敗訊息", presenter.ui.value.recording?.error)
    }

    @Test
    fun switchingAccountAfterStoragePressDoesNotStartInEitherAccount() {
        installAccount(acceptedConsent = false, storageAvailableBytes = { 5L * 16_000L * 2 * 60 })
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SheetKind.Storage, presenter.ui.value.sheet?.kind)
        assertTrue(
            "按下的那一刻要留下待開始的請求（只放行程編號）",
            vault.setting("pending_recording_start_v1")?.contains("work|ev_next|0") == true,
        )

        val otherVault = Vault(testDatabase(), clock, { taipei })
        val otherSource = FakeSource().apply { events = listOf(event("ev_b", "乙帳號的會議")) }
        val other = newRepo(otherVault, otherSource, { true }, "ws_b", clock)
        authApi.googleSessionResult = GoogleSession("tok_b", "ws_b")
        runBlocking { auth.signInWithGoogle { "id-token" } }
        shadowOf(Looper.getMainLooper()).idle()
        presenter.bind(other.repo)
        compose.waitForIdle()

        presenter.startRecordingAnyway()
        compose.waitForIdle()
        assertNull("換帳號後不能拿上一個帳號的仍要錄開始新錄音", shadowOf(context).nextStartedService)
        assertTrue("乙帳號不能多錄一場", otherVault.allSessions().isEmpty())
        assertTrue("甲帳號也不能補錄", vault.allSessions().isEmpty())
        assertNull("甲的待開始請求要清掉", vault.setting("pending_recording_start_v1"))
    }

    @Test
    fun switchingAccountThenMicrophoneGrantDoesNotStartInEitherAccount() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, microphoneRequests)
        assertNull(shadowOf(context).nextStartedService)
        assertTrue(
            "等麥克風權限時也要記下待開始的請求",
            vault.setting("pending_recording_start_v1")?.contains("work|ev_next|0") == true,
        )

        val otherVault = Vault(testDatabase(), clock, { taipei })
        val otherSource = FakeSource().apply { events = listOf(event("ev_b", "乙帳號的會議")) }
        val other = newRepo(otherVault, otherSource, { true }, "ws_b", clock)
        authApi.googleSessionResult = GoogleSession("tok_b", "ws_b")
        runBlocking { auth.signInWithGoogle { "id-token" } }
        shadowOf(Looper.getMainLooper()).idle()
        presenter.bind(other.repo)
        compose.waitForIdle()

        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        presenter.finishMicrophonePermission(true)
        compose.waitForIdle()

        assertNull("換帳號後麥克風權限回來不能開錄音", shadowOf(context).nextStartedService)
        assertTrue("乙帳號要到 0 場", otherVault.allSessions().isEmpty())
        assertTrue("甲帳號也不能多錄", vault.allSessions().isEmpty())
        assertNull("不能跳提示", presenter.ui.value.notice)
        assertNull("甲的待開始請求要清掉", vault.setting("pending_recording_start_v1"))
    }

    @Test
    fun recreatedPresenterSameAccountMicrophoneGrantUsesOriginalOccurrence() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, microphoneRequests)
        assertNull(shadowOf(context).nextStartedService)
        val saved = vault.setting("pending_recording_start_v1")
        assertTrue("待開始請求要撐過 Activity 重建", saved?.contains("work|ev_next|0") == true)
        assertFalse("待開始請求不能放標題", saved?.contains("晴禾選品・五店擴點討論") == true)

        // Activity 重建：同一個帳號、同一組 repository/auth 的新 presenter 收到權限結果。
        val recreated = newPresenter(repository, auth)
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        recreated.finishMicrophonePermission(true)
        shadowOf(Looper.getMainLooper()).idle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertEquals(T1Screen.Recording, recreated.ui.value.screen)
        assertNull(recreated.ui.value.notice)
        assertNull("開始後要收掉待開始請求", vault.setting("pending_recording_start_v1"))
    }

    @Test
    fun recreatedPresenterSameAccountNotificationGrantUsesOriginalOccurrence() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        var notificationRequests = 0
        presenter.requestNotifications = { notificationRequests++ }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, notificationRequests)
        assertNull(shadowOf(context).nextStartedService)

        val recreated = newPresenter(repository, auth)
        recreated.finishNotificationPermission()
        shadowOf(Looper.getMainLooper()).idle()

        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertEquals(T1Screen.Recording, recreated.ui.value.screen)
        assertNull("開始後要收掉待開始請求", vault.setting("pending_recording_start_v1"))
    }

    @Test
    fun storageContinueOnlyAcceptsItsOwnRequestId() {
        installAccount(acceptedConsent = false, storageAvailableBytes = { 5L * 16_000L * 2 * 60 })
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SheetKind.Storage, presenter.ui.value.sheet?.kind)
        val firstId = JSONObject(vault.setting("pending_recording_start_v1")!!).getString("requestId")

        presenter.startRecordingForOccurrence("work|ev_next|0")
        val secondId = JSONObject(vault.setting("pending_recording_start_v1")!!).getString("requestId")
        assertFalse("再按一次要是新的請求編號", firstId == secondId)

        presenter.startRecordingAnyway(firstId)
        compose.waitForIdle()
        assertNull("舊回呼不能拿新請求開始錄音", shadowOf(context).nextStartedService)
        assertEquals("舊回呼不能關掉新的空間面板", SheetKind.Storage, presenter.ui.value.sheet?.kind)

        presenter.startRecordingAnyway(secondId)
        compose.waitForIdle()
        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
    }

    @Test
    fun logoutThenMicrophoneCallbackDoesNotStartOrNotice() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertNull(shadowOf(context).nextStartedService)

        assertNull(auth.signOut())
        shadowOf(Looper.getMainLooper()).idle()
        presenter.bind(null)
        compose.waitForIdle()
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        presenter.finishMicrophonePermission(true)
        compose.waitForIdle()

        assertNull("登出後權限回來不能開始錄音", shadowOf(context).nextStartedService)
        assertNull("登出後回呼不能跳提示", presenter.ui.value.notice)
        assertTrue(vault.allSessions().isEmpty())
        assertNull("登出後要清掉待開始請求", vault.setting("pending_recording_start_v1"))
    }

    @Test
    fun logoutBeforePresenterRebindThenMicrophoneCallbackDoesNotStartOrNotice() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertNull(shadowOf(context).nextStartedService)

        // 登出狀態已更新，但 presenter 還沒被 bind(null)（回呼比換組先到）。
        assertNull(auth.signOut())
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        presenter.finishMicrophonePermission(true)
        compose.waitForIdle()

        assertNull("登出後、換組前的回呼也不能開始錄音", shadowOf(context).nextStartedService)
        assertNull("登出後回呼不能跳提示", presenter.ui.value.notice)
        assertTrue(vault.allSessions().isEmpty())
        assertNull("登出後要清掉待開始請求", vault.setting("pending_recording_start_v1"))
    }

    @Test
    fun corruptedPendingRequestAfterRecreationDoesNotStartOrCrashAndAllowsRetry() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertNull(shadowOf(context).nextStartedService)
        assertTrue(vault.setting("pending_recording_start_v1") != null)

        // 重建前把本機請求寫壞。
        vault.setSetting("pending_recording_start_v1", "{broken-json")
        val recreated = newPresenter(repository, auth)
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        recreated.finishMicrophonePermission(true)
        shadowOf(Looper.getMainLooper()).idle()

        assertNull("重建讀到壞掉的請求不能開始錄音", shadowOf(context).nextStartedService)
        assertNull("壞掉的請求不能跳提示", recreated.ui.value.notice)
        assertEquals(T1Screen.Home, recreated.ui.value.screen)
        assertNull("壞掉的請求要清掉", vault.setting("pending_recording_start_v1"))

        // 回首頁照常可以再按一次。
        recreated.startRecordingForOccurrence("work|ev_next|0")
        shadowOf(Looper.getMainLooper()).idle()
        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals("work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertEquals(T1Screen.Recording, recreated.ui.value.screen)
    }

    @Test
    fun loggingOutAfterPressStartsNothing() {
        installAccount(acceptedConsent = false, storageAvailableBytes = { 5L * 16_000L * 2 * 60 })
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(SheetKind.Storage, presenter.ui.value.sheet?.kind)

        presenter.bind(null)
        presenter.startRecordingAnyway()
        compose.waitForIdle()

        assertNull("登出後不能再用上一個按下的行程開始錄音", shadowOf(context).nextStartedService)
    }

    @Test
    fun startFromNextCardThroughSessionProcessingCardAndDraftPageRecognizesOccurrence() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        val started = shadowOf(context).nextStartedService!!
        val recordingId = started.getStringExtra(RecordingService.EXTRA_RECORDING_ID)!!
        val meetingKey = started.getStringExtra(RecordingService.EXTRA_MEETING_ID).orEmpty()
        val serviceStart = RecordingStart.beginAuthorized(
            accountWorkspaceId = "ws_a",
            accountVault = vault,
            startWorkspaceId = started.getStringExtra(RecordingService.EXTRA_WORKSPACE_ID)!!,
            recordingId = recordingId,
            deviceId = "dev_test",
            meetingId = meetingKey,
            brandId = started.getStringExtra(RecordingService.EXTRA_BRAND_ID).orEmpty(),
            consentVersion = started.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, 0),
            nowMs = clock.now,
        )!!
        val created = serviceStart.session
        assertEquals("work|ev_next|0", created.meeting_id)
        assertEquals("晴禾選品・五店擴點討論", vault.meetingLabel(recordingId)?.title)

        vault.finishSession(
            recordingId = recordingId,
            endedAt = clock.now + 60_000,
            durationMs = 60_000,
            segmentCount = 0,
            interruptedAt = null,
        )
        vault.putProcessing(recordingId, ProcessingCoordinator.PHASE_UPLOADING, "")
        presenter.backHome()
        awaitPresenter {
            presenter.ui.value.home.processings.any {
                it.recordingId == recordingId && it.meetingTitle == "晴禾選品・五店擴點討論"
            }
        }
        compose.waitForIdle()

        vault.saveDraft(
            draft {
                workspaceId = "ws_a"
                draftId = "draft_meeting_journey"
                this.recordingId = recordingId
                revision = 1
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "想先試兩家門市。" }
            },
        )
        awaitPresenter {
            presenter.ui.value.home.drafts.any {
                it.recordingId == recordingId && it.meetingTitle == "晴禾選品・五店擴點討論"
            }
        }
        presenter.openDraftById("draft_meeting_journey", DraftTab.Summary)
        awaitPresenter { presenter.ui.value.draft?.meetingTitle == "晴禾選品・五店擴點討論" }
        compose.waitForIdle()
        waitForText("晴禾選品・五店擴點討論")
        compose.onAllNodes(textContains("這場會議的草稿")).assertCountEquals(0)
    }

    @Test
    fun coldStartWithPersistedEmptySnapshotDoesNotFlashNoneBeforeCalendarReadFinishes() {
        source.events = emptyList()
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.None }

        // 模擬重開：上一個快照是空的、權限與勾選都在；新的行事曆讀取還沒回來。
        val gate = CountDownLatch(1)
        source.events = listOf(event("ev_next", "晴禾選品・五店擴點討論"))
        source.beforeEvents = { gate.await() }
        val reopened = newRepo(vault, source, { permission.get() }, "ws_a", clock)
        repository = reopened.repo
        auth = reopened.auth
        authApi = reopened.api
        presenter = newPresenter(repository, auth)
        show()

        awaitPresenter {
            presenter.ui.value.calendar.catalogLoaded &&
                (presenter.ui.value.home.nextEvent == HomeNextEvent.Loading ||
                    presenter.ui.value.home.nextEvent == HomeNextEvent.None)
        }
        assertFalse(
            "冷啟動行事曆還沒讀完，不能先閃今天沒有下一場再換掉",
            presenter.ui.value.home.nextEvent == HomeNextEvent.None,
        )
        assertEquals(HomeNextEvent.Loading, presenter.ui.value.home.nextEvent)
        compose.waitForIdle()
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)

        gate.countDown()
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        compose.waitForIdle()
        waitForText("晴禾選品・五店擴點討論")
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)
    }

    @Test
    fun startFailureBeforeLiveFrameDoesNotPermanentlyBlockNextRecording() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        assertEquals(RecordingService.ACTION_START, shadowOf(context).nextStartedService?.action)

        RecordingRuntime.fail("ws_a", "麥克風打不開")
        presenter.backHome()
        waitForText("開始錄音")

        compose.onNode(textContains("開始錄音") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()

        assertEquals("啟動失敗回首頁再按開始錄音應可重試", T1Screen.Recording, presenter.ui.value.screen)
        assertEquals(RecordingService.ACTION_START, shadowOf(context).nextStartedService?.action)
    }

    @Test
    fun doubleTappingStartRecordingOnlyStartsOneSession() {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("開始錄音")
        val click = compose.onNode(textContains("開始錄音") and hasClickAction())
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.OnClick)
            ?.action
            ?: error("開始錄音沒有點擊動作")

        click()
        click()
        compose.waitForIdle()

        assertNull(presenter.ui.value.sheet)
        assertEquals(T1Screen.Recording, presenter.ui.value.screen)
        val started = shadowOf(context).nextStartedService
        assertEquals(RecordingService.ACTION_START, started?.action)
        assertEquals(0, started?.getIntExtra(RecordingService.EXTRA_CONSENT_VERSION, -1))
        assertEquals("work|ev_next|0", started?.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertNull("連按兩次只開一場", shadowOf(context).nextStartedService)
    }

    @Test
    fun todayHasNoNextShowsC2SentenceNoEmptyCardAndManualRowStartsCurrentFlow() {
        // 快照裡有一場今天已結束的行程：要照目前時間重新篩選成 C2。
        source.events = listOf(
            event("ev_ended", "已結束的會", start = "2026-12-18T04:00:00Z", end = "2026-12-18T04:30:00Z"),
        )
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.None }
        show()

        waitForText("今天沒有下一場了。")
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("開始錄音")).assertCountEquals(0)
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
        compose.onAllNodes(textContains("不在行事曆上？")).assertCountEquals(0)

        compose.onNode(textContains("現在錄一場") and hasClickAction()).performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("手動錄音入口走既有流程", 1, microphoneRequests)
        assertEquals("先開啟麥克風權限才能錄音", presenter.ui.value.notice?.message)
    }

    @Test
    fun permissionDeniedC3HidesCardAndNoneSentenceWhileOtherHomeContentAndManualRowStay() {
        permission.set(false)
        repository.refreshCalendarPermission()
        awaitPresenter { !presenter.ui.value.calendar.allowed }
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.Absent }
        show()

        waitForText("現在錄一場")
        waitForText("今天還沒有草稿。")
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)
        compose.onAllNodes(textContains("開始錄音")).assertCountEquals(0)
        compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).assertCountEquals(0)
    }

    @Test
    fun allowedButNoCalendarSelectedIsC3ThenSelectionShowsCardThenUncheckDisappearsBackToC3() {
        awaitCalendarReady(repository)
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.Absent }
        show()
        waitForText("現在錄一場")
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)

        repository.setCalendarSelected("work", true)
        compose.waitUntilAtLeastOneExists(textContains("晴禾選品・五店擴點討論"), 10_000)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)

        repository.setCalendarSelected("work", false)
        compose.waitUntil(10_000) {
            compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).fetchSemanticsNodes().isEmpty()
        }
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.Absent }
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
    }

    @Test
    fun revokingPermissionWhileOnHomeRemovesCardImmediatelyWithoutNoneSentence() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("晴禾選品・五店擴點討論")

        permission.set(false)
        presenter.refreshCalendarPermission()
        compose.waitUntil(10_000) {
            compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).fetchSemanticsNodes().isEmpty()
        }
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.Absent }
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("今天沒有下一場了。")).assertCountEquals(0)
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
        assertNull(repository.calendarSnapshot())
    }

    @Test
    fun returningToForegroundRereadsCalendarAndUpdatesRescheduledCardOnHome() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("14:00–15:00")
        val readsBefore = source.eventReadCount

        // 在 Google 行事曆改到 15:30 後切回 Missy：MainActivity.onResume 呼叫同一條 presenter.refreshCalendarPermission()。
        source.events = listOf(
            event("ev_next", "晴禾選品・五店擴點討論", start = "2026-12-18T07:30:00Z", end = "2026-12-18T08:30:00Z"),
        )
        presenter.refreshCalendarPermission()
        compose.waitUntilAtLeastOneExists(textContains("15:30–16:30"), 10_000)
        compose.waitUntilAtLeastOneExists(textContains("已更新"), 10_000)
        waitForText("行程改到 15:30，下一場已更新")
        assertTrue("回到前景要真的重讀行事曆", source.eventReadCount > readsBefore)
        compose.onAllNodes(hasTestTag("home-next-card:updated")).assertCountEquals(1)
        compose.onAllNodes(textContains("14:00–15:00")).assertCountEquals(0)
    }

    @Test
    fun rescheduleSameEventUpdatesOneCardInPlaceWithSnackbarThenClearsOnUnchangedReread() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("14:00–15:00")

        source.events = listOf(
            event("ev_next", "晴禾選品・五店擴點討論", start = "2026-12-18T07:30:00Z", end = "2026-12-18T08:30:00Z"),
        )
        repository.refreshCalendar()
        compose.waitUntilAtLeastOneExists(textContains("15:30–16:30"), 10_000)
        compose.waitUntilAtLeastOneExists(textContains("已更新"), 10_000)
        waitForText("行程改到 15:30，下一場已更新")
        compose.onAllNodes(hasTestTag("home-next-card:updated")).assertCountEquals(1)
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).assertCountEquals(1)
        compose.onAllNodes(textContains("開始錄音") and hasClickAction()).assertCountEquals(1)
        compose.onAllNodes(textContains("14:00–15:00")).assertCountEquals(0)

        // 下一次重讀內容沒變：原地同一張卡，「已更新」收掉。
        repository.refreshCalendar()
        compose.waitUntil(10_000) {
            compose.onAllNodes(textContains("已更新")).fetchSemanticsNodes().isEmpty()
        }
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.updated == false }
        compose.onNode(hasTestTag("home-next-card")).assertExists()
    }

    @Test
    fun rescheduleWhileOnAnotherPageDoesNotPopSnackbarLaterOnHome() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("14:00–15:00")
        presenter.openSettings()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Settings }

        source.events = listOf(
            event("ev_next", "晴禾選品・五店擴點討論", start = "2026-12-18T07:30:00Z", end = "2026-12-18T08:30:00Z"),
        )
        repository.refreshCalendar()
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.updated == true }
        assertNull("不在首頁時不跳快訊", presenter.ui.value.notice)

        presenter.closeSettings()
        awaitPresenter { presenter.ui.value.screen == T1Screen.Home }
        compose.waitUntilAtLeastOneExists(textContains("15:30–16:30"), 10_000)
        compose.onNode(textContains("已更新")).assertExists()
        compose.onAllNodes(textContains("行程改到 15:30，下一場已更新")).assertCountEquals(0)
        assertNull(presenter.ui.value.notice)
    }

    @Test
    fun clockPassingEventEndOnHomeSwitchesCardToNextThenC2WithoutReopen() {
        source.events = listOf(
            event("ev_a", "第一場", start = "2026-12-18T06:00:00Z", end = "2026-12-18T07:00:00Z"),
            event("ev_b", "第二場", start = "2026-12-18T08:30:00Z", end = "2026-12-18T09:30:00Z"),
        )
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "第一場" }
        show()
        waitForText("第一場")
        waitForText("14:00–15:00")

        // 停在同一頁：時鐘走到 15:00 第一場結束，首頁快照重算（正式路徑由既有 30 秒心跳觸發）→ 換第二場。
        clock.now = Instant.parse("2026-12-18T07:00:00Z").toEpochMilli()
        repository.refreshHome()
        compose.waitUntilAtLeastOneExists(textContains("第二場"), 10_000)
        waitForText("16:30–17:30")
        compose.onAllNodes(textContains("第一場")).assertCountEquals(0)

        // 第二場也結束 → C2。
        clock.now = Instant.parse("2026-12-18T09:30:00Z").toEpochMilli()
        repository.refreshHome()
        compose.waitUntilAtLeastOneExists(textContains("今天沒有下一場了。"), 10_000)
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
    }

    @Test
    fun readFailureWhileShowingC2DoesNotKeepClaimingNone() {
        source.events = emptyList()
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { presenter.ui.value.home.nextEvent == HomeNextEvent.None }
        show()
        waitForText("今天沒有下一場了。")

        source.calendarsHandler = { throw IOException("provider down") }
        repository.refreshCalendar()
        awaitPresenter { repository.calendar.value.readFailed && presenter.ui.value.home.nextEvent == HomeNextEvent.Absent }
        compose.waitUntil(10_000) {
            compose.onAllNodes(textContains("今天沒有下一場了。")).fetchSemanticsNodes().isEmpty()
        }
        compose.onAllNodes(hasTestTag("home-next-card")).assertCountEquals(0)
        compose.onNode(textContains("現在錄一場") and hasClickAction()).assertExists()
    }

    @Test
    fun switchingAccountShowsOnlyNewAccountsNextEventNeverOldEvent() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }
        show()
        waitForText("晴禾選品・五店擴點討論")

        val otherVault = Vault(testDatabase(), clock, { taipei })
        val otherSource = FakeSource().apply { events = listOf(event("ev_b", "乙帳號的會議")) }
        val other = newRepo(otherVault, otherSource, { true }, "ws_b", clock)
        awaitCalendarReady(other.repo)
        other.repo.setCalendarSelected("work", true)
        authApi.googleSessionResult = GoogleSession("tok_b", "ws_b")
        runBlocking { auth.signInWithGoogle { "id-token" } }
        shadowOf(Looper.getMainLooper()).idle()
        presenter.bind(other.repo)

        compose.waitUntilAtLeastOneExists(textContains("乙帳號的會議"), 10_000)
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "乙帳號的會議" }
        compose.onAllNodes(textContains("晴禾選品・五店擴點討論")).assertCountEquals(0)
        compose.onAllNodes(textContains("乙帳號的會議")).assertCountEquals(1)
        assertFalse("舊帳號的行程不再出現", presenter.ui.value.home.nextEvent is HomeNextEvent.Present && (presenter.ui.value.home.nextEvent as HomeNextEvent.Present).title.contains("晴禾"))
    }

    /** 票 #435：完成過的待辦，舊的商機快照不能讓它又出現在「答應過還沒做的」。 */
    @Test
    fun meetingPrepDoesNotBringBackTodoCompletedOnThisPhone() {
        openPrepSetup()
        val promised = prepTodo(revision = 1, state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED)
        vault.saveDealSnapshot(
            com.toptomcruise.missy.v2.DealSnapshot.newBuilder().setWorkspaceId("ws_a")
                .setDeal(com.toptomcruise.missy.v2.Deal.newBuilder().setWorkspaceId("ws_a").setBrandId("brand_1").setDealId("deal_1").setShortName("五店導入"))
                .addTodos(promised)
                .build(),
        )
        vault.saveTodo(promised)
        presenter.openMeetingPrep("work|ev_next|0")
        assertEquals(listOf("寄欄位對照表"), presenter.meetingPrep.state.value.openTodos.map { it.text })

        // 在這支手機按完成，雲端回執落地（版號 2）；商機快照要等下一次補拉才會換。
        vault.saveTodo(prepTodo(revision = 2, state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE))
        presenter.openMeetingPrep("work|ev_next|0")
        assertEquals(emptyList<String>(), presenter.meetingPrep.state.value.openTodos.map { it.text })
    }

    /** 票 #435：從會前準備點進待辦做完，返回時那一件要不見。 */
    @Test
    fun meetingPrepRefreshesAfterFinishingTodoAndGoingBack() {
        openPrepSetup()
        vault.saveTodo(prepTodo(revision = 1, state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED))
        presenter.openMeetingPrep("work|ev_next|0")
        awaitPresenter { presenter.ui.value.screen == T1Screen.MeetingPrep && !presenter.meetingPrep.state.value.loading }
        assertEquals(listOf("寄欄位對照表"), presenter.meetingPrep.state.value.openTodos.map { it.text })

        presenter.meetingPrep.openMeetingPrepTodo("todo_1")
        awaitPresenter { presenter.ui.value.screen == T1Screen.Due }
        vault.saveTodo(prepTodo(revision = 2, state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_DONE))
        presenter.goBack()
        awaitPresenter { presenter.ui.value.screen == T1Screen.MeetingPrep }
        awaitPresenter(3_000) { presenter.meetingPrep.state.value.openTodos.isEmpty() }
    }

    /** 票 #435：往來紀錄的每一筆（人工紀錄、來信）都點得到原本那一筆。 */
    @Test
    fun meetingPrepNoteAndMailHistoryRowsAreTappable() {
        openPrepSetup()
        vault.saveDealSnapshot(
            com.toptomcruise.missy.v2.DealSnapshot.newBuilder().setWorkspaceId("ws_a")
                .setDeal(com.toptomcruise.missy.v2.Deal.newBuilder().setWorkspaceId("ws_a").setBrandId("brand_1").setDealId("deal_1").setShortName("五店導入"))
                .addNotes(com.toptomcruise.missy.v2.DealNote.newBuilder().setNoteId("note_1").setText("電話確認先試兩家門市").setOccurredOn("2026-12-10"))
                .build(),
        )
        presenter.openMeetingPrep("work|ev_next|0")
        awaitPresenter { presenter.ui.value.screen == T1Screen.MeetingPrep && !presenter.meetingPrep.state.value.loading }
        show()
        waitForText("電話確認先試兩家門市")
        compose.onNode(textContains("電話確認先試兩家門市") and hasClickAction()).assertExists()
    }

    /** 票 #435：這支手機剛整理好、歸在這個商機的會議，就算商機快照還沒補拉也要在往來紀錄裡。 */
    @Test
    fun meetingPrepHistoryIncludesDraftOnThisPhoneBeforeSnapshotRefresh() {
        openPrepSetup()
        vault.saveDraft(
            draft {
                workspaceId = "ws_a"
                draftId = "draft_1"
                recordingId = "rec_1"
                brandId = "brand_1"
                dealId = "deal_1"
                revision = 1
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "想先試兩家門市。" }
            },
        )
        assertEquals(
            "商機頁看得到這一場",
            listOf("draft_1"),
            com.toptomcruise.missy.v2.data.timeline.dealTimeline(vault, "deal_1", clock.nowMs(), taipei).map { it.draftId },
        )
        presenter.openMeetingPrep("work|ev_next|0")
        assertEquals(listOf("draft_1"), presenter.meetingPrep.state.value.history.map { it.draftId })
    }

    /** 票 #435：手動從會前準備開始錄音，到整理送出草稿，都帶入已確認的 brandId 與 dealId。 */
    @Test
    fun manualStartRecordingAndProcessingCarryConfirmedBrandAndDealId() = runBlocking {
        shadowOf(context).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        openPrepSetup()
        presenter.meetingPrep.openMeetingPrep("work|ev_next|0")
        presenter.meetingPrep.startRecordingFromPrep()

        val started = shadowOf(context).nextStartedService!!
        assertEquals(RecordingService.ACTION_START, started.action)
        assertEquals("work|ev_next|0", started.getStringExtra(RecordingService.EXTRA_MEETING_ID))
        assertEquals("brand_1", started.getStringExtra(RecordingService.EXTRA_BRAND_ID))

        val recordingId = started.getStringExtra(RecordingService.EXTRA_RECORDING_ID)!!
        RecordingStart.begin(
            vault = vault,
            recordingId = recordingId,
            workspaceId = "ws_a",
            deviceId = "dev_test",
            meetingId = started.getStringExtra(RecordingService.EXTRA_MEETING_ID).orEmpty(),
            brandId = started.getStringExtra(RecordingService.EXTRA_BRAND_ID).orEmpty(),
            consentVersion = 0,
            nowMs = clock.now,
        )
        vault.saveSegment(
            com.toptomcruise.missy.v2.data.db.Recording_segment(
                recording_id = recordingId,
                idx = 0L,
                start_ms = 0L,
                end_ms = 1_000L,
                file_path = "",
                local_digest = "d0",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1L,
                failure = null,
                transcribed_at = clock.now,
                audio_removed = 0L,
            ),
        )
        vault.replaceSegmentTranscript(
            recordingId = recordingId,
            segmentIndex = 0,
            lines = listOf(com.toptomcruise.missy.v2.data.db.TranscriptLineInput("Tom", 0L, 1_000L, "今天確認五店擴點時程。")),
            state = ProcessingCoordinator.PHASE_TRANSCRIBED,
            attempts = 1,
            failure = null,
            transcribedAt = clock.now,
            audioRemoved = false,
        )
        authApi.draft = draft {
            workspaceId = "ws_a"
            this.draftId = "draft_1"
            this.recordingId = recordingId
            brandId = "brand_1"
            dealId = "deal_1"
            revision = 1
            state = DraftState.DRAFT_STATE_READY
        }
        val processor = ProcessingCoordinator(
            vault = vault,
            api = authApi,
            uploader = SegmentUploader(authApi) { emptyList() },
            clock = clock,
            timezone = { taipei.id },
            onDraftReady = {},
        )
        processor.process(recordingId)

        val call = authApi.draftCalls.single()
        assertEquals("brand_1", call.brandId)
        assertEquals("deal_1", call.dealId)
    }

    /** 票 #435：在途的舊會前準備回應（切走／換帳號後才回來）必須丟棄，不得蓋回新狀態。 */
    @Test
    fun meetingPrepControllerDiscardsStaleAndCrossAccountResponses() {
        val localBuilt = newRepo(vault, source, { permission.get() }, "ws_a", clock, cloudApi = authApi)
        val localRepo = localBuilt.repo
        val localPresenter = newPresenter(localRepo, localBuilt.auth)
        awaitCalendarReady(localRepo)
        source.events = listOf(
            event("ev_1", "晴禾週會", start = "2026-12-18T06:00:00Z", end = "2026-12-18T07:00:00Z"),
            event("ev_2", "海風初訪", start = "2026-12-18T08:00:00Z", end = "2026-12-18T09:00:00Z"),
        )
        localRepo.setCalendarSelected("work", true)
        awaitPresenter { (localRepo.calendarSnapshot()?.events?.size ?: 0) == 2 }

        val firstGate = CountDownLatch(1)
        val firstEntered = CountDownLatch(1)
        val firstResponse = com.toptomcruise.missy.v2.MeetingPrepResponse.newBuilder()
            .setOccurrenceKey("work|ev_1|0")
            .addSuggestedDeals(
                com.toptomcruise.missy.v2.MeetingPrepSuggestedDeal.newBuilder()
                    .setDealId("deal_stale").setBrandId("brand_stale").setBrandName("舊回應品牌").setDealName("舊案"),
            )
            .build()
        val secondResponse = com.toptomcruise.missy.v2.MeetingPrepResponse.newBuilder()
            .setOccurrenceKey("work|ev_2|0")
            .addSuggestedDeals(
                com.toptomcruise.missy.v2.MeetingPrepSuggestedDeal.newBuilder()
                    .setDealId("deal_fresh").setBrandId("brand_fresh").setBrandName("新回應品牌").setDealName("新案"),
            )
            .build()
        authApi.meetingPrepHandler = { req ->
            if (req.occurrenceKey == "work|ev_1|0") {
                firstEntered.countDown()
                firstGate.await()
                firstResponse
            } else {
                secondResponse
            }
        }

        // 1) 開第一場（卡在網路）→ 切第二場 → 第一場晚到不得蓋掉第二場
        localPresenter.meetingPrep.openMeetingPrep("work|ev_1|0")
        assertTrue(firstEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        localPresenter.meetingPrep.openMeetingPrep("work|ev_2|0")
        awaitPresenter { localPresenter.meetingPrep.state.value.suggestedDeals.any { it.dealId == "deal_fresh" } }
        firstGate.countDown()
        Thread.sleep(150)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("deal_fresh"), localPresenter.meetingPrep.state.value.suggestedDeals.map { it.dealId })

        // 2) 開第一場（卡在網路）→ 換帳號清空 → 第一場晚到不得寫進畫面
        val switchGate = CountDownLatch(1)
        val switchEntered = CountDownLatch(1)
        authApi.meetingPrepHandler = {
            switchEntered.countDown()
            switchGate.await()
            firstResponse
        }
        localPresenter.meetingPrep.openMeetingPrep("work|ev_1|0")
        assertTrue(switchEntered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        localPresenter.meetingPrep.resetForAccountSwitch()
        switchGate.countDown()
        Thread.sleep(150)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("", localPresenter.meetingPrep.state.value.occurrenceKey)
        assertTrue(localPresenter.meetingPrep.state.value.suggestedDeals.isEmpty())
    }

    /** 票 #435：真的按完成後馬上返回（還在 4 秒復原窗），那一件就要不見，跟首頁、商機頁一致。 */
    @Test
    fun meetingPrepHidesTodoRightAfterRealCompleteAndBack() {
        openPrepSetup()
        vault.saveDraft(
            draft {
                workspaceId = "ws_a"
                draftId = "draft_1"
                recordingId = "rec_1"
                brandId = "brand_1"
                dealId = "deal_1"
                revision = 1
                state = DraftState.DRAFT_STATE_READY
                summary = summary { conclusion = "想先試兩家門市。" }
                todos += prepTodo(revision = 1, state = com.toptomcruise.missy.v2.TodoState.TODO_STATE_ADDED).toBuilder().setDraftId("draft_1").build()
            },
        )
        presenter.openMeetingPrep("work|ev_next|0")
        awaitPresenter { presenter.ui.value.screen == T1Screen.MeetingPrep && !presenter.meetingPrep.state.value.loading }
        assertEquals(listOf("寄欄位對照表"), presenter.meetingPrep.state.value.openTodos.map { it.text })

        presenter.meetingPrep.openMeetingPrepTodo("todo_1")
        awaitPresenter { presenter.ui.value.screen == T1Screen.Due }
        assertTrue("完成要收下", repository.completeTodo("todo_1") != null)
        presenter.goBack()
        awaitPresenter { presenter.ui.value.screen == T1Screen.MeetingPrep }
        awaitPresenter(3_000) { presenter.meetingPrep.state.value.openTodos.isEmpty() }
    }

    /** 票 #435：停在會前準備時，倒數要跟首頁同時更新。 */
    @Test
    fun meetingPrepCountdownFollowsClockWhileOpen() {
        openPrepSetup()
        presenter.openMeetingPrep("work|ev_next|0")
        awaitPresenter { presenter.ui.value.screen == T1Screen.MeetingPrep && !presenter.meetingPrep.state.value.loading }
        clock.now = Instant.parse("2026-12-18T05:45:00Z").toEpochMilli()
        repository.refreshHome()
        awaitPresenter { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.countdownLabel?.contains("15") == true }
        awaitPresenter(3_000) { presenter.meetingPrep.state.value.countdownLabel.contains("15") }
    }

    private fun openPrepSetup() {
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        awaitPresenter { presenter.ui.value.home.nextEvent is HomeNextEvent.Present }
        com.toptomcruise.missy.v2.data.prep.MeetingMappingStore(vault).confirm(
            event("ev_next", "晴禾選品・五店擴點討論"),
            com.toptomcruise.missy.v2.data.prep.ConfirmedMeetingDeal("brand_1", "晴禾選品", "deal_1", "五店導入", 1L),
        )
    }

    private fun prepTodo(revision: Long, state: com.toptomcruise.missy.v2.TodoState) =
        com.toptomcruise.missy.v2.TodoCard.newBuilder().setWorkspaceId("ws_a").setTodoId("todo_1").setDealId("deal_1")
            .setText("寄欄位對照表").setState(state).setRevision(revision)
            .setDue(com.toptomcruise.missy.v2.TodoDue.newBuilder().setState(com.toptomcruise.missy.v2.TodoDueState.TODO_DUE_STATE_PENDING))
            .build()

    private fun show() {
        compose.setContent { MissyTheme { T1App(presenter) } }
        compose.waitForIdle()
    }

    private fun event(
        eventId: String,
        title: String,
        calendarId: String = "work",
        start: String = "2026-12-18T06:00:00Z",
        end: String = "2026-12-18T07:00:00Z",
    ) = CalendarEvent(
        calendarId = calendarId,
        eventId = eventId,
        instanceStartMs = 0,
        title = title,
        startMs = Instant.parse(start).toEpochMilli(),
        endMs = Instant.parse(end).toEpochMilli(),
        allDay = false,
    )

    private fun newPresenter(repo: MissyRepository, authRepository: AuthRepository): T1Presenter =
        T1Presenter(repo, authRepository, context, scope, clock, zone = taipei)

    private data class Built(val repo: MissyRepository, val auth: AuthRepository, val api: FakeCloudApi)

    private fun newRepo(
        vault: Vault,
        source: CalendarSource,
        permission: () -> Boolean,
        workspaceId: String,
        clock: FixedClock,
        storageAvailableBytes: () -> Long = { Long.MAX_VALUE / 4 },
        cloudApi: FakeCloudApi? = null,
    ): Built {
        val dir = TestDatabaseDirs.newDir("home-next-")
        cleanup += { dir.deleteRecursively() }
        val api = cloudApi ?: FakeCloudApi()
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
            storageAvailableBytes = storageAvailableBytes,
            cloudApi = cloudApi,
        )
        return Built(repo, authRepo, api)
    }

    private inner class FakeSource : CalendarSource {
        val calendars = listOf(
            DeviceCalendar("work", "工作", "tom@toptom.example"),
            DeviceCalendar("personal", "個人", "tom@personal.example"),
        )
        @Volatile var events: List<CalendarEvent> = emptyList()
        @Volatile var calendarsHandler: () -> List<DeviceCalendar> = { calendars }
        @Volatile var eventReadCount: Int = 0
            private set
        @Volatile var beforeEvents: (() -> Unit)? = null

        override fun calendars(): List<DeviceCalendar> = calendarsHandler()

        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> {
            beforeEvents?.invoke()
            eventReadCount += 1
            return events.filter { it.calendarId in calendarIds }
        }
    }

    private fun awaitCalendarReady(repo: MissyRepository) {
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (repo.calendar.value.catalogLoaded) return
            Thread.sleep(10)
        }
        assertTrue("行事曆清單逾時", repo.calendar.value.catalogLoaded)
    }

    private fun awaitPresenter(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("等候 presenter 條件逾時", predicate())
    }

    private fun waitForText(text: String) {
        compose.waitUntilAtLeastOneExists(textContains(text), 10_000)
    }

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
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

        override fun clear() {
            current = null
        }

        override fun markExpired() {
            expired = true
        }

        override fun expired(): Boolean = expired
    }
}
