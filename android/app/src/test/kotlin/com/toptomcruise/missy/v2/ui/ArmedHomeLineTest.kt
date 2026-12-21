package com.toptomcruise.missy.v2.ui

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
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
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A1 提示列在 360dp、130% 也是一行；A2 已啟用只有「待錄中」膠囊、不提示。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ArmedHomeLineTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val source = FakeSource()
    private lateinit var repository: MissyRepository
    private lateinit var presenter: T1Presenter

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        RecorderState.standby = false
        RecorderState.standbyWorkspaceId = null
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        source.events = listOf(
            CalendarEvent(
                calendarId = "work", eventId = "ev1", instanceStartMs = 0,
                title = "晴禾選品・五店擴點討論",
                startMs = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli(),
                endMs = Instant.parse("2026-12-18T07:00:00Z").toEpochMilli(),
                allDay = false,
            ),
        )
        val vault = Vault(testDatabase(), clock, { taipei })
        val dir = TestDatabaseDirs.newDir("armed-home-")
        cleanup += { dir.deleteRecursively() }
        val api = FakeCloudApi()
        val auth = AuthRepository(api, FakeSession("ws_a"), { _, _ -> "id-token" }, "client-id")
        repository = MissyRepository(
            vault = vault,
            editor = DraftEditor(vault, api, clock, schedule = {}),
            processor = ProcessingCoordinator(
                vault = vault, api = api, uploader = SegmentUploader(api) { emptyList() },
                clock = clock, timezone = { taipei.id }, onDraftReady = {},
            ),
            clock = clock, appContext = context, connectivity = FakeNetwork(),
            workspaceId = "ws_a", deviceId = { "dev_test" }, auth = auth,
            recovery = RecordingRecovery(dir, vault), scope = scope, zone = { taipei },
            calendarSource = source, calendarPermission = { true },
        )
        presenter = T1Presenter(repository, auth, context, scope, clock, zone = taipei)
        await { repository.calendar.value.catalogLoaded }
        repository.setCalendarSelected("work", true)
        await { repository.calendarSnapshot()?.events?.size == 1 }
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
    fun `首頁提示列在 360dp 130% 維持一行，啟用後只有待錄中膠囊不加列`() {
        val overflows = mutableListOf<String>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, 1.3f),
                LocalTextOverflowProbe provides overflows,
            ) { T1App(presenter) }
        }
        compose.waitUntilAtLeastOneExists(hasTestTag("home-armed-prompt"), 10_000)
        compose.waitForIdle()

        val row = compose.onNodeWithTag("home-armed-prompt").fetchSemanticsNode().boundsInRoot
        val text = compose.onNodeWithTag("home-armed-prompt-text").fetchSemanticsNode().boundsInRoot
        val button = compose.onNodeWithTag("home-armed-enable").fetchSemanticsNode().boundsInRoot
        assertTrue("文字要在提示列內：text=$text row=$row", text.left >= row.left && text.right <= row.right)
        assertTrue("按鈕要在提示列內：button=$button row=$row", button.right <= row.right + 0.5f && button.left >= row.left)
        assertTrue("文字與按鈕同一行：text=$text button=$button", text.top < button.bottom && text.bottom > button.top)
        assertTrue("文字單行不換行：height=${text.height}", text.height < 95f)
        assertTrue("文字不可被截斷：overflows=$overflows", overflows.isEmpty())

        compose.onNodeWithTag("home-armed-enable").performScrollTo().performClick()
        await { presenter.ui.value.screen == T1Screen.Armed && presenter.ui.value.armed.enabled }
        compose.waitForIdle()
        presenter.backHome()
        await { presenter.ui.value.screen == T1Screen.Home }
        compose.waitUntilAtLeastOneExists(hasTestTag("status-chip"), 10_000)
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("home-armed-prompt")).assertCountEquals(0)
        compose.onNode(hasTestTag("status-chip") and hasClickAction()).performClick()
        await { presenter.ui.value.screen == T1Screen.Armed }
    }

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private fun await(timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("等候條件逾時", predicate())
    }

    private inner class FakeSource : CalendarSource {
        val calendars = listOf(DeviceCalendar("work", "工作", "tom@toptom.example"))
        @Volatile var events: List<CalendarEvent> = emptyList()
        override fun calendars(): List<DeviceCalendar> = calendars
        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> =
            events.filter { it.calendarId in calendarIds }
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
