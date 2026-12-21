package com.toptomcruise.missy.v2.data.armed

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.CalendarEventJudgementEvent
import com.toptomcruise.missy.v2.CalendarEventJudgementRequest
import com.toptomcruise.missy.v2.CalendarEventJudgementResponse
import com.toptomcruise.missy.v2.CalendarEventJudgementResult
import com.toptomcruise.missy.v2.CalendarEventVerdict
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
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

/** 票 #258：真的 Vault／Repository／行事曆協調器＋FakeCloudApi 的完整待錄判斷流程。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ArmedJudgementRepositoryTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli()) // 台北 13:35
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val cleanup = mutableListOf<() -> Unit>()
    private val source = FakeSource()
    private var api = FakeCloudApi()
    private lateinit var vault: Vault
    private lateinit var repository: MissyRepository

    private val bizTitle = "晴禾選品・五店擴點討論"
    private val maybeTitle = "采盟實業・合作洽談"
    private val noTitle = "晚間聚餐"
    private val recTitle = "每週進度會議"

    private fun event(id: String, title: String, start: String, end: String, recurring: Boolean = false) = CalendarEvent(
        calendarId = "work", eventId = id, instanceStartMs = if (recurring) Instant.parse(start).toEpochMilli() else 0L,
        title = title, startMs = Instant.parse(start).toEpochMilli(), endMs = Instant.parse(end).toEpochMilli(),
        allDay = false, recurring = recurring,
    )

    private fun responseFor(
        request: CalendarEventJudgementRequest,
        verdictAt: (CalendarEventJudgementEvent) -> CalendarEventVerdict,
    ): CalendarEventJudgementResponse = CalendarEventJudgementResponse.newBuilder().apply {
        request.eventsList.forEach { event ->
            addResults(
                CalendarEventJudgementResult.newBuilder()
                    .setOccurrenceKey(event.occurrenceKey).setVerdict(verdictAt(event)).build(),
            )
        }
    }.build()

    @Before
    fun setUp() {
        RecordingRuntime.reset(); RecorderState.capturing = false; RecorderState.standby = false; RecorderState.standbyWorkspaceId = null
        ShadowLog.clear()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        source.events = listOf(
            event("ev1", bizTitle, "2026-12-18T06:00:00Z", "2026-12-18T07:00:00Z"),
            event("ev4", recTitle, "2026-12-18T07:00:00Z", "2026-12-18T07:30:00Z", recurring = true),
            event("ev2", maybeTitle, "2026-12-18T07:45:00Z", "2026-12-18T08:15:00Z"),
            event("ev3", noTitle, "2026-12-18T11:00:00Z", "2026-12-18T12:00:00Z"),
        )
        vault = Vault(testDatabase(), clock, { taipei })
        vault.putSetting(ArmedStore.KEY_SERIES, JSONObject().put("work|ev4", true).toString())
        repository = newRepo(vault, source, api)
        awaitCalendarReady(repository)
        repository.setCalendarSelected("work", true)
        await { repository.calendarSnapshot()?.events?.size == 4 }
    }

    @After
    fun tearDown() {
        scope.cancel(); cleanup.forEach { it() }; cleanup.clear()
        RecordingRuntime.reset(); RecorderState.capturing = false; RecorderState.standby = false; RecorderState.standbyWorkspaceId = null
    }

    @Test
    fun `從啟用送判斷分到三塊，Tom 改一場，下一次請求帶上這筆例子`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        var call = 0
        api.calendarJudgementResponse = { request ->
            call++
            if (call == 1) {
                gate.await()
                responseFor(request) { event ->
                    when (event.title) {
                        bizTitle -> CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS
                        noTitle -> CalendarEventVerdict.CALENDAR_EVENT_VERDICT_NOT_BUSINESS
                        else -> CalendarEventVerdict.CALENDAR_EVENT_VERDICT_UNCERTAIN
                    }
                }
            } else {
                responseFor(request) { CalendarEventVerdict.CALENDAR_EVENT_VERDICT_UNCERTAIN }
            }
        }
        assertTrue(repository.enableArmed())
        val judging = repository.armedPage()
        assertTrue(judging.enabled && judging.judging)
        assertTrue(judging.attention.isEmpty() && judging.willRecord.isEmpty() && judging.others.isEmpty())
        await { api.calendarJudgementCalls.size == 1 }
        val firstRequest = api.calendarJudgementCalls.single().request
        assertEquals(listOf(bizTitle, maybeTitle, noTitle), firstRequest.eventsList.map { it.title })
        assertTrue("已有上次選擇的重複行程不送", firstRequest.eventsList.none { it.title == recTitle })
        assertEquals(0, firstRequest.examplesCount)
        assertEquals(Instant.parse("2026-12-18T06:00:00Z").toEpochMilli(), firstRequest.eventsList.first().startMs)
        assertEquals(Instant.parse("2026-12-18T07:00:00Z").toEpochMilli(), firstRequest.eventsList.first().endMs)

        gate.complete(Unit)
        await { !repository.armedPage().judging && repository.armedPage().willRecord.size == 2 }
        var page = repository.armedPage()
        assertEquals(listOf(bizTitle, recTitle), page.willRecord.map { it.title })
        assertEquals(listOf(maybeTitle), page.attention.map { it.title })
        assertEquals(listOf(noTitle), page.others.map { it.title })
        assertFalse(page.modelOffline)

        // Tom 把「要你看一下」的那場勾起來：立刻移到會自動錄，並成為例子。
        val maybeKey = source.events.first { it.title == maybeTitle }.let { "work|${it.eventId}|0" }
        assertEquals(maybeTitle, repository.toggleArmedEvent(maybeKey, true))
        page = repository.armedPage()
        assertEquals(listOf(bizTitle, recTitle, maybeTitle), page.willRecord.map { it.title }.sortedBy { title ->
            source.events.first { it.title == title }.startMs
        })
        assertTrue(page.attention.isEmpty())

        // 隔天重新啟用：這次請求要帶上 Tom 最近改的選擇當例子，只有今天的新行程被送。
        clock.now = Instant.parse("2026-12-19T01:00:00Z").toEpochMilli() // 台北 09:00
        source.events = listOf(event("ev9", "泓宇科技・年度提案", "2026-12-19T02:00:00Z", "2026-12-19T03:00:00Z"))
        repository.refreshCalendar()
        await { repository.calendarSnapshot()?.events?.singleOrNull()?.title == "泓宇科技・年度提案" }
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 2 }
        val secondRequest = api.calendarJudgementCalls[1].request
        assertEquals(listOf("泓宇科技・年度提案"), secondRequest.eventsList.map { it.title })
        assertEquals(listOf(maybeTitle), secondRequest.examplesList.map { it.title })
        assertTrue(secondRequest.examplesList.single().record)
        await { !repository.armedPage().judging }
        assertEquals(2, call)
        // 日誌只記結果類別，不記任何行程標題。
        val logs = ShadowLog.getLogs().map { "${it.tag} ${it.msg.orEmpty()}" }
        for (title in listOf(bizTitle, maybeTitle, noTitle, recTitle, "泓宇科技・年度提案")) {
            assertTrue("日誌不得記標題 $title", logs.none { it.contains(title) })
        }
    }

    @Test
    fun `模型失敗時重複行程照上次，其他放要你看一下不勾，當天重啟再試一次`() = runBlocking {
        var calls = 0
        api.calendarJudgementResponse = { request ->
            calls++
            if (calls == 1) throw ApiException.timeout(IOException("timeout"))
            responseFor(request) { CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS }
        }
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 1 && !repository.armedPage().judging }
        var page = repository.armedPage()
        assertTrue(page.enabled)
        assertTrue(page.modelOffline)
        assertEquals(listOf(recTitle), page.willRecord.map { it.title })
        assertEquals(listOf(bizTitle, maybeTitle, noTitle), page.attention.map { it.title })
        assertTrue(page.attention.none { it.checked })
        assertTrue(page.others.isEmpty())

        // 離線不算已判斷：同一天停用再啟用會再試一次，成功後才寫入結果並標記當天已判斷。
        repository.disableArmed()
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 2 && !repository.armedPage().judging }
        page = repository.armedPage()
        assertFalse(page.modelOffline)
        assertEquals(listOf(bizTitle, recTitle, maybeTitle, noTitle), page.willRecord.map { it.title }.sortedBy { title ->
            source.events.first { it.title == title }.startMs
        })
    }

    @Test
    fun `雲端回錯誤（包含沒設金鑰 500 或模型內容不合法 502）照模型連不上處理`() = runBlocking {
        api.calendarJudgementFailure = ApiException("internal", 500, "伺服器設定錯誤：GEMINI_API_KEY 未設定")
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 1 && !repository.armedPage().judging }
        var page = repository.armedPage()
        assertTrue(page.modelOffline)
        assertEquals(listOf(recTitle), page.willRecord.map { it.title })
        assertEquals(listOf(bizTitle, maybeTitle, noTitle), page.attention.map { it.title })
        repository.disableArmed()

        api.calendarJudgementFailure = ApiException("upstream_unavailable", 502, "模型回應格式不正確")
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 2 && !repository.armedPage().judging }
        page = repository.armedPage()
        assertTrue(page.modelOffline)
        assertEquals(listOf(bizTitle, maybeTitle, noTitle), page.attention.map { it.title })
        assertTrue(page.attention.none { it.checked })
    }

    @Test
    fun `今天沒有要判斷的行程就不呼叫雲端`() = runBlocking {
        source.events = listOf(event("ev4", recTitle, "2026-12-18T07:00:00Z", "2026-12-18T07:30:00Z", recurring = true))
        repository.refreshCalendar()
        await { repository.calendarSnapshot()?.events?.size == 1 }
        assertTrue(repository.enableArmed())
        await { repository.armedPage().enabled }
        Thread.sleep(100)
        assertTrue(api.calendarJudgementCalls.isEmpty())
        assertFalse(repository.armedPage().judging)
        assertEquals(listOf(recTitle), repository.armedPage().willRecord.map { it.title })
    }

    @Test
    fun `換帳號或登出時在途結果作廢，不寫進原帳號或新帳號`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        api.calendarJudgementResponse = { request ->
            gate.await()
            responseFor(request) { CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS }
        }
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 1 }
        repository.disarmArmedForAccountChange()
        gate.complete(Unit)
        Thread.sleep(100)
        assertTrue(vault.setting(ArmedStore.KEY_CHOICES).orEmpty().isEmpty())
        assertNull(vault.setting(ArmedStore.KEY_JUDGED_DAY))
        assertFalse(repository.armedPage().enabled)

        val otherVault = Vault(testDatabase(), clock, { taipei })
        val otherApi = FakeCloudApi()
        val otherSource = FakeSource().apply { events = listOf(event("other", "別的帳號", "2026-12-18T06:00:00Z", "2026-12-18T07:00:00Z")) }
        val otherRepo = newRepo(otherVault, otherSource, otherApi)
        awaitCalendarReady(otherRepo)
        otherRepo.setCalendarSelected("work", true)
        await { otherRepo.calendarSnapshot()?.events?.size == 1 }
        assertFalse(otherRepo.armedPage().enabled)
        assertTrue(otherVault.setting(ArmedStore.KEY_CHOICES).orEmpty().isEmpty())
        assertTrue(otherRepo.armedPage().attention.isEmpty())
    }

    @Test
    fun `停用再啟用要取消舊請求，新判斷不排在舊請求後面也不超過總期限`() = runBlocking {
        var call = 0
        api.calendarJudgementResponse = { request ->
            call++
            if (call == 1) {
                delay(11_000)
                responseFor(request) { CalendarEventVerdict.CALENDAR_EVENT_VERDICT_UNCERTAIN }
            } else {
                responseFor(request) { CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS }
            }
        }
        val started = System.nanoTime()
        assertTrue(repository.enableArmed())
        await { api.calendarJudgementCalls.size == 1 }
        repository.disableArmed()
        assertTrue(repository.enableArmed())
        withTimeout(2_000) {
            while (api.calendarJudgementCalls.size < 2 || repository.armedPage().judging) {
                shadowOf(Looper.getMainLooper()).idle()
                delay(10)
            }
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        assertTrue("新判斷排在舊的 11 秒請求後面：${elapsedMs}ms", elapsedMs < 2_000)
        assertTrue("同一時間最多一個判斷在途", api.calendarJudgementMaxActive <= 1)
        assertEquals(listOf(recTitle, bizTitle, maybeTitle, noTitle).sorted(), repository.armedPage().willRecord.map { it.title }.sorted())
    }

    private fun newRepo(v: Vault, cal: CalendarSource, cloud: FakeCloudApi): MissyRepository {
        val dir = TestDatabaseDirs.newDir("armed-judge-repo-")
        cleanup += { dir.deleteRecursively() }
        val auth = AuthRepository(cloud, FakeSession("ws_a"), { _, _ -> "id-token" }, "client-id")
        return MissyRepository(
            vault = v,
            editor = DraftEditor(v, cloud, clock, schedule = {}),
            processor = ProcessingCoordinator(
                vault = v, api = cloud, uploader = SegmentUploader(cloud) { emptyList() },
                clock = clock, timezone = { taipei.id }, onDraftReady = {},
            ),
            clock = clock, appContext = context, connectivity = FakeNetwork(), workspaceId = "ws_a",
            deviceId = { "dev_test" }, auth = auth, recovery = RecordingRecovery(dir, v),
            scope = scope, zone = { taipei }, surfaces = null,
            gmailApi = cloud, calendarSource = cal, calendarPermission = { true },
            storageAvailableBytes = { Long.MAX_VALUE / 4 },
        )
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
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("等候條件逾時", predicate())
    }

    private class FakeSource : CalendarSource {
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
        override fun save(session: SessionPair) { current = session; expired = false }
        override fun clear() { current = null }
        override fun markExpired() { expired = true }
        override fun expired(): Boolean = expired
    }
}
