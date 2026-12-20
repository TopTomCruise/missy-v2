package com.toptomcruise.missy.v2.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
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
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 票 #186 截圖自查：C1–C4 在 412dp 寬、100% 與 130% 字級（只放 build/，不進版控）。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class HomeNextCalendarScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli()) // 台北 13:35
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val permission = AtomicBoolean(true)
    private val source = ScreenshotSource()
    private val scale = mutableFloatStateOf(1f)

    @After
    fun tearDown() {
        scope.cancel()
        cleanup.forEach { it() }
        cleanup.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
    }

    @Test
    fun captureHomeNextCalendarStatesC1ToC4() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        source.events = listOf(event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T06:00:00Z", "2026-12-18T07:00:00Z"))
        val vault = Vault(testDatabase(), clock, { taipei })
        val dir = TestDatabaseDirs.newDir("home-next-shot-")
        cleanup += { dir.deleteRecursively() }
        val api = FakeCloudApi()
        val auth = AuthRepository(api, ScreenshotSession("ws_a"), { _, _ -> "id-token" }, "client-id")
        val editor = DraftEditor(vault, api, clock, schedule = {})
        val repository = MissyRepository(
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
            connectivity = ScreenshotNetwork(),
            workspaceId = "ws_a",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            calendarSource = source,
            calendarPermission = { permission.get() },
        )
        val presenter = T1Presenter(repository, auth, context, scope, clock, zone = taipei)

        await { repository.calendar.value.catalogLoaded }
        repository.setCalendarSelected("work", true)
        await { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.title == "晴禾選品・五店擴點討論" }

        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, scale.floatValue)) {
                T1App(presenter)
            }
        }
        val out = File("build/reports/calendar-186").apply { mkdirs() }

        captureBoth(out, "C1")

        // C4：同一場改到 15:30–16:30，原地更新＋已更新 chip/框＋快訊。
        source.events = listOf(event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T07:30:00Z", "2026-12-18T08:30:00Z"))
        repository.refreshCalendar()
        await { (presenter.ui.value.home.nextEvent as? HomeNextEvent.Present)?.updated == true }
        captureBoth(out, "C4")

        // C2：今天沒有下一場了（先收掉 C4 的快訊，避免截到上一狀態殘留的 2 秒提示）。
        presenter.clearNotice()
        source.events = emptyList()
        repository.refreshCalendar()
        await { presenter.ui.value.home.nextEvent == HomeNextEvent.None }
        captureBoth(out, "C2")

        // C3：撤銷行事曆權限 → 卡片不出現，也不寫今天沒有。
        presenter.clearNotice()
        permission.set(false)
        presenter.refreshCalendarPermission()
        await { presenter.ui.value.home.nextEvent == HomeNextEvent.Absent && !presenter.ui.value.calendar.allowed }
        captureBoth(out, "C3")

        listOf("C1", "C2", "C3", "C4").forEach { name ->
            listOf("100", "130").forEach { size ->
                assertTrue("$name-$size.png 沒有產生", File(out, "$name-$size.png").isFile)
            }
        }
        println("Home next calendar screenshots: ${out.absolutePath}")
    }

    private fun captureBoth(out: File, name: String) {
        listOf(1f, 1.3f).forEach { fontScale ->
            scale.floatValue = fontScale
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
            val view = compose.activity.window.decorView
            assertTrue("$name 畫面還沒有尺寸", view.width > 0 && view.height > 0)
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread {
                val canvas = Canvas(bitmap)
                view.draw(canvas)
            }
            File(out, "$name-${(fontScale * 100).toInt()}.png").outputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
        }
        // 下一張截圖從 100% 開始（captureBoth 最後停在 130%）。
        scale.floatValue = 1f
        compose.waitForIdle()
    }

    private fun event(eventId: String, title: String, start: String, end: String) = CalendarEvent(
        calendarId = "work",
        eventId = eventId,
        instanceStartMs = 0,
        title = title,
        startMs = Instant.parse(start).toEpochMilli(),
        endMs = Instant.parse(end).toEpochMilli(),
        allDay = false,
    )

    private class ScreenshotSource : CalendarSource {
        val calendars = listOf(DeviceCalendar("work", "工作", "tom@toptom.example"))
        @Volatile var events: List<CalendarEvent> = emptyList()
        override fun calendars(): List<DeviceCalendar> = calendars
        override fun events(calendarIds: Set<String>, fromMs: Long, untilMs: Long): List<CalendarEvent> =
            events.filter { it.calendarId in calendarIds }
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

    private class ScreenshotNetwork : NetworkMonitor {
        private val state = MutableStateFlow(true)
        override val online: Flow<Boolean> = state
        override fun isOnlineNow(): Boolean = state.value
    }

    private class ScreenshotSession(private val workspaceId: String) : SessionAccess {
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
