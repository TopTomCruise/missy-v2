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
import com.toptomcruise.missy.v2.data.recording.RecordingService
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.NextEventUi
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.designsystem.MissyTheme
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
import kotlinx.coroutines.runBlocking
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
    ): Built {
        val dir = TestDatabaseDirs.newDir("home-next-")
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
            storageAvailableBytes = storageAvailableBytes,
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

        override fun calendars(): List<DeviceCalendar> = calendarsHandler()

        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> {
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
