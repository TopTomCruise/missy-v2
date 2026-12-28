package com.toptomcruise.missy.v2.data

import android.app.Activity
import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.toptomcruise.missy.v2.BuildConfig
import com.toptomcruise.missy.v2.data.judgement.CallSkipMode
import com.toptomcruise.missy.v2.data.account.AccountDatabases
import com.toptomcruise.missy.v2.data.account.AccountEnvironment
import com.toptomcruise.missy.v2.data.account.Accounts
import com.toptomcruise.missy.v2.data.account.OpenedDatabase
import com.toptomcruise.missy.v2.data.account.SyncWake
import com.toptomcruise.missy.v2.data.account.legacyWorkspaceOf
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.GoogleSignIn
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionStore
import com.toptomcruise.missy.v2.data.auth.SessionWatch
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.draft.MutationScheduler
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.platform.Connectivity
import com.toptomcruise.missy.v2.data.platform.DeviceSurfaces
import com.toptomcruise.missy.v2.data.platform.DraftNotifier
import com.toptomcruise.missy.v2.data.platform.SurfaceOwnership
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.data.push.PushTokenStore
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.reminder.Busy
import com.toptomcruise.missy.v2.data.state.meetingEndsAt
import com.toptomcruise.missy.v2.data.state.morningBriefSource
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.MailReplyCoordinator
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
 * 建構子的預設值就是正式路徑；只有測試會換掉 session、雲端、資料庫驅動、時鐘與時區。
 */
