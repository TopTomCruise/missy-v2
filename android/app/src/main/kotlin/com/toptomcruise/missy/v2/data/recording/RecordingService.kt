package com.toptomcruise.missy.v2.data.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.armed.ArmedStopRules
import com.toptomcruise.missy.v2.data.db.beginShortRecordingDeletion
import com.toptomcruise.missy.v2.data.db.forceExpireSilentRecordingDeletion
import com.toptomcruise.missy.v2.data.db.isShortRecordingDuration
import com.toptomcruise.missy.v2.data.db.recordedDurationMs
import com.toptomcruise.missy.v2.data.platform.ArmedNotifier
import com.toptomcruise.missy.v2.data.state.discardShortRecording
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 前景收音：每 10 分鐘存一段到 app 沙盒，並保留 isClientSilenced 麥克風被搶告警。
 * 錄音中不上傳；停止後才把段落排進 WorkManager（B1／B3、recording.proto）。
 */
class RecordingService : Service() {
    private val container: AppContainer get() = containerForTest?.invoke(this) ?: (application as com.toptomcruise.missy.v2.MissyApp).container
    private val stopRequested = MutableStateFlow(false)
    private var captureThread: Thread? = null
    // capture thread 與 main thread（AudioRecordingCallback／onDestroy）都會碰這些欄位：
    // 用 @Volatile 保證看得到最新值，避免 silencedSince 之類的狀態卡在舊快照。
    @Volatile private var recorder: SegmentRecorder? = null
    @Volatile private var audioRecord: AudioRecord? = null
    private var audioManager: AudioManager? = null
    private var recordingCallback: AudioManager.AudioRecordingCallback? = null
    @Volatile private var silencedSince: Long? = null
    @Volatile private var autoStopAt = 0L
    @Volatile private var requestedAutoStopAt = 0L
    @Volatile private var armedAuto = false
    @Volatile private var startedAt = 0L
    @Volatile private var recordingId = ""
    @Volatile private var workspaceId = ""
    /** 這一場從頭到尾屬於開始錄音的那個帳號：收尾也只寫回它，不再讀「目前帳號」。 */
    @Volatile private var sessionVault: com.toptomcruise.missy.v2.data.db.Vault? = null
    private var meetingId = ""
    private var brandId = ""
    private var consentVersion = 0
    private val recentLevels = ArrayDeque<Float>()
    // ArrayDeque 只能在 capture thread 改；main thread 讀這份不可變快照，避免同時走訪。
    @Volatile private var levelsSnapshot: List<Float> = emptyList()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ARM -> {
                val account = container.account
                if (account == null || !account.repository.armedActiveForService()) { stopSelf(); return START_NOT_STICKY }
                RecorderState.standby = true; RecorderState.standbyWorkspaceId = account.workspaceId
                if (!RecorderState.capturing) showStandby()
                return START_NOT_STICKY
            }
            ACTION_DISARM -> {
                RecorderState.standby = false; RecorderState.standbyWorkspaceId = null
                if (!RecorderState.capturing) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                return START_STICKY
            }
            ACTION_EXTEND -> {
                autoStopAt = ArmedStopRules.extend(autoStopAt, startedAt, armedAuto)
                publishLive(0f)
                return START_STICKY
            }
            ACTION_STOP -> {
                stopRequested.value = true
                return START_STICKY
            }
        }
        if (RecorderState.capturing) return START_STICKY
        val start = intent ?: return START_NOT_STICKY
        recordingId = start.getStringExtra(EXTRA_RECORDING_ID).orEmpty()
        workspaceId = start.getStringExtra(EXTRA_WORKSPACE_ID).orEmpty()
        meetingId = start.getStringExtra(EXTRA_MEETING_ID).orEmpty()
        brandId = start.getStringExtra(EXTRA_BRAND_ID).orEmpty()
        consentVersion = start.getIntExtra(EXTRA_CONSENT_VERSION, 0)
        armedAuto = start.getBooleanExtra(EXTRA_ARMED_AUTO, false)
        requestedAutoStopAt = start.getLongExtra(EXTRA_AUTO_STOP_AT_MS, 0L)
        if (recordingId.isEmpty() || workspaceId.isEmpty()) {
            RecordingRuntime.fail(workspaceId, "缺少錄音場次")
            stopSelf()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            // A3：權限被拒時由畫面引導去系統設定；服務不假裝開始錄音。
            if (armedAuto) notifyArmedServiceFailed()
            RecordingRuntime.fail(workspaceId, "沒有麥克風權限")
            stopSelf()
            return START_NOT_STICKY
        }
        // 場次與行程標籤寫進當初開始它的那個帳號那一組；現在不是它或已登出就不錄、不寫。
        val account = container.account
        if (account == null || account.workspaceId != workspaceId) {
            RecordingRuntime.fail(workspaceId, "先停止錄音，再換帳號")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundWithType()) { if (armedAuto) notifyArmedServiceFailed(); RecordingRuntime.fail(workspaceId, "手機目前不允許背景開麥克風"); stopSelf(); return START_NOT_STICKY }
        if (armedAuto && !account.repository.armedAutoGate(meetingId)) { account.repository.onArmedAutoRejected(meetingId); stopSelf(); return START_NOT_STICKY }
        stopRequested.value = false
        RecorderState.capturing = true
        RecorderState.workspaceId = workspaceId
        startCapture(); return START_STICKY
    }

    private fun startForegroundWithType(): Boolean {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "錄音", NotificationManager.IMPORTANCE_LOW).apply { description = "錄音中"; setShowBadge(false) })
        return try { startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE); true }
        catch (e: RuntimeException) { Log.w(TAG, "foreground start refused: ${e.javaClass.simpleName}"); false }
    }

    private fun showStandby() {
        RecorderState.standby = true
        try { startForeground(NOTIFICATION_ID, ArmedNotifier.standbyNotification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
        catch (e: RuntimeException) { Log.w(TAG, "standby start refused: ${e.javaClass.simpleName}"); RecorderState.standby = false; RecorderState.standbyWorkspaceId = null; container.account?.repository?.onArmedServiceStartFailed(); stopSelf() }
    }

    private fun notifyArmedServiceFailed() { val data = container.account ?: return; if (data.workspaceId == workspaceId) data.repository.onArmedServiceStartFailed() }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Missy 正在聽")
            .setContentText("原音只存這支手機")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止", stop).build())
            .build()
    }

    private fun startCapture() { captureThread = Thread({ captureLoop() }, "missy-capture").also { it.start() } }

    private fun beginSession(): Boolean {
        if (stopRequested.value) return false
        val account = container.account ?: return false
        if (account.workspaceId != workspaceId) return false
        val started = RecordingStart.beginAuthorized(account.workspaceId, account.vault, workspaceId, recordingId, container.deviceId, meetingId, brandId, consentVersion, System.currentTimeMillis()) ?: return false
        sessionVault = started.vault; startedAt = started.session.started_at
        autoStopAt = if (requestedAutoStopAt > 0) requestedAutoStopAt else startedAt + ArmedStopRules.MANUAL_MS
        val vault = started.vault
        val firstIndex = (vault.segments(recordingId).maxOfOrNull { it.idx }?.plus(1) ?: 0L).toInt()
        val recorder = SegmentRecorder(SegmentRecorder.directoryFor(filesDir, recordingId)) { segment ->
            // 段落一關檔就落庫；之後上傳只讀這裡，不依賴行程記憶體。
            vault.saveSegment(
                com.toptomcruise.missy.v2.data.db.Recording_segment(
                    recording_id = recordingId,
                    idx = segment.index.toLong(),
                    start_ms = segment.startMs,
                    end_ms = segment.endMs,
                    file_path = segment.file.absolutePath,
                    local_digest = segment.digest,
                    state = SEGMENT_LOCAL,
                    attempts = 0,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0,
                ),
            )
            publishLive(0f)
        }
        this.recorder = recorder
        recorder.start(recordingId, firstIndex)
        // 從狀態開放這一場的 publish；B4 沿用同一個 recordingId 時也會重新開放。
        RecordingRuntime.begin(recordingId)
        registerSilenceMonitor()
        return true
    }

    private fun captureLoop() {
        val bufferFrames = WavSegmentWriter.SAMPLE_RATE / 20
        val buffer = ShortArray(bufferFrames)
        val minBuffer = max(
            AudioRecord.getMinBufferSize(WavSegmentWriter.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            bufferFrames * 4,
        )
        val record = try {
            @Suppress("MissingPermission")
            audioRecordFactory?.invoke(minBuffer) ?: AudioRecord(MediaRecorder.AudioSource.MIC, WavSegmentWriter.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuffer)
        } catch (failure: Throwable) {
            failCapture("麥克風打不開")
            finishRecording(interrupted = true)
            return
        }
        audioRecord = record
        var autoStopped = false
        var failureMessage: String? = null
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw IllegalStateException("microphone not recording")
            if (!beginSession()) { failureMessage = "先停止錄音，再換帳號"; throw IllegalStateException(failureMessage) }
            while (!stopRequested.value && System.currentTimeMillis() < autoStopAt) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) continue
                recorder?.write(buffer, 0, read)
                recentLevels.addLast(level(buffer, read))
                if (recentLevels.size > RecordingRuntime.LEVEL_BARS) recentLevels.removeFirst()
                levelsSnapshot = recentLevels.toList()
                publishLive(recentLevels.lastOrNull() ?: 0f)
            }
            autoStopped = !stopRequested.value && System.currentTimeMillis() >= autoStopAt
        } catch (failure: Throwable) {
            Log.w(TAG, "收音中斷", failure)
            failCapture(failureMessage ?: "收音中斷")
        } finally {
            runCatching { record.stop() }
            runCatching { record.release() }
            audioRecord = null
            finishRecording(interrupted = !stopRequested.value && !autoStopped)
        }
    }

    private fun failCapture(message: String) { RecordingRuntime.fail(workspaceId, message); if (armedAuto) notifyArmedServiceFailed() }

    private fun level(samples: ShortArray, count: Int): Float {
        var sum = 0.0
        for (index in 0 until count) {
            val value = samples[index] / 32768.0
            sum += value * value
        }
        val rms = sqrt(sum / count)
        // -60dB～0dB 映射成 0～1；太安靜也留一條細線，波形才有反應。
        return max(0.0, minOf(1.0, (20 * log10(max(rms, 1e-6)) + 60) / 60)).toFloat()
    }

    private fun publishLive(latestLevel: Float) {
        val elapsed = if (startedAt == 0L) 0 else System.currentTimeMillis() - startedAt
        RecordingRuntime.publish(
            RecordingRuntime.Live(
                recordingId = recordingId,
                workspaceId = workspaceId,
                startedAtMs = startedAt,
                elapsedMs = elapsed,
                segmentsSaved = recorder?.segmentsSaved ?: 0,
                silencedSinceMs = silencedSince,
                levels = levelsSnapshot,
                autoStopAtMs = autoStopAt,
            ),
        )
    }

    @Synchronized
    private fun finishRecording(interrupted: Boolean) {
        val recorder = this.recorder
        this.recorder = null
        if (recorder != null) {
            runCatching { recorder.finish() }
            val wallDuration = if (startedAt == 0L) 0 else System.currentTimeMillis() - startedAt
            val vault = sessionVault
            if (vault != null) {
                val segments = vault.segments(recordingId)
                val recordedMs = recordedDurationMs(segments)
                val now = System.currentTimeMillis()
                // 票 #547：正常停止（含待錄／自動停止）且實際長度 65 秒以內就直接不留、不排上傳。
                // 被系統中斷、長度讀不到（0）或超過 65 秒一律照舊。
                val discarded = if (!interrupted && isShortRecordingDuration(recordedMs)) {
                    val account = container.account?.takeIf { it.vault === vault }
                    if (account != null) {
                        account.repository.discardShortRecording(recordingId)?.let {
                            RecordingRuntime.reportShortDiscarded(it)
                            true
                        } ?: false
                    } else {
                        val token = "short-bg:$recordingId:$now"
                        val created = vault.beginShortRecordingDeletion(recordingId, now, token, now)
                        if (created) vault.forceExpireSilentRecordingDeletion(token)
                        created
                    }
                } else {
                    false
                }
                if (!discarded) {
                    vault.finishSession(
                        recordingId = recordingId,
                        endedAt = if (interrupted) null else now,
                        durationMs = if (recordedMs > 0L) recordedMs else wallDuration,
                        segmentCount = segments.size,
                        interruptedAt = if (interrupted) now else null,
                    )
                    if (!interrupted) ProcessingScheduler.enqueue(this, workspaceId, recordingId)
                }
            }
        }
        unregisterSilenceMonitor()
        RecordingRuntime.end(recordingId)
        RecorderState.capturing = false
        RecorderState.workspaceId = null
        sessionVault = null
        // 連著開會：前一場停錄後立刻重算，下一場還沒開始就會補響會前提醒。
        container.requestReminderReschedule()
        if (RecorderState.standby && container.account?.repository?.armedActiveForService() == true) showStandby()
        else { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
    }

    private fun registerSilenceMonitor() {
        val manager = getSystemService(AudioManager::class.java) ?: return
        audioManager = manager
        val callback = object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) {
                // B2：其他 App 搶走麥克風時，系統把 isClientSilenced 設為 true；照錄，只提醒。
                val silenced = configs.any { it.isClientSilenced }
                silencedSince = if (silenced) (silencedSince ?: System.currentTimeMillis()) else null
                publishLive(0f)
            }
        }
        recordingCallback = callback
        manager.registerAudioRecordingCallback(callback, Handler(Looper.getMainLooper()))
    }

    private fun unregisterSilenceMonitor() {
        val manager = audioManager ?: return
        recordingCallback?.let { manager.unregisterAudioRecordingCallback(it) }
        audioManager = null
        recordingCallback = null
        silencedSince = null
    }

    override fun onDestroy() {
        RecorderState.standby = false; RecorderState.standbyWorkspaceId = null
        if (RecorderState.capturing) {
            // B4：不是使用者按停止（被系統殺掉）就留下未結束場次，下次開 App 問「接著錄／用這段整理」。
            stopRequested.value = true
            recordingCallback?.let { audioManager?.unregisterAudioRecordingCallback(it) }
            runCatching { audioRecord?.stop() }
            finishRecording(interrupted = true)
        }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.toptomcruise.missy.v2.action.START_RECORDING"
        const val ACTION_STOP = "com.toptomcruise.missy.v2.action.STOP_RECORDING"
        const val ACTION_EXTEND = "com.toptomcruise.missy.v2.action.EXTEND_RECORDING"
        const val ACTION_ARM = "com.toptomcruise.missy.v2.action.ARM_STANDBY"
        const val ACTION_DISARM = "com.toptomcruise.missy.v2.action.DISARM_STANDBY"
        const val EXTRA_RECORDING_ID = "recording_id"
        const val EXTRA_WORKSPACE_ID = "workspace_id"
        const val EXTRA_MEETING_ID = "meeting_id"
        const val EXTRA_BRAND_ID = "brand_id"
        const val EXTRA_CONSENT_VERSION = "consent_version"
        const val EXTRA_AUTO_STOP_AT_MS = "auto_stop_at_ms"
        const val EXTRA_ARMED_AUTO = "armed_auto"
        const val SEGMENT_LOCAL = "SEGMENT_STATE_LOCAL"
        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 4101
        private const val TAG = "MissyRecording"
        internal var containerForTest: ((Context) -> AppContainer)? = null
        internal var audioRecordFactory: ((Int) -> AudioRecord)? = null

        fun start(context: Context, recordingId: String, workspaceId: String, meetingId: String, brandId: String, consentVersion: Int) {
            val intent = Intent(context, RecordingService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_RECORDING_ID, recordingId)
                .putExtra(EXTRA_WORKSPACE_ID, workspaceId)
                .putExtra(EXTRA_MEETING_ID, meetingId)
                .putExtra(EXTRA_BRAND_ID, brandId)
                .putExtra(EXTRA_CONSENT_VERSION, consentVersion)
            context.startForegroundService(intent)
        }

        /** 從可見的 Activity 啟動待錄前景待命服務（不開麥）。 */
        fun arm(context: Context): Boolean = try { context.startForegroundService(Intent(context, RecordingService::class.java).setAction(ACTION_ARM)); true }
        catch (e: RuntimeException) { Log.w(TAG, "standby arm refused: ${e.javaClass.simpleName}"); false }

        /** 收回待命；正在開麥的錄音不停。 */
        fun leaveStandby(context: Context) {
            RecorderState.standby = false; RecorderState.standbyWorkspaceId = null
            runCatching { context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_DISARM)) }
        }

        /** 待錄到點：在已跑著的待命前景服務裡開麥；服務不在就嘗試前景啟動，被系統拒絕回 false。 */
        fun startArmed(context: Context, recordingId: String, workspaceId: String, meetingId: String, autoStopAtMs: Long, brandId: String = ""): Boolean {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_RECORDING_ID, recordingId)
                .putExtra(EXTRA_WORKSPACE_ID, workspaceId).putExtra(EXTRA_MEETING_ID, meetingId).putExtra(EXTRA_BRAND_ID, brandId).putExtra(EXTRA_AUTO_STOP_AT_MS, autoStopAtMs).putExtra(EXTRA_ARMED_AUTO, true)
            return try { if (RecorderState.standbyFor(workspaceId)) context.startService(intent) else context.startForegroundService(intent); true }
            catch (e: RuntimeException) { Log.w(TAG, "armed start refused: ${e.javaClass.simpleName}"); false }
        }

        fun stop(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_STOP))
        }

        fun extend(context: Context) {
            context.startService(Intent(context, RecordingService::class.java).setAction(ACTION_EXTEND))
        }
    }
}

/** 只有 process 內的快速判斷，真正的狀態在 RecordingRuntime 與資料庫。 */
internal object RecorderState {
    @Volatile
    var capturing: Boolean = false

    /** 這一場是誰的：別的帳號讀不到「正在錄音」，換帳號的擋門仍看整個 process 的旗標。 */
    @Volatile
    var workspaceId: String? = null

    /** 待錄前景待命服務是否活著（還沒開麥）；給協調器判斷要不要找可見的 Activity 重新啟動。 */
    @Volatile var standby: Boolean = false
    @Volatile var standbyWorkspaceId: String? = null
    fun capturingFor(workspaceId: String): Boolean = capturing && (this.workspaceId == null || this.workspaceId == workspaceId)
    fun standbyFor(workspaceId: String): Boolean = standby && standbyWorkspaceId == workspaceId
}
