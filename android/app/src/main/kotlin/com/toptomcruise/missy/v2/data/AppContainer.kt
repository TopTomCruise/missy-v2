package com.toptomcruise.missy.v2.data

import android.app.Activity
import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.toptomcruise.missy.v2.BuildConfig
import com.toptomcruise.missy.v2.data.account.AccountDatabases
import com.toptomcruise.missy.v2.data.account.AccountEnvironment
import com.toptomcruise.missy.v2.data.account.Accounts
import com.toptomcruise.missy.v2.data.account.legacyWorkspaceOf
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.GoogleSignIn
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionStore
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.draft.MutationScheduler
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.platform.Connectivity
import com.toptomcruise.missy.v2.data.platform.DraftNotifier
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms
import com.toptomcruise.missy.v2.data.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.time.ZoneId

/**
 * 手動組裝（不用 DI 框架）：跟帳號無關的留在外層（時鐘、裝置 id、連線狀態、session、
 * 通知與鬧鐘），一個帳號一組的在 [Accounts] 裡，依 session 整組換掉。
 * Workers 與 Service 都從 Application 拿同一個 container，所以永遠看到同一個目前帳號。
 *
 * 建構子的預設值就是正式路徑；只有測試會換掉 session、雲端與資料庫驅動這三個 Android 邊界。
 */
class AppContainer(
    context: Context,
    session: SessionAccess = SessionStore(context.applicationContext),
    private val authApi: CloudApi = ApiClient(
        BuildConfig.CLOUD_BASE_URL,
        TokenProvider { null },
        DeviceIdProvider { session.deviceId() },
    ),
    apiFor: (workspaceId: String, tokens: TokenProvider) -> CloudApi = { _, tokens ->
        ApiClient(BuildConfig.CLOUD_BASE_URL, tokens, DeviceIdProvider { session.deviceId() })
    },
    openDatabase: (fileName: String) -> MissyDatabase = { name ->
        MissyDatabase(AndroidSqliteDriver(MissyDatabase.Schema, context.applicationContext, name))
    },
    private val accountFiles: AccountDatabases? = null,
    scheduleFlush: (delayMs: Long) -> Unit = { delayMs -> MutationScheduler.schedule(context.applicationContext, delayMs) },
    googleToken: suspend (Activity, String) -> String = { activity, clientId -> GoogleSignIn().idToken(activity, clientId) },
) {
    val appContext: Context = context.applicationContext
    val clock: Clock = Clock.System
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val session: SessionAccess = session
    val connectivity: Connectivity = Connectivity(appContext)
    val notifier: DraftNotifier = DraftNotifier(appContext)
    val reminderNotifier: ReminderNotifier = ReminderNotifier(appContext)
    val reminderAlarms: ReminderAlarms = ReminderAlarms(appContext)

    private val files: AccountDatabases = accountFiles ?: AccountDatabases(
        prefs = appContext.getSharedPreferences("missy_accounts", Context.MODE_PRIVATE),
        databaseDir = appContext.getDatabasePath("missy.db").absoluteFile.parentFile!!,
        readLegacyWorkspace = ::legacyWorkspaceOf,
    )

    val accounts: Accounts = Accounts(
        files = files,
        env = AccountEnvironment(
            context = appContext,
            clock = clock,
            session = session,
            connectivity = connectivity,
            scope = scope,
            onDraftReady = { draftId, recordingId -> notifier.notifyDraftReady(draftId, recordingId) },
            scheduleFlush = scheduleFlush,
            openDatabase = openDatabase,
            api = apiFor,
            reminders = { vault ->
                DueReminderCoordinator(
                    vault = vault,
                    notifier = reminderNotifier,
                    alarms = reminderAlarms,
                    clock = clock,
                    zone = { ZoneId.systemDefault() },
                    notificationsAllowed = { notificationsAllowed() },
                )
            },
        ),
        authApi = authApi,
        googleToken = googleToken,
        clientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
        recording = { RecorderState.capturing },
    )

    val auth: AuthRepository get() = accounts.auth

    /** 目前登入的那一組；沒登入就是 null（畫面停在登入頁，不開任何人的資料庫）。 */
    val account get() = accounts.current.value

    /** 只有這支手機有原音；跟帳號無關，換帳號不變。 */
    val deviceId: String get() = session.deviceId()

    fun requestReminderReschedule() = accounts.requestReminderReschedule()

    fun notificationsAllowed(): Boolean = appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

}