class AppContainer(
    context: Context,
    session: SessionAccess = SessionStore(context.applicationContext),
    private val authApi: CloudApi = ApiClient(
        BuildConfig.CLOUD_BASE_URL,
        TokenProvider { null },
        DeviceIdProvider { session.deviceId() },
    ),
    apiFor: (workspaceId: String, tokens: TokenProvider, sessions: SessionWatch) -> CloudApi = { _, tokens, sessions ->
        ApiClient(BuildConfig.CLOUD_BASE_URL, tokens, DeviceIdProvider { session.deviceId() }, sessions = sessions)
    },
    openDatabase: (fileName: String) -> OpenedDatabase = { name ->
        val driver = AndroidSqliteDriver(MissyDatabase.Schema, context.applicationContext, name)
        OpenedDatabase(MissyDatabase(driver)) { driver.close() }
    },
    /** 不是目前帳號的檔（清理用）：只開不建、壞檔不刪。 */
    openExistingDatabase: (fileName: String) -> OpenedDatabase = { name -> openKeepingCorrupt(context.applicationContext, name) },
    private val accountFiles: AccountDatabases? = null,
    scheduleFlush: (delayMs: Long) -> Unit = { delayMs -> MutationScheduler.schedule(context.applicationContext, delayMs) },
    /** 登入生命週期叫醒：啟動保留排著的，切回與換帳號重排（票 #152，見 [SyncWake]）。 */
    wakeSync: (reason: SyncWake) -> Unit = { reason -> MutationScheduler.wake(context.applicationContext, reason) },
    googleToken: suspend (Activity, String) -> String = { activity, clientId -> GoogleSignIn().idToken(activity, clientId) },
    val clock: Clock = Clock.System,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    /** 手機上的通知是誰的：程序被關掉也還在，測試用自己那一份。 */
    surfaceOwnership: SurfaceOwnership = SurfaceOwnership(
        context.applicationContext.getSharedPreferences("missy_surfaces", Context.MODE_PRIVATE),
    ),
    /** 票 #339：判成私人要略過還是只標記。 */
    callSkipMode: CallSkipMode = CallSkipMode.CURRENT,
    /** 票 #487：FCM 權杖儲存（測試可注入自己的那一份）。 */
    private val pushTokens: PushTokenStore = PushTokenStore(context.applicationContext),
) {
    val appContext: Context = context.applicationContext
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val session: SessionAccess = session
    val connectivity: Connectivity = Connectivity(appContext)
    val notifier: DraftNotifier = DraftNotifier(appContext)
    val reminderNotifier: ReminderNotifier = ReminderNotifier(appContext)
    val reminderAlarms: ReminderAlarms = ReminderAlarms(appContext)

    /** 通知列與鬧鐘的唯一入口：只有目前帳號那一組能動。 */
    private val surfaces = DeviceSurfaces(notifier, reminderNotifier, reminderAlarms, surfaceOwnership)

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
            zone = zone,
            session = session,
            connectivity = connectivity,
            scope = scope,
            surfaces = surfaces,
            onDraftReady = { workspaceId, draftId, recordingId ->
                // 甲在乙登入後才處理好：只留在甲的資料，不跳通知；甲登回來在首頁看到那張卡。
                surfaces.onlyFor(workspaceId) { notifier.notifyDraftReady(draftId, recordingId, workspaceId) }
            },
            scheduleFlush = scheduleFlush,
            wakeSync = wakeSync,
            openDatabase = openDatabase,
            openExistingDatabase = openExistingDatabase,
            api = apiFor,
            callSkipMode = callSkipMode,
            pushToken = { pushTokens.token() },
            pendingPushRevocations = { session.pendingPushRevocations() },
            savePendingPushRevocation = { workspaceId, token -> session.savePendingPushRevocation(workspaceId, token) },
            clearPendingPushRevocation = { workspaceId, token -> session.clearPendingPushRevocation(workspaceId, token) },
            pushRevokeCredentials = { session.pushRevokeCredentials() },
            savePushRevokeCredential = { workspaceId, credential -> session.savePushRevokeCredential(workspaceId, credential) },
            clearPushRevokeCredential = { workspaceId, credential -> session.clearPushRevokeCredential(workspaceId, credential) },
            pendingPushRevokeCredentials = { session.pendingPushRevokeCredentials() },
            savePendingPushRevokeCredential = { workspaceId, credential -> session.savePendingPushRevokeCredential(workspaceId, credential) },
            clearPendingPushRevokeCredential = { workspaceId, credential -> session.clearPendingPushRevokeCredential(workspaceId, credential) },
            reminders = { vault, repository ->
                val prepSettings = com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore(vault)
                DueReminderCoordinator(
                    vault = vault,
                    notifier = reminderNotifier,
                    alarms = reminderAlarms,
                    clock = clock,
                    zone = zone,
                    notificationsAllowed = { notificationsAllowed() },
                    brief = repository.morningBriefSource(),
                    busy = { nowMs -> Busy(RecorderState.capturing, repository.meetingEndsAt(nowMs)) },
                    cancelledMeetingsForDay = { day ->
                        val eligible = com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.eligibleForDay(prepSettings.pendingCancelled(), day, zone())
                        com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.morningLines(eligible, zone())
                    },
                    hasPendingCancelled = { prepSettings.pendingCancelled().isNotEmpty() },
                    onCancelledShown = {
                        val today = java.time.Instant.ofEpochMilli(clock.nowMs()).atZone(zone()).toLocalDate()
                        val shown = com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.eligibleForDay(prepSettings.pendingCancelled(), today, zone())
                            .map { it.occurrenceKey }.toSet()
                        if (shown.isNotEmpty()) prepSettings.clearCancelled(shown)
                    },
                )
            },
            mailReplies = { vault, repository ->
                MailReplyCoordinator(
                    vault = vault,
                    notifier = reminderNotifier,
                    clock = clock,
                    zone = zone,
                    notificationsAllowed = { notificationsAllowed() },
                    busy = { nowMs -> Busy(RecorderState.capturing, repository.meetingEndsAt(nowMs)) },
                )
            },
            meetingPrepNotices = { vault, repository ->
                com.toptomcruise.missy.v2.data.reminder.MeetingPrepNoticeCoordinator(
                    vault = vault,
                    notifier = reminderNotifier,
                    clock = clock,
                    zone = zone,
                    notificationsAllowed = { notificationsAllowed() },
                    calendarEvents = { repository.calendarCoordinator.snapshot()?.events },
                    busy = { nowMs -> Busy(RecorderState.capturing, repository.meetingEndsAt(nowMs)) },
                    selectedCalendarIds = { repository.calendar.value.calendars.filter { it.selected }.map { it.id }.toSet() },
                    displayTodo = repository.editor::displayTodo,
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

    /** 票 #487：FCM 權杖更新（首次取得或輪替）：記在裝置層，立刻向目前帳號重新登記。 */
    fun onPushToken(token: String) {
        if (token.isBlank()) return
        pushTokens.save(token)
        accounts.registerPushTokenForCurrent()
    }

    /** 只有這支手機有原音；跟帳號無關，換帳號不變。 */
    val deviceId: String get() = session.deviceId()

    fun requestReminderReschedule() = accounts.requestReminderReschedule()

    fun notificationsAllowed(): Boolean = appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

}

/** 開既有的檔：壞檔不刪、不見的檔不重建；升級照 SQLDelight 現成的 callback 走。 */
private fun openKeepingCorrupt(context: Context, name: String): OpenedDatabase {
    val driver = AndroidSqliteDriver(MissyDatabase.Schema, context, name, callback = KeepCorruptFile(MissyDatabase.Schema))
    return OpenedDatabase(MissyDatabase(driver)) { driver.close() }
}

/**
 * 只改「壞檔不刪」與「不見的檔不重建」兩件事，建表與升級沿用 SQLDelight 的 callback：
 * 只寫版本號不升級的話，舊版資料庫會缺表，那個帳號登回來時永遠補不上。
 */
private class KeepCorruptFile(schema: app.cash.sqldelight.db.SqlSchema<app.cash.sqldelight.db.QueryResult.Value<Unit>>) :
    AndroidSqliteDriver.Callback(schema) {
    // 這個檔本來就該在：不見了就別建（建一個空庫等於蓋掉別人的東西）。
    override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        throw IllegalStateException("資料庫檔不見了，不重建")
    }

    // 不刪檔：損壞的那次呼叫會自己丟 SQLiteDatabaseCorruptException，呼叫端跳過這一個。
    override fun onCorruption(db: androidx.sqlite.db.SupportSQLiteDatabase) = Unit
}
