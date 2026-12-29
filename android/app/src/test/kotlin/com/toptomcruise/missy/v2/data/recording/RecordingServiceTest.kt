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
        // 先放一段 65.1 秒的既有音訊，確認超過 65 秒的自動停止仍照常排處理。
        seedSessionWithSegment(vault, recordingId, 0L, 65_100L)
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
    fun `從通知列停止65秒以內_直接不留不排處理並發出復原提示`() {
        val c = newContainer(seedCalendar = false)
        val vault = vaultOf(c)
        val recordingId = "rec_short_notify_stop"
        val intent = startIntent(recordingId, "ws_a", System.currentTimeMillis() + 60_000L, armedAuto = false)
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
            await(4_000) { RecordingRuntime.live.value != null && RecorderState.capturing }
            Thread.sleep(150)
            // 模擬通知列的停止按鈕（App 不在前景也能收到 ACTION_STOP）。
            service.onStartCommand(Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_STOP), 0, 2)
            await(4_000) { !RecorderState.capturing && RecordingRuntime.shortDiscarded.value?.recordingId == recordingId }
            val event = RecordingRuntime.shortDiscarded.value!!
            assertEquals("ws_a", event.workspaceId)
            assertTrue("短錄音已寫刪除記號", vault.isRecordingDraftDeleted(recordingId))
            val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ProcessingScheduler.workName(recordingId)).get(5, TimeUnit.SECONDS)
            assertTrue("短錄音不可排進 WorkManager", work.isEmpty())
            val files = vault.segments(recordingId).map { File(it.file_path) }
            assertTrue("4 秒內原音留著好復原", files.isNotEmpty() && files.all { it.isFile })
            clock.now += 4_001L
            vault.expirePrivateDeletions(clock.now)
            assertTrue("4 秒後原音清掉", files.none { it.exists() })
            assertNull(vault.session(recordingId))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun `中斷後接著錄看全部段落加總_總長65秒以內丟掉_超過65秒留著`() {
        val c = newContainer(seedCalendar = false)
        val vault = vaultOf(c)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(buffer: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                Thread.sleep(20)
                return size
            }
        })

        // 40s + ~0.2s <= 65s -> 丟掉
        val shortResumed = "rec_resumed_short"
        seedSessionWithSegment(vault, shortResumed, 0L, 40_000L)
        val shortIntent = startIntent(shortResumed, "ws_a", System.currentTimeMillis() + 60_000L, armedAuto = false)
        val shortCtrl = Robolectric.buildService(RecordingService::class.java, shortIntent).create()
        try {
            shortCtrl.get().onStartCommand(shortIntent, 0, 1)
            await(4_000) { RecorderState.capturing && RecordingRuntime.live.value != null }
            Thread.sleep(150)
            shortCtrl.get().onStartCommand(Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_STOP), 0, 2)
            await(4_000) { !RecorderState.capturing && vault.isRecordingDraftDeleted(shortResumed) }
            val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ProcessingScheduler.workName(shortResumed)).get(5, TimeUnit.SECONDS)
            assertTrue("加總未滿 65 秒不可排處理", work.isEmpty())
        } finally {
            shortCtrl.destroy()
        }

        // 64.9s + ~0.2s > 65s -> 留著並排處理（只看最新一段會誤判成短錄音）
        val longResumed = "rec_resumed_long"
        seedSessionWithSegment(vault, longResumed, 0L, 64_950L)
        val longIntent = startIntent(longResumed, "ws_a", System.currentTimeMillis() + 60_000L, armedAuto = false)
        val longCtrl = Robolectric.buildService(RecordingService::class.java, longIntent).create()
        try {
            longCtrl.get().onStartCommand(longIntent, 0, 1)
            await(4_000) { RecorderState.capturing && RecordingRuntime.live.value != null }
            Thread.sleep(200)
            longCtrl.get().onStartCommand(Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_STOP), 0, 2)
            await(4_000) { !RecorderState.capturing && vault.session(longResumed)?.ended_at != null }
            assertFalse("加總超過 65 秒不可刪", vault.isRecordingDraftDeleted(longResumed))
            val workName = ProcessingScheduler.workName(longResumed)
            await(4_000) { WorkManager.getInstance(app).getWorkInfosForUniqueWork(workName).get(5, TimeUnit.SECONDS).isNotEmpty() }
        } finally {
            longCtrl.destroy()
        }
    }

    @Test
    fun `錄音被系統中斷不刪也不建刪除記號`() {
        val c = newContainer(seedCalendar = false)
        val vault = vaultOf(c)
        val recordingId = "rec_interrupted_keep"
        val intent = startIntent(recordingId, "ws_a", System.currentTimeMillis() + 60_000L, armedAuto = false)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(buffer: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                Thread.sleep(20)
                return size
            }
        })
        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        try {
            controller.get().onStartCommand(intent, 0, 1)
            await(4_000) { RecorderState.capturing && RecordingRuntime.live.value != null }
            Thread.sleep(150)
            controller.destroy()
            await(4_000) { !RecorderState.capturing && vault.session(recordingId)?.interrupted_at != null }
            val session = vault.session(recordingId)!!
            assertNull("中斷場次 ended_at 應為 null", session.ended_at)
            assertNotNull("中斷場次 interrupted_at 不可為 null", session.interrupted_at)
            assertFalse("中斷場次不可寫刪除記號", vault.isRecordingDraftDeleted(recordingId))
            assertNull("不可發短錄音提示", RecordingRuntime.shortDiscarded.value)
            val work = WorkManager.getInstance(app).getWorkInfosForUniqueWork(ProcessingScheduler.workName(recordingId)).get(5, TimeUnit.SECONDS)
            assertTrue("中斷場次不可排處理", work.isEmpty())
        } finally {
            runCatching { controller.destroy() }
        }
    }

    @Test
    fun `長度讀不到不算短_照常結束並排處理`() {
        val c = newContainer(seedCalendar = false)
        val vault = vaultOf(c)
        val recordingId = "rec_unreadable_len"
        val intent = startIntent(recordingId, "ws_a", System.currentTimeMillis() + 60_000L, armedAuto = false)
        ShadowAudioRecord.setSource(object : ShadowAudioRecord.AudioRecordSource {
            override fun readInShortArray(buffer: ShortArray, offset: Int, size: Int, blocking: Boolean): Int {
                Thread.sleep(10)
                return 0
            }
        })
        val controller = Robolectric.buildService(RecordingService::class.java, intent).create()
        try {
            controller.get().onStartCommand(intent, 0, 1)
            await(4_000) { RecorderState.capturing && vault.session(recordingId) != null }
            controller.get().onStartCommand(Intent(app, RecordingService::class.java).setAction(RecordingService.ACTION_STOP), 0, 2)
            await(4_000) { !RecorderState.capturing && vault.session(recordingId)?.ended_at != null }
            assertFalse("讀不到長度不可刪", vault.isRecordingDraftDeleted(recordingId))
            assertNull("讀不到長度不可發短錄音提示", RecordingRuntime.shortDiscarded.value)
            val workName = ProcessingScheduler.workName(recordingId)
            await(4_000) { WorkManager.getInstance(app).getWorkInfosForUniqueWork(workName).get(5, TimeUnit.SECONDS).isNotEmpty() }
        } finally {
            controller.destroy()
        }
    }

    private fun seedSessionWithSegment(vault: Vault, recordingId: String, startMs: Long, endMs: Long) {
        val file = File(SegmentRecorder.directoryFor(app.filesDir, recordingId), "00000.wav")
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(44))
        vault.saveSession(
            com.toptomcruise.missy.v2.data.db.Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_a",
                device_id = "dev_test",
                meeting_id = "",
                brand_id = "",
                started_at = clock.nowMs() - 120_000L,
                ended_at = null,
                duration_ms = endMs - startMs,
                segment_count = 1L,
                consent_version = 0L,
                audio_expires_at = clock.nowMs() + 86_400_000L,
                transcript_expires_at = clock.nowMs() + 86_400_000L,
                interrupted_at = clock.nowMs() - 30_000L,
            ),
        )
        vault.saveSegment(
            com.toptomcruise.missy.v2.data.db.Recording_segment(
                recording_id = recordingId,
                idx = 0L,
                start_ms = startMs,
                end_ms = endMs,
                file_path = file.absolutePath,
                local_digest = "sha256:$recordingId",
                state = RecordingService.SEGMENT_LOCAL,
                attempts = 0L,
                failure = null,
                transcribed_at = null,
                audio_removed = 0L,
            ),
        )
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
