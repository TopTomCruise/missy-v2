package com.toptomcruise.missy.v2.ui

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.armed.ArmedStore
import com.toptomcruise.missy.v2.data.armed.ArmedUnrecordedReason
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.CalendarSource
import com.toptomcruise.missy.v2.data.calendar.DeviceCalendar
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xhdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalTestApi::class)
class ArmedUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<T1TestHostActivity>()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val source = FakeSource()
    private var api = FakeCloudApi()
    private lateinit var vault: Vault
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
            event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T06:00:00Z"),
            event("ev2", "泓宇科技・年度提案", "2026-12-18T07:00:00Z"),
        )
        vault = Vault(testDatabase(), clock, { taipei })
        val dir = TestDatabaseDirs.newDir("armed-ui-")
        cleanup += { dir.deleteRecursively() }
        api = FakeCloudApi()
        val auth = AuthRepository(api, FakeSession("ws_a"), { _, _ -> "id-token" }, "client-id")
        repository = MissyRepository(
            vault = vault,
            editor = DraftEditor(vault, api, clock, schedule = {}),
            processor = ProcessingCoordinator(
                vault = vault, api = api, uploader = SegmentUploader(api) { emptyList() },
                clock = clock, timezone = { taipei.id }, onDraftReady = {},
            ),
            clock = clock,
            appContext = context,
            connectivity = FakeNetwork(),
            workspaceId = "ws_a",
            deviceId = { "dev_test" },
            auth = auth,
            recovery = RecordingRecovery(dir, vault),
            scope = scope,
            zone = { taipei },
            calendarSource = source,
            calendarPermission = { true },
            gmailApi = api,
        )
        presenter = T1Presenter(repository, auth, context, scope, clock, zone = taipei)
        await { repository.calendar.value.catalogLoaded }
        repository.setCalendarSelected("work", true)
        await { repository.calendarSnapshot()?.events?.size == 2 }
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
    fun `設定待錄列進待錄頁，勾選移塊取消收進其他，展開可勾回`() {
        show()
        compose.onNode(hasContentDescription("設定") and hasClickAction()).performClick()
        await { presenter.ui.value.screen == T1Screen.Settings }
        compose.waitUntilAtLeastOneExists(hasTestTag("settings-armed"), 10_000)
        compose.waitForIdle()
        clickTag("settings-armed")
        await { presenter.ui.value.screen == T1Screen.Armed }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-enable"), 10_000)
        compose.waitForIdle()
        assertTrue(textExists("未啟用"))

        clickTag("armed-enable")
        await { presenter.ui.value.armed.enabled && presenter.ui.value.armed.attention.size == 2 }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-row:work|ev1|0"), 10_000)
        compose.waitForIdle()
        assertTrue(textExists("要你看一下"))
        assertTrue(textExists("今天沒有會自動錄的行程"))
        compose.onAllNodes(hasTestTag("armed-others-toggle")).assertCountEquals(0)

        clickTag("armed-row:work|ev1|0")
        await { presenter.ui.value.armed.attention.size == 1 && presenter.ui.value.armed.willRecord.size == 1 }
        compose.waitForIdle()
        compose.onAllNodes(textContains("要你看一下")).assertCountEquals(1)
        assertTrue(textExists("會自動錄"))
        compose.onAllNodes(hasTestTag("armed-others-toggle")).assertCountEquals(0)

        clickTag("armed-row:work|ev1|0")
        await { presenter.ui.value.armed.willRecord.isEmpty() && presenter.ui.value.armed.others.size == 1 }
        compose.waitForIdle()
        assertTrue(textExists("其他 1 場不錄"))
        compose.onAllNodes(hasTestTag("armed-row:work|ev1|0")).assertCountEquals(0)

        clickTag("armed-others-toggle")
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-row:work|ev1|0"), 10_000)
        compose.waitForIdle()
        clickTag("armed-row:work|ev1|0")
        await { presenter.ui.value.armed.willRecord.size == 1 && presenter.ui.value.armed.others.isEmpty() }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("armed-others-toggle")).assertCountEquals(0)
    }

    @Test
    fun `缺麥克風與通知權限依序引導，全部允許後才啟用`() {
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        repository.refreshArmed()
        var micRequests = 0
        var notifRequests = 0
        presenter.requestArmedMicrophone = { micRequests++ }
        presenter.requestArmedNotifications = { notifRequests++ }
        show()
        presenter.openArmedPage()
        await { presenter.ui.value.screen == T1Screen.Armed && presenter.ui.value.armed.blocker != null }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-permission-mic"), 10_000)
        compose.waitForIdle()
        assertEquals("沒有麥克風權限", nodeText("armed-blocked-title"))
        assertFalse(presenter.ui.value.armed.enabled)

        clickTag("armed-permission-mic")
        assertEquals(1, micRequests)
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        presenter.finishArmedPermission()
        await { presenter.ui.value.armed.blocker?.name == "NOTIFICATIONS" }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-permission-notifications"), 10_000)
        compose.waitForIdle()
        assertEquals("通知未允許", nodeText("armed-blocked-title"))

        clickTag("armed-permission-notifications")
        assertEquals(1, notifRequests)
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        presenter.finishArmedPermission()
        await { presenter.ui.value.armed.enabled }
        compose.waitForIdle()
        assertTrue(presenter.ui.value.armed.enabled)
        assertTrue(textExists("今天已啟用"))
    }

    @Test
    fun `重讀失敗到點後待錄頁顯示原因黃底提示`() {
        show()
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        source.failure = java.io.IOException("provider down")
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        kotlinx.coroutines.runBlocking { repository.onArmedAlarm(clock.now) }
        presenter.openArmedPage()
        await { presenter.ui.value.screen == T1Screen.Armed }
        compose.waitUntil(10_000) { textExists("14:00 這場沒有錄音") }
        compose.waitForIdle()
        assertTrue(textExists("行事曆沒有重新讀到，沒有用舊資料開錄。"))
        assertTrue(textExists("今天已啟用"))
    }

    @Test
    fun `系統限制後待錄頁未啟用仍顯示原因黃底提示`() {
        show()
        assertTrue(repository.enableArmed())
        repository.toggleArmedEvent("work|ev1|0", true)
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        kotlinx.coroutines.runBlocking { repository.onArmedAlarm(clock.now) }
        repository.onArmedServiceStartFailed()
        presenter.openArmedPage()
        await { presenter.ui.value.screen == T1Screen.Armed && presenter.ui.value.armed.warning?.reason == ArmedUnrecordedReason.RESTRICTED }
        compose.waitUntil(10_000) { textExists("14:00 這場沒有錄音") }
        compose.waitForIdle()
        assertFalse(presenter.ui.value.armed.enabled)
        assertTrue(textExists("手機目前不允許背景開麥克風，待錄已關閉。"))
        assertTrue(textExists("今天未啟用"))
    }

    @Test
    fun `按啟用先顯示模型判斷中骨架，結果回來才顯示三塊`() {
        val gate = CompletableDeferred<Unit>()
        api.calendarJudgementResponse = { request ->
            gate.await()
            com.toptomcruise.missy.v2.CalendarEventJudgementResponse.newBuilder().apply {
                request.eventsList.forEachIndexed { index, event ->
                    addResults(
                        com.toptomcruise.missy.v2.CalendarEventJudgementResult.newBuilder()
                            .setOccurrenceKey(event.occurrenceKey)
                            .setVerdict(
                                if (index == 0) com.toptomcruise.missy.v2.CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS
                                else com.toptomcruise.missy.v2.CalendarEventVerdict.CALENDAR_EVENT_VERDICT_UNCERTAIN,
                            )
                            .build(),
                    )
                }
            }.build()
        }
        show()
        presenter.openArmedPage()
        await { presenter.ui.value.screen == T1Screen.Armed }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-enable"), 10_000)
        compose.waitForIdle()
        clickTag("armed-enable")
        await { presenter.ui.value.armed.judging }
        compose.waitUntil(10_000) { textExists("模型正在看今天的行程") }
        compose.waitForIdle()
        compose.onAllNodes(hasTestTag("armed-row:work|ev1|0")).assertCountEquals(0)
        assertFalse(textExists("晴禾選品・五店擴點討論"))
        gate.complete(Unit)
        await { !presenter.ui.value.armed.judging && presenter.ui.value.armed.willRecord.size == 1 }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-row:work|ev1|0"), 10_000)
        compose.waitForIdle()
        assertTrue(textExists("要你看一下"))
        assertTrue(textExists("會自動錄"))
        assertFalse(textExists("其他"))
        assertFalse(textExists("模型連不上，重複行程照上次"))
    }

    @Test
    fun `模型連不上顯示 B12 一行，重複行程照上次、其他不勾`() {
        vault.putSetting(ArmedStore.KEY_SERIES, JSONObject().put("work|evRec", true).toString())
        source.events = source.events + event("evRec", "每週進度會議", "2026-12-18T07:00:00Z", recurring = true)
        repository.refreshCalendar()
        await { repository.calendarSnapshot()?.events?.size == 3 }
        api.calendarJudgementFailure = ApiException.timeout(IOException("timeout"))
        show()
        presenter.openArmedPage()
        await { presenter.ui.value.screen == T1Screen.Armed }
        compose.waitUntilAtLeastOneExists(hasTestTag("armed-enable"), 10_000)
        compose.waitForIdle()
        clickTag("armed-enable")
        await { presenter.ui.value.armed.enabled && presenter.ui.value.armed.modelOffline && !presenter.ui.value.armed.judging }
        compose.waitUntil(10_000) { textExists("模型連不上，重複行程照上次") }
        compose.waitForIdle()
        assertTrue(textExists("要你看一下"))
        assertTrue(textExists("會自動錄"))
        assertFalse(textExists("其他"))
        assertTrue(presenter.ui.value.armed.attention.none { it.checked })
        assertEquals(listOf("每週進度會議"), presenter.ui.value.armed.willRecord.map { it.title })
    }

    private fun show() {
        compose.setContent { T1App(presenter) }
        compose.waitForIdle()
    }

    private fun nodeText(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)
            .orEmpty().joinToString("") { it.text }.replace("\u2060", "").replace('\u00A0', ' ')

    private fun clickTag(tag: String) {
        compose.waitUntilAtLeastOneExists(hasTestTag(tag), 10_000)
        compose.waitForIdle()
        runCatching { compose.onNodeWithTag(tag).performScrollTo() }
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    private fun textExists(text: String): Boolean =
        compose.onAllNodes(textContains(text)).fetchSemanticsNodes().isNotEmpty()

    private fun textContains(needle: String): SemanticsMatcher =
        SemanticsMatcher("文字包含 $needle") { node ->
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                it.text.replace('\u00A0', ' ').replace("\u2060", "").contains(needle)
            }
        }

    private fun event(id: String, title: String, start: String, recurring: Boolean = false) = CalendarEvent(
        calendarId = "work",
        eventId = id,
        instanceStartMs = if (recurring) Instant.parse(start).toEpochMilli() else 0,
        title = title,
        startMs = Instant.parse(start).toEpochMilli(),
        endMs = Instant.parse(start).toEpochMilli() + 3_600_000,
        allDay = false,
        recurring = recurring,
    )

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
