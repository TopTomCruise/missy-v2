package com.toptomcruise.missy.v2.data.recording

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Looper
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.AccountDatabases
import com.toptomcruise.missy.v2.data.account.OpenedDatabase
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.account.legacyWorkspaceOf
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.CalendarSourceIdentity
import com.toptomcruise.missy.v2.data.calendar.CalendarStore
import com.toptomcruise.missy.v2.data.calendar.DeviceCalendar
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.platform.SurfaceOwnership
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowContentResolver

/** 票 #257 退修④：真 RecordingService 的自動停止、失敗路徑與前景被拒，不只看協調器。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class RecordingServiceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-18T05:35:00Z").toEpochMilli())
    private var container: AppContainer? = null
    private val dirs = mutableListOf<File>()

    @Before
    fun setUp() {
        RecordingRuntime.reset()
        RecorderState.capturing = false
        RecorderState.standby = false
        RecorderState.standbyWorkspaceId = null
        RecordingService.containerForTest = null
        RecordingService.audioRecordFactory = null
        ShadowAudioRecord.clearSource()
        shadowOf(app).grantPermissions(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_CALENDAR,
        )
        WorkManagerTestInitHelper.initializeTestWorkManager(
            app,
            Configuration.Builder().setExecutor(SynchronousExecutor()).setTaskExecutor(SynchronousExecutor()).build(),
        )
    }

    @After
    fun tearDown() {
        RecordingService.containerForTest = null
        RecordingService.audioRecordFactory = null
        ShadowAudioRecord.clearSource()
        val c = container
        container = null
        if (c != null) runBlocking {
            c.scope.coroutineContext[Job]?.let { job ->
                job.cancel()
                job.join()
            }
        }
        dirs.forEach { it.deleteRecursively() }
        dirs.clear()
        RecordingRuntime.reset()
        RecorderState.capturing = false
        RecorderState.standby = false
        RecorderState.standbyWorkspaceId = null
    }

    @Test
    fun `不按停止等到自動停止時間，場次正常結束並排處理`() {
        val vault = newContainer(seedCalendar = false).account!!.vault
        val recordingId = "rec_auto_stop"
        val intent = startIntent(recordingId, "ws_a", System.currentTimeMillis() + 300L, armedAuto = false)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(buffer: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                Thread.sleep(20)
                return size
            }
        })
        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        val service = controller.get()
        try {
            service.onStartCommand(intent, 0, 1)
            await(4_000) { vault.session(recordingId)?.ended_at != null && !RecorderState.capturing }
            val session = vault.session(recordingId)!!
            assertNotNull("自動停止是正常結束，ended_at 不可為 null", session.ended_at)
            assertNull("自動停止不算中斷", session.interrupted_at)
            assertFalse(RecorderState.capturing)
            val workName = ProcessingScheduler.workName(recordingId)
            await(4_000) { WorkManager.getInstance(app).getWorkInfosForUniqueWork(workName).get(5, TimeUnit.SECONDS).isNotEmpty() }
            val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork(workName).get(5, TimeUnit.SECONDS)
            assertEquals("自動停止後要排處理", 1, work.size)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `AudioRecord 啟動失敗發未錄通知並關閉待錄`() {
        val c = newContainer(seedCalendar = true)
        val intent = triggerArmedAlarm(c)
        RecordingService.audioRecordFactory = { minBuffer -> StuckAudioRecord(minBuffer) }

        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        val service = controller.get()
        try {
            service.onStartCommand(intent, 0, 1)
            await(4_000) { notificationTitled("這次沒有錄音") != null && !c.account!!.repository.armedActiveForService(clock.now) }
            val notification = notificationTitled("這次沒有錄音")!!
            assertTrue(notification.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("不允許背景開麥克風"))
            assertFalse(c.account!!.repository.armedActiveForService(clock.now))
            assertNull(vaultOf(c).setting(com.toptomcruise.missy.v2.data.armed.ArmedStore.KEY_UNTIL))
            assertNull("AudioRecord 啟動失敗不可留下未結束場次", vaultOf(c).interruptedSession())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `AudioRecord 建立失敗也發未錄通知並關閉待錄`() {
        val c = newContainer(seedCalendar = true)
        val intent = triggerArmedAlarm(c)
        RecordingService.audioRecordFactory = { throw IllegalStateException("mic unavailable") }

        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        val service = controller.get()
        try {
            service.onStartCommand(intent, 0, 1)
            await(4_000) { notificationTitled("這次沒有錄音") != null && !c.account!!.repository.armedActiveForService(clock.now) }
            assertTrue(notificationTitled("這次沒有錄音")!!.extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("不允許背景開麥克風"))
            assertFalse(c.account!!.repository.armedActiveForService(clock.now))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun reviewMicFailureNoPhantomSession() {
        val c = newContainer(seedCalendar = true)
        val intent = triggerArmedAlarm(c)
        val recordingId = intent.getStringExtra(RecordingService.EXTRA_RECORDING_ID).orEmpty()
        RecordingService.audioRecordFactory = { throw IllegalStateException("mic busy") }
        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        val service = controller.get()
        try {
            service.onStartCommand(intent, 0, 1)
            await(4_000) { notificationTitled("這次沒有錄音") != null && !RecorderState.capturing }
            assertNull("開麥失敗不可留下未結束場次", vaultOf(c).interruptedSession())
            assertNull("開麥失敗不可建立場次", vaultOf(c).session(recordingId))
            assertFalse(RecorderState.capturing)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun reviewDisableBeforeServiceDelivery() {
        val c = newContainer(seedCalendar = true)
        val repo = c.account!!.repository
        val intent = triggerArmedAlarm(c)
        repo.disableArmed(clock.now)
        assertFalse(repo.armedActiveForService(clock.now))
        val micOpened = java.util.concurrent.CountDownLatch(1)
        RecordingService.audioRecordFactory = { minBuffer -> micOpened.countDown(); StuckAudioRecord(minBuffer) }
        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        val service = controller.get()
        try {
            service.onStartCommand(intent, 0, 1)
            assertFalse("停用後服務收到 ACTION_START 不可再要求開麥", micOpened.await(300, TimeUnit.MILLISECONDS))
            val recordingId = intent.getStringExtra(RecordingService.EXTRA_RECORDING_ID).orEmpty()
            assertNull("停用後不可建立場次", vaultOf(c).session(recordingId))
            await(2_000) { notificationTitled("這次沒有錄音") != null }
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `前景啟動被拒前不建立錄音場次`() {
        val c = newContainer(seedCalendar = true)
        val intent = triggerArmedAlarm(c)
        val recordingId = intent.getStringExtra(RecordingService.EXTRA_RECORDING_ID).orEmpty()
        val vault = vaultOf(c)
        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        val service = controller.get()
        try {
            shadowOf(service).setThrowInStartForeground(RuntimeException("background start refused"))
            service.onStartCommand(intent, 0, 1)
            assertNull("前景被拒前不可先建立未結束場次", vault.session(recordingId))
            assertNull("前景被拒前不可留下未結束場次", vault.interruptedSession())
            assertFalse(RecorderState.capturing)
            assertTrue(RecordingRuntime.errorFor("ws_a").value.orEmpty().contains("不允許背景開麥克風"))
        } finally {
            controller.destroy()
        }
    }

    private fun triggerArmedAlarm(c: AppContainer): Intent {
        val repo = c.account!!.repository
        await { repo.calendar.value.catalogLoaded && repo.calendarSnapshot()?.events?.size == 1 }
        assertTrue(repo.enableArmed())
        drainServices()
        assertEquals("晴禾選品・五店擴點討論", repo.toggleArmedEvent("1|1|0", true))
        clock.now = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
        runBlocking { repo.onArmedAlarm(clock.now) }
        val started = drainServices().singleOrNull { it.action == RecordingService.ACTION_START }
        assertNotNull("到點應送開錄 Intent", started)
        return started!!
    }

    private fun startIntent(recordingId: String, workspaceId: String, stopAt: Long, armedAuto: Boolean): Intent =
        Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_START)
            .putExtra(RecordingService.EXTRA_RECORDING_ID, recordingId)
            .putExtra(RecordingService.EXTRA_WORKSPACE_ID, workspaceId)
            .putExtra(RecordingService.EXTRA_MEETING_ID, "")
            .putExtra(RecordingService.EXTRA_BRAND_ID, "")
            .putExtra(RecordingService.EXTRA_CONSENT_VERSION, 0)
            .putExtra(RecordingService.EXTRA_AUTO_STOP_AT_MS, stopAt)
            .putExtra(RecordingService.EXTRA_ARMED_AUTO, armedAuto)

    private fun newContainer(seedCalendar: Boolean): AppContainer {
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, FakeCalendarProvider())
        val database = testDatabase()
        val seedVault = Vault(database, clock, { taipei })
        if (seedCalendar) {
            val start = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
            val event = CalendarEvent("1", "1", 0, "晴禾選品・五店擴點討論", start, start + 3_600_000, false)
            CalendarStore(seedVault).saveSuccess(
                selected = mapOf("1" to CalendarSourceIdentity("tom@test.invalid", "com.google", "tom@test.invalid")),
                catalog = listOf(DeviceCalendar("1", "工作", "tom@test.invalid", "com.google", "tom@test.invalid")),
                events = listOf(event),
                nowMs = clock.now,
            )
        }
        val dir = TestDatabaseDirs.newDir("recording-service-").also { dirs += it }
        val api = FakeCloudApi()
        val opened = OpenedDatabase(database) {}
        val built = AppContainer(
            context = app,
            session = FakeSession("ws_a"),
            authApi = api,
            apiFor = { _, _, _ -> api },
            openDatabase = { opened },
            openExistingDatabase = { opened },
            accountFiles = AccountDatabases(app.getSharedPreferences("svc_accounts_${System.nanoTime()}", Context.MODE_PRIVATE), dir, ::legacyWorkspaceOf),
            scheduleFlush = {},
            wakeSync = {},
            googleToken = { _, token -> token },
            clock = clock,
            zone = { taipei },
            surfaceOwnership = SurfaceOwnership(app.getSharedPreferences("svc_surfaces_${System.nanoTime()}", Context.MODE_PRIVATE)),
        )
        container = built
        RecordingService.containerForTest = { built }
        assertNotNull("測試帳號應就緒", built.account)
        return built
    }

    private fun vaultOf(c: AppContainer): Vault = c.account!!.vault

    private fun notificationTitled(title: String): Notification? =
        shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.firstOrNull {
            it.extras.getString(Notification.EXTRA_TITLE) == title
        }

    private fun drainServices(): List<Intent> {
        val shadow = shadowOf(app)
        val out = mutableListOf<Intent>()
        while (true) {
            val next = shadow.nextStartedService ?: break
            out += next
        }
        return out
    }

    private fun await(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("等候條件逾時", predicate())
    }

    private class StuckAudioRecord(minBuffer: Int) : AudioRecord(
        MediaRecorder.AudioSource.MIC,
        WavSegmentWriter.SAMPLE_RATE,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT,
        minBuffer,
    ) {
        override fun startRecording() = Unit
        override fun getRecordingState(): Int = RECORDSTATE_STOPPED
        override fun stop() = Unit
        override fun release() = Unit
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

    private class FakeCalendarProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val cols = projection ?: emptyArray()
            val cursor = MatrixCursor(cols)
            val start = Instant.parse("2026-12-18T06:00:00Z").toEpochMilli()
            when {
                uri == CalendarContract.Calendars.CONTENT_URI -> cursor.addRow(
                    cols.map { col ->
                        when (col) {
                            CalendarContract.Calendars._ID -> 1L
                            CalendarContract.Calendars.ACCOUNT_NAME -> "tom@test.invalid"
                            CalendarContract.Calendars.ACCOUNT_TYPE -> "com.google"
                            CalendarContract.Calendars.OWNER_ACCOUNT -> "tom@test.invalid"
                            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME -> "工作"
                            else -> null
                        }
                    }.toTypedArray(),
                )
                uri.toString().startsWith(CalendarContract.Instances.CONTENT_URI.toString()) -> cursor.addRow(
                    cols.map { col ->
                        when (col) {
                            CalendarContract.Instances.EVENT_ID -> 1L
                            CalendarContract.Instances.CALENDAR_ID -> 1L
                            CalendarContract.Instances.BEGIN -> start
                            CalendarContract.Instances.END -> start + 3_600_000
                            CalendarContract.Instances.TITLE -> "晴禾選品・五店擴點討論"
                            CalendarContract.Instances.ALL_DAY -> 0
                            CalendarContract.Instances.STATUS -> 0
                            CalendarContract.Instances.SELF_ATTENDEE_STATUS -> 1
                            CalendarContract.Events.DELETED -> 0
                            else -> null
                        }
                    }.toTypedArray(),
                )
                else -> Unit
            }
            return cursor
        }
    }
}
