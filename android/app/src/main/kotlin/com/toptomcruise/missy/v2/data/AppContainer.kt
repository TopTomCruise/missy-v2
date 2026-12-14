package com.toptomcruise.missy.v2.data

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.toptomcruise.missy.v2.BuildConfig
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.GoogleSignIn
import com.toptomcruise.missy.v2.data.auth.SessionStore
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationScheduler
import com.toptomcruise.missy.v2.data.draft.MutationSender
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.platform.Connectivity
import com.toptomcruise.missy.v2.data.platform.DraftNotifier
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.ZoneId

/**
 * 手動組裝（不用 DI 框架）：T1 的物件圖只有十幾個節點，這裡一次看得完誰依賴誰。
 * Workers 與 Service 都從 Application 拿同一個 container，避免兩個資料庫連線。
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val clock: Clock = Clock.System
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val database: MissyDatabase by lazy {
        MissyDatabase(AndroidSqliteDriver(MissyDatabase.Schema, appContext, "missy.db"))
    }
    val vault: Vault by lazy { Vault(database, clock) }
    val sessionStore: SessionStore by lazy { SessionStore(appContext) }
    val connectivity: Connectivity by lazy { Connectivity(appContext) }
    val notifier: DraftNotifier by lazy { DraftNotifier(appContext) }

    val api: ApiClient by lazy {
        ApiClient(
            baseUrl = BuildConfig.CLOUD_BASE_URL,
            tokens = TokenProvider { sessionStore.token() },
            deviceId = DeviceIdProvider { sessionStore.deviceId() },
        )
    }
    val auth: AuthRepository by lazy { AuthRepository(api, sessionStore, GoogleSignIn()) }
    val uploader: SegmentUploader by lazy { SegmentUploader(api, { vault.rememberedTerms() }) }
    val processing: ProcessingCoordinator by lazy {
        ProcessingCoordinator(vault, api, uploader, clock) { draft ->
            notifier.notifyDraftReady(draft.draftId, draft.recordingId)
        }
    }
    val draftEditor: DraftEditor by lazy {
        DraftEditor(vault, api, clock, { delay -> MutationScheduler.schedule(appContext, delay) })
    }
    val mutationSender: MutationSender by lazy {
        MutationSender(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> draftEditor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> draftEditor.onMutationRejected(mutation, serverRevision) },
            onUnknown = { mutation -> draftEditor.onUnknown(mutation) },
        )
    }
    val repository: MissyRepository by lazy {
        MissyRepository(
            vault = vault,
            editor = draftEditor,
            processor = processing,
            clock = clock,
            appContext = appContext,
            connectivity = connectivity,
            sessionStore = sessionStore,
            auth = auth,
            recovery = RecordingRecovery(appContext.filesDir, vault),
            scope = scope,
        )
    }

    // ---------------------------------------------------------------- 期限提醒

    val reminderNotifier: ReminderNotifier by lazy { ReminderNotifier(appContext) }
    val reminderAlarms: ReminderAlarms by lazy { ReminderAlarms(appContext) }

    val reminders: DueReminderCoordinator by lazy {
        DueReminderCoordinator(
            vault = vault,
            notifier = reminderNotifier,
            alarms = reminderAlarms,
            clock = clock,
            zone = { ZoneId.systemDefault() },
            notificationsAllowed = { notificationsAllowed() },
        ).also { coordinator ->
            // 任何待辦寫入（加入、稍後、完成、移除、復原、改期、補拉草稿）都重算一次。
            vault.todosChangedListener = { requestReminderReschedule() }
        }
    }

    private var reminderJob: Job? = null

    /** 背景重算；合併短時間內多次待辦變動，只留最後一次排程。 */
    fun requestReminderReschedule() {
        reminderJob?.cancel()
        reminderJob = scope.launch(Dispatchers.IO) { runCatching { reminders.run() } }
    }

    fun notificationsAllowed(): Boolean = appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED
}
