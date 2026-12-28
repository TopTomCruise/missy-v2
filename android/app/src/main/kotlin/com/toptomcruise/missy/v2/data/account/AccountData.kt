package com.toptomcruise.missy.v2.data.account

import android.app.Activity
import android.content.Context
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import com.toptomcruise.missy.v2.data.auth.SessionWatch
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.handoff.GmailDoorbellScope
import com.toptomcruise.missy.v2.data.handoff.HandoffResend
import com.toptomcruise.missy.v2.data.platform.DeviceSurfaces
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.MailReplyCoordinator
import com.toptomcruise.missy.v2.data.reminder.MeetingPrepNoticeCoordinator
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.refreshBriefSince
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.judgement.CallSkipMode
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.push.PushDoorbell
import com.toptomcruise.missy.v2.data.push.PushRevokeScheduler
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import android.util.Log
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * 一個帳號那一組：資料庫、雲端身分、舊列 drain、補拉、處理流程與 Repository 都在這裡。
 * 建立後 workspace 不變；換帳號是換掉整個物件，不是在這裡改身分。
 */
class AccountData internal constructor(
    val workspaceId: String,
    val fileName: String,
    val database: MissyDatabase,
    val vault: Vault,
    val draftEditor: DraftEditor,
    val deals: DealCoordinator,
    val dealNotices: SharedFlow<String>,
    /** 升級前留在佇列的舊列就只能走這一條（票 #112）：沒有新增入口。 */
    val legacyDrain: LegacyWriteDrain,
    val processing: ProcessingCoordinator,
    val repository: MissyRepository,
    val api: CloudApi,
    val reminders: DueReminderCoordinator,
    private val surfaces: DeviceSurfaces,
    private val scope: CoroutineScope,
    val mailReplies: MailReplyCoordinator? = null,
    val meetingPrepNotices: MeetingPrepNoticeCoordinator? = null,
    private val onDoorbellSync: (onlyIfChanged: Boolean) -> Unit = {},
    private val onDoorbellClear: () -> Unit = {},
) {
    /** 重算可能從畫面、背景工作與換帳號三邊同時叫；讀寫這個 job 要在同一個鎖內。 */
    private val reminderLock = Any()
    private var reminderJob: Job? = null
    private var resumeJob: Job? = null

    /** 這一組的待辦變了、或剛登回來：只用自己這份資料重算提醒；不是目前帳號就什麼都不動。 */
    fun requestReminderReschedule() {
        synchronized(reminderLock) {
            reminderJob?.cancel()
            reminderJob = scope.launch(Dispatchers.IO) { runCatching { reschedule() } }
        }
    }

    private data class MailWake(val mails: List<WaitingMail>, val nextWakeMs: Long?)

    /**
     * 早上那一則要用到「今天先追」時先向雲端拿（最多等 [BRIEF_WAIT_MS]），再重算。
     * 拿不到照樣重算：到期待辦不等早報。
     */
    suspend fun reschedule() {
        val since = if (surfaces.isCurrent(workspaceId)) reminders.briefNeededSince() else null
        if (since != null) {
            // 另外一個 job：逾時只是不再等，不打斷讀寫到一半的那一次。
            val fetch = scope.async(Dispatchers.IO) { runCatching { repository.refreshBriefSince(since) } }
            withTimeoutOrNull(BRIEF_WAIT_MS) { fetch.await() }
        }
        val wake = checkMailWake()
        if (surfaces.isCurrent(workspaceId) && meetingPrepNotices != null) {
            // 冷啟動先等行事曆初始化完成；響之前重讀一次：改時間跟著新時間走，已取消就不響並排進隔天早報。
            repository.calendarCoordinator.awaitInitialized(MEETING_WAIT_MS)
            if (meetingPrepNotices.needsFreshCalendar()) {
                val reread = scope.async(Dispatchers.IO) { runCatching { repository.calendarCoordinator.rereadNow() } }
                withTimeoutOrNull(MEETING_WAIT_MS) { reread.await() }
            }
        }
        if (surfaces.isCurrent(workspaceId)) {
            val watchFetch = scope.async(Dispatchers.IO) {
                if (surfaces.isCurrent(workspaceId)) runCatching { repository.watches.refresh(dispatch = false) }.getOrNull() else null
            }
            withTimeoutOrNull(MAIL_WAIT_MS) { watchFetch.await() }
        }
        rescheduleNow(wake.mails, wake.nextWakeMs)
    }

    /** 查 Gmail 連接狀態與等回覆清單；斷網時改看上次確認存進 Vault 的狀態，程序被關掉也能排重試。 */
    private suspend fun checkMailWake(): MailWake {
        val replies = mailReplies ?: return MailWake(emptyList(), null)
        if (!surfaces.isCurrent(workspaceId)) return MailWake(emptyList(), null)
        val stateFetch = scope.async(Dispatchers.IO) { runCatching { api.gmailConnection().state }.getOrNull() }
        val gmailState = withTimeoutOrNull(MAIL_WAIT_MS) { stateFetch.await() }
        val gmailConnected = when (gmailState) {
            GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED -> true
            GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED,
            GmailConnectionState.GMAIL_CONNECTION_STATE_EXPIRED,
            GmailConnectionState.GMAIL_CONNECTION_STATE_UNSPECIFIED,
            GmailConnectionState.UNRECOGNIZED,
            -> false
            null -> null
        }
        val savedHint = runCatching { vault.setting(KEY_GMAIL_CONNECTED_HINT) }.getOrNull()
        if (gmailConnected != null) saveGmailConnectedHint(vault, gmailConnected, savedHint)
        if (gmailConnected == false && (savedHint == "1" || runCatching { GmailDoorbellScope.isActive(vault) }.getOrDefault(false))) {
            onDoorbellClear()
        }
        if (gmailConnected == true) {
            onDoorbellSync(true)
            val mailFetch = scope.async(Dispatchers.IO) { runCatching { api.waitingMails().mailsList }.getOrNull() }
            val fetched = withTimeoutOrNull(MAIL_WAIT_MS) { mailFetch.await() }
            return if (fetched != null) {
                MailWake(fetched, replies.nextCheckAtMs())
            } else {
                MailWake(emptyList(), replies.retryAfterFailureAtMs())
            }
        }
        val knownConnected =
            savedHint == "1" || repository.gmailConnection.value.state == GmailConnectionStateUi.CONNECTED
        if (gmailConnected == null && knownConnected) return MailWake(emptyList(), replies.retryAfterFailureAtMs())
        return MailWake(emptyList(), null)
    }

    /** 同步重算一次；換帳號的判斷與貼出在同一個鎖內。客戶回信先跑，幫我盯著接著去重與併入早報。 */
    fun rescheduleNow(waitingMails: List<WaitingMail> = emptyList(), nextMailWakeMs: Long? = null) {
        surfaces.onlyFor(workspaceId) {
            // 先跑會前準備通知與客戶回信，再讓幫我盯著去重；最後由 reminders.run() 把取消會議與盯著提醒一次收進同一則早報。
            val nextPrepAt = meetingPrepNotices?.process()?.nextAtMs
            val retryAt = mailReplies?.process(waitingMails)?.retryAtMs
            val watchPlan = repository.watches.dispatchPendingNotices()
            val outcome = reminders.run(
                watchItems = watchPlan.morningItems,
                onWatchesShown = repository.watches::markMorningItemsShown,
            )
            val earliestExtra = listOfNotNull(retryAt, nextMailWakeMs, watchPlan.retryAtMs, nextPrepAt).minOrNull()
            if (earliestExtra != null && (outcome.nextAtMs == null || earliestExtra < outcome.nextAtMs)) {
                reminders.ensureAlarmAt(earliestExtra)
            }
        }
    }

    /** 換帳號或登出：待錄關閉、排程收回；選擇留在自己的 Vault，不跨帳號。 */
    fun disarmArmedForAccountChange() {
        runCatching { repository.disarmArmedForAccountChange() }
    }

    /**
     * 叫醒這一組的背景工作：沒傳完的場次自己排回背景佇列（跟提醒重算一樣在背景，不在主執行緒、也不在 Accounts 的鎖裡掃）。
     * 已傳的段與已有的草稿不會重做；[reason] 決定排著的那一個保留還是重排（[SyncWake.keepQueued]）。
     */
    fun resumeProcessing(reason: SyncWake) {
        resumeJob?.cancel()
        resumeJob = scope.launch(Dispatchers.IO) {
            runCatching { repository.resumePendingProcessing(reason) }
        }
    }

    /** 測試用：等背景重排真的做完（正式路徑沒有人等它，畫面不等這件事）。 */
    internal suspend fun awaitResume() {
        resumeJob?.join()
    }

    /**
     * 等待辦變更觸發的背景提醒重排真的做完：背景工作回報前要等（程序一回來就可能被凍結），
     * 測試也用它等背景真的做完。等的期間又被叫了一次，就一起等到最後那一次做完。
     */
    internal suspend fun awaitReminder() {
        while (true) {
            val job = synchronized(reminderLock) { reminderJob } ?: return
            job.join()
            if (synchronized(reminderLock) { reminderJob } === job) return
        }
    }
}

/** 鬧鐘叫醒後等早報的上限：背景廣播要在系統的時限內收工。 */
private const val BRIEF_WAIT_MS = 8_000L
private const val MAIL_WAIT_MS = 5_000L
private const val MEETING_WAIT_MS = 5_000L
private const val KEY_GMAIL_CONNECTED_HINT = "gmail_connected_hint"

private fun saveGmailConnectedHint(vault: Vault, connected: Boolean, saved: String? = runCatching { vault.setting(KEY_GMAIL_CONNECTED_HINT) }.getOrNull()) {
    val desired = if (connected) "1" else "0"
    if (desired != saved && (connected || saved != null)) {
        runCatching { vault.setSetting(KEY_GMAIL_CONNECTED_HINT, desired) }
    }
}

/** 跟帳號無關、整個 process 共用；每一組只從這裡拿自己需要的東西。 */
class AccountEnvironment(
    val context: Context,
    val clock: Clock,
    /** 提醒與期限都用這個時區算；正式路徑是手機時區。 */
    val zone: () -> java.time.ZoneId,
    val session: SessionAccess,
    val connectivity: NetworkMonitor,
    val scope: CoroutineScope,
    /** 通知列與鬧鐘的唯一入口：只有目前帳號那一組能動。 */
    val surfaces: DeviceSurfaces,
    val onDraftReady: (workspaceId: String, draftId: String, recordingId: String) -> Unit,
    val scheduleFlush: (delayMs: Long) -> Unit,
    /**
     * 登入生命週期叫醒背景同步：呼叫端只說是哪一種登入（[SyncWake]），保留或重排由那一個值決定。
     * 使用者動作到期的排程走 [scheduleFlush]，不是這一條。
     */
    val wakeSync: (reason: SyncWake) -> Unit,
    val openDatabase: (fileName: String) -> OpenedDatabase,
    /** 只讀既有的檔（清理、判主人用）：壞檔不能被系統刪掉重建成空的。 */
    val openExistingDatabase: (fileName: String) -> OpenedDatabase,
    /** 這一組的雲端身分：只有目前登入的就是它時，[TokenProvider] 才拿得到 token。 */
    val api: (workspaceId: String, tokens: TokenProvider, sessions: SessionWatch) -> CloudApi,
    val reminders: (Vault, MissyRepository) -> DueReminderCoordinator,
    val mailReplies: ((Vault, MissyRepository) -> MailReplyCoordinator)? = null,
    val meetingPrepNotices: ((Vault, MissyRepository) -> MeetingPrepNoticeCoordinator)? = null,
    /** 票 #339：判成私人要略過還是只標記。 */
    val callSkipMode: CallSkipMode = CallSkipMode.CURRENT,
    /** 票 #487：這台裝置目前的 FCM 權杖；沒有設定 Firebase 時是 null。 */
    val pushToken: () -> String? = { null },
    /** 票 #487：離線登出時待重試的權杖註銷（存在既有加密 session 儲存）。 */
    val pendingPushRevocations: () -> Map<String, String> = { emptyMap() },
    val savePendingPushRevocation: (String, String) -> Unit = { _, _ -> },
    val clearPendingPushRevocation: (String, String) -> Unit = { _, _ -> },
    /** 票 #487：登記時拿到的能力撤銷憑證（加密儲存）。 */
    val pushRevokeCredentials: () -> Map<String, String> = { emptyMap() },
    val savePushRevokeCredential: (String, String) -> Unit = { _, _ -> },
    val clearPushRevokeCredential: (String, String) -> Unit = { _, _ -> },
    val pendingPushRevokeCredentials: () -> Map<String, String> = { emptyMap() },
    val savePendingPushRevokeCredential: (String, String) -> Unit = { _, _ -> },
    val clearPendingPushRevokeCredential: (String, String) -> Unit = { _, _ -> },
)

/**
 * 目前是哪一個帳號、那一組。session 是唯一真相：換帳號就換整組，沒登入就沒有組。
 * 同一組留著重用，換回來時資料與還沒送出的修改都還在。
 */
class Accounts(
    private val files: AccountDatabases,
    private val env: AccountEnvironment,
    authApi: CloudApi,
    googleToken: suspend (Activity, String) -> String,
    clientId: String,
    /** 現在有沒有在錄音：錄音中不能換成另一個帳號。 */
    private val recording: () -> Boolean,
) {
    private val groups = mutableMapOf<String, AccountData>()
    private val _current = MutableStateFlow<AccountData?>(null)
    val current: StateFlow<AccountData?> = _current.asStateFlow()

    /** 上一次 resync 看到的登入序號與帳號：同一個帳號重新登入時用它分辨「真的重新登入」與「同一份狀態再送一次」。 */
    private var seenLoginEpoch = 0L
    private var seenWorkspaceId: String? = null

    private var lastPushRegistration: Pair<String, String>? = null
    private var inFlightPush: Pair<String, String>? = null
    private var pushJob: Job? = null
    private var pushLeaveJob: Job? = null

    val auth = AuthRepository(
        api = authApi,
        session = env.session,
        googleToken = googleToken,
        clientId = clientId,
        logoutAllRemote = { workspaceId ->
            val api = synchronized(this) { groups[workspaceId]?.api } ?: error("目前沒有這個帳號")
            api.logoutAll()
        },
        onSessionLeaving = ::leavePushSession,
        onSessionRevoked = { workspaceId -> clearPushAfterLogoutAll(workspaceId) },
    )

    init {
        auth.canSwitchTo = ::canSwitchTo
        // 更新後第一次開：先把舊檔歸給一個帳號，之後才有人開資料庫。
        files.attributeLegacy(auth.state.value.workspaceId)
        startup()
        env.scope.launch { auth.state.collect { resync() } }
    }

    /**
     * 錄音中不能換成另一個帳號，也不能登出：停在原帳號，先停止錄音。
     * 同一個帳號重新登入不受限；先登出再登入別人也一樣被擋（登出本身就擋掉了）。
     */
    fun canSwitchTo(workspaceId: String?): Boolean {
        if (!recording()) return true
        return workspaceId != null && _current.value?.workspaceId == workspaceId
    }

    /**
     * 依 session 決定目前那一組；沒登入就沒有組，也就不開任何人的資料庫。
     * 只有這一個入口、一次跑一個：同一時間兩次切換不會把同一個帳號建出兩組。
     * 換帳號先收掉手機上全部的通知與鬧鐘，再從新的一組自己的資料重算。
     *
     * 叫醒背景同步的原因由 [SyncWake] 決定，呼叫端不用傳旗標：
     * [startup] 是「App 重開」，[resync] 是「登入狀態變了」（依登入序號分辨是切回還是換帳號）。
     */
    @Synchronized
    fun startup() = syncSession(startup = true)

    /** 登入狀態變了：同一份狀態再送一次（過期記號、換發 token、重複通知）不算重新登入，什麼都不動。 */
    @Synchronized
    fun resync() = syncSession(startup = false)

    private fun syncSession(startup: Boolean) {
        retryPendingPushRevocations()
        val state = auth.state.value
        val wanted = state.workspaceId?.takeIf { state.signedIn }
        val same = _current.value?.workspaceId == wanted
        // 原因只看「上一份看到的帳號」與登入序號：中間那一段有沒有被背景收到都不影響答案。
        val reason = when {
            startup -> SyncWake.Startup
            state.loginEpoch != seenLoginEpoch ->
                if (wanted != null && wanted == seenWorkspaceId) SyncWake.SwitchBack else SyncWake.AccountSwitched
            else -> null
        }
        seenLoginEpoch = state.loginEpoch
        if (wanted != null) seenWorkspaceId = wanted
        if (!startup && same) {
            // 同一個帳號：只有真的重新登入才叫醒工作；資料、通知與鬧鐘都不動。
            if (reason != null) _current.value?.let { resumeWork(it, reason) }
            return
        }
        _current.value?.takeIf { it.workspaceId != wanted }?.disarmArmedForAccountChange()
        val newOwner = env.surfaces.switchTo(wanted)
        val next = wanted?.let(::group)
        if (newOwner) next?.reminders?.ownerChanged()
        _current.value = next
        if (next != null) {
            // 換組一定重排：登入序號沒變卻換了帳號是不可能的事，遇到也寧可再排一次。
            resumeWork(next, reason ?: SyncWake.AccountSwitched)
            registerPushTokenForCurrent()
            next.requestReminderReschedule()
            // 票 #181：App 重開或剛登回來，叫助手把還沒交接完的段再送一次（它自己會保留到收到 ACK）。
            HandoffResend.requestPending(env.context)
        }
    }

    /** 這一組自己接著送：叫醒送出工作（原因決定保留或重排），沒傳完的場次排回處理。 */
    private fun resumeWork(data: AccountData, reason: SyncWake) {
        env.wakeSync(reason)
        data.resumeProcessing(reason)
    }

    /**
     * 背景工作醒來要動哪一組：帶著帳號的只有目前就是它才做（不是就安靜結束，不算失敗）；
     * 更新前排進來、沒帶帳號的舊工作，目前這一組看得到那一場才做。
     */
    fun accountForWork(owner: String?, recordingId: String): AccountData? {
        val current = _current.value ?: return null
        if (owner != null) return current.takeIf { it.workspaceId == owner }
        return current.takeIf { it.vault.session(recordingId) != null }
    }

    /**
     * 保留期限跟登入無關：走過這支手機每一個帳號的資料庫，含沒有主人的舊檔。
     * 只開資料庫、不建整組（建 Repository 會啟動背景迴圈與錄音復原）；
     * 已經被某一組開著的檔沿用同一個連線，自己開的用完就關。
     * 開不起來的那一個跳過，其他帳號照清，下次再試；它的檔不刪。
     */
    @Synchronized
    fun cleanupExpired(nowMs: Long) {
        for (fileName in files.allFiles()) {
            val open = groups.values.firstOrNull { it.fileName == fileName }
            if (open != null) {
                runCatching { RetentionCleanup.run(open.vault, env.context.filesDir, nowMs) }
                continue
            }
            // 只開不建、壞檔不刪：這是別人的帳號（或還不知道主人）的檔。
            val opened = runCatching { env.openExistingDatabase(fileName) }.getOrNull() ?: continue
            try {
                RetentionCleanup.run(Vault(opened.database, env.clock), env.context.filesDir, nowMs)
            } catch (failure: Exception) {
                // 這一個讀不到（壞檔、權限）：跳過，下次再試。
            } finally {
                opened.close()
            }
        }
    }

    fun requestReminderReschedule() {
        _current.value?.requestReminderReschedule()
    }

    /** 票 #487：目前帳號有推播權杖就登記（同一帳號＋同一權杖不重送；失敗留著下次再試）。 */
    @Synchronized
    fun registerPushTokenForCurrent() {
        val current = _current.value ?: return
        val token = env.pushToken()?.takeIf { it.isNotBlank() } ?: return
        val pair = current.workspaceId to token
        if (lastPushRegistration == pair || inFlightPush == pair) return
        inFlightPush = pair
        val workspaceId = current.workspaceId
        val api = current.api
        pushJob = env.scope.launch(Dispatchers.IO) {
            try {
                runCatching { api.registerPushDevice(token) }.onSuccess { response ->
                    if (response.revokeToken.isNotBlank()) env.savePushRevokeCredential(workspaceId, response.revokeToken)
                    synchronized(this@Accounts) {
                        if (_current.value?.workspaceId == workspaceId && env.pushToken() == token) lastPushRegistration = pair
                    }
                }
            } finally {
                synchronized(this@Accounts) {
                    if (inFlightPush == pair) inFlightPush = null
                }
            }
        }
    }

    /** 票 #487：登出／換帳號前立刻註銷舊帳號在這台裝置的權杖；優先用登記的能力憑證（過期登入也能用），失敗留待重試。 */
    private fun leavePushSession(old: SessionPair) {
        clearPushRegistration(old.workspaceId)
        if (env.pushToken().isNullOrBlank()) return
        val credential = env.pushRevokeCredentials()[old.workspaceId]
        if (credential != null) {
            env.savePendingPushRevokeCredential(old.workspaceId, credential)
            env.clearPushRevokeCredential(old.workspaceId, credential)
        } else {
            env.savePendingPushRevocation(old.workspaceId, old.token)
        }
        val apiFactory = env.api
        val scope = env.scope
        val context = env.context
        pushLeaveJob = scope.launch(Dispatchers.IO) {
            if (credential != null) {
                if (revokeCredential(apiFactory, old.workspaceId, credential)) env.clearPendingPushRevokeCredential(old.workspaceId, credential)
            } else if (revokeOne(apiFactory, old.workspaceId, old.token)) {
                env.clearPendingPushRevocation(old.workspaceId, old.token)
            }
        }
        PushRevokeScheduler.enqueue(context)
    }

    /** 送出一次 session 註銷；成功或 401（雲端已替過期登入撤銷）都算完成，其餘錯誤留待重試。 */
    private suspend fun revokeOne(apiFactory: (String, TokenProvider, SessionWatch) -> CloudApi, workspaceId: String, token: String): Boolean {
        val result = runCatching {
            apiFactory(workspaceId, { token }, SessionWatch { _, _, _ -> }).unregisterPushDevice()
        }
        val failure = result.exceptionOrNull() as? ApiException
        return result.isSuccess || failure?.isUnauthorized == true
    }

    /** 送出一次能力憑證註銷；不需要 session。 */
    private suspend fun revokeCredential(apiFactory: (String, TokenProvider, SessionWatch) -> CloudApi, workspaceId: String, credential: String): Boolean {
        val result = runCatching {
            apiFactory(workspaceId, { null }, SessionWatch { _, _, _ -> }).revokePushDeviceByCredential(credential)
        }
        val failure = result.exceptionOrNull() as? ApiException
        return result.isSuccess || failure?.isUnauthorized == true || failure?.status == 404
    }

    /** 票 #487：重試所有離線時沒送達的權杖註銷；App 重開、換帳號或背景工作有網路時都會叫。 */
    @Synchronized
    fun retryPendingPushRevocations() {
        if (!hasPendingPushRevocations() || pushLeaveJob?.isActive == true) return
        pushLeaveJob = env.scope.launch(Dispatchers.IO) { revokePendingPushRevocations() }
    }

    suspend fun revokePendingPushRevocations() {
        val apiFactory = env.api
        for ((workspaceId, credential) in env.pendingPushRevokeCredentials()) {
            if (revokeCredential(apiFactory, workspaceId, credential)) env.clearPendingPushRevokeCredential(workspaceId, credential)
        }
        for ((workspaceId, token) in env.pendingPushRevocations()) {
            if (revokeOne(apiFactory, workspaceId, token)) env.clearPendingPushRevocation(workspaceId, token)
        }
    }

    fun hasPendingPushRevocations(): Boolean =
        env.pendingPushRevokeCredentials().isNotEmpty() || env.pendingPushRevocations().isNotEmpty()

    @Synchronized
    private fun clearPushRegistration(workspaceId: String) {
        if (lastPushRegistration?.first == workspaceId) lastPushRegistration = null
        if (inFlightPush?.first == workspaceId) inFlightPush = null
    }

    private fun clearPushAfterLogoutAll(workspaceId: String) {
        clearPushRegistration(workspaceId)
        env.pushRevokeCredentials()[workspaceId]?.let { env.clearPushRevokeCredential(workspaceId, it) }
        env.pendingPushRevokeCredentials()[workspaceId]?.let { env.clearPendingPushRevokeCredential(workspaceId, it) }
        env.pendingPushRevocations()[workspaceId]?.let { env.clearPendingPushRevocation(workspaceId, it) }
    }

    /** 票 #487：FCM 門鈴以工作區限定不透明編號對回目前帳號的場次；別的帳號或認不得的編號直接丟掉。 */
    @Synchronized
    fun handleDoorbell(signal: PushDoorbell): Boolean {
        if (signal.event != PushDoorbell.EVENT_DRAFT_READY) return false
        val current = _current.value ?: return false
        val recordingId = current.vault.allSessions()
            .firstOrNull { PushDoorbell.opaqueId(current.workspaceId, it.recording_id) == signal.opaqueId }
            ?.recording_id ?: return false
        ProcessingScheduler.enqueueDoorbell(env.context, current.workspaceId, recordingId)
        return true
    }

    /** 測試用：等背景的權杖登記／註銷真的做完。 */
    internal suspend fun awaitPushRegistration() {
        pushJob?.join()
    }

    internal suspend fun awaitPushLeave() {
        pushLeaveJob?.join()
    }

    private fun group(workspaceId: String): AccountData = groups.getOrPut(workspaceId) {
        val fileName = files.fileFor(workspaceId)
        val database = env.openDatabase(fileName).database
        val vault = Vault(database, env.clock, env.zone)
        val api = env.api(workspaceId, { tokensFor(workspaceId) }, auth.watch)
        val processing = ProcessingCoordinator(
            vault = vault,
            api = api,
            uploader = SegmentUploader(api) { vault.rememberedTerms() },
            clock = env.clock,
            onDraftReady = { draft -> env.onDraftReady(workspaceId, draft.draftId, draft.recordingId) },
            online = { env.connectivity.isOnlineNow() },
            // 日誌只記結果類別，不記音檔、姓名、號碼或理由。
            judgementLog = { outcome -> runCatching { Log.i("MissyCallJudgement", outcome.name) } },
            skipMode = env.callSkipMode,
        )
        val notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val deals = DealCoordinator(
            vault = vault,
            api = api,
            clock = env.clock,
            zone = env.zone,
            scheduleFlush = env.scheduleFlush,
            onNotice = { message -> notices.tryEmit(message) },
        )
        // 歸案的連網動作也只在記憶體：補拉要先讓開（等復原／送出中／失敗等重試），
        // 不然回應遺失的那一筆會被整份補拉套成已完成（票 #162 同一條）。
        val editor = DraftEditor(
            vault,
            api,
            env.clock,
            env.scheduleFlush,
            assignmentInFlight = deals::hasAssignmentInFlight,
            assignmentWaitingRetry = deals::hasAssignmentWaitingRetry,
        )
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = env.clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
            onUnknown = { mutation -> editor.onUnknown(mutation) },
            onDealReceipt = { mutation, result -> deals.applyReceipt(mutation, result) },
            onDealConflict = { mutation, result -> deals.onConflict(mutation, result) },
            onDealRejected = { mutation, serverRevision -> deals.onRejected(mutation, serverRevision) },
        )
        val repository = MissyRepository(
            vault = vault,
            editor = editor,
            processor = processing,
            clock = env.clock,
            appContext = env.context,
            connectivity = env.connectivity,
            workspaceId = workspaceId,
            deviceId = { env.session.deviceId() },
            auth = auth,
            recovery = RecordingRecovery(env.context.filesDir, vault),
            scope = env.scope,
            zone = env.zone,
            surfaces = env.surfaces,
            deals = deals,
            dealNoticesFlow = notices,
            gmailApi = api,
            schedulePrivateDeletion = env.scheduleFlush,
        )
        processing.draftReadyObserver = { draft -> runCatching { repository.ensureCallMatch(draft.draftId) } }
        val doorbellGen = AtomicLong(0L)
        val doorbellLock = Any()
        var doorbellSyncJob: Job? = null
        fun syncDoorbell(onlyIfChanged: Boolean) {
            val gen = doorbellGen.incrementAndGet()
            synchronized(doorbellLock) {
                doorbellSyncJob?.cancel()
                doorbellSyncJob = env.scope.launch(Dispatchers.IO) {
                    runCatching {
                        GmailDoorbellScope.sync(
                            context = env.context,
                            vault = vault,
                            api = api,
                            clock = env.clock,
                            shouldSend = {
                                doorbellGen.get() == gen &&
                                    env.surfaces.isCurrent(workspaceId) &&
                                    (repository.gmailConnection.value.state == GmailConnectionStateUi.CONNECTED ||
                                        runCatching { vault.setting(KEY_GMAIL_CONNECTED_HINT) }.getOrNull() == "1")
                            },
                            onlyIfChanged = onlyIfChanged,
                        )
                    }
                }
            }
        }
        fun clearDoorbell() {
            doorbellGen.incrementAndGet()
            synchronized(doorbellLock) {
                doorbellSyncJob?.cancel()
                doorbellSyncJob = null
            }
            env.scope.launch(Dispatchers.IO) {
                if (env.surfaces.isCurrent(workspaceId)) {
                    runCatching { GmailDoorbellScope.clear(env.context, vault, env.clock) }
                }
            }
        }
        val data = AccountData(
            workspaceId = workspaceId,
            fileName = fileName,
            database = database,
            vault = vault,
            draftEditor = editor,
            deals = deals,
            dealNotices = notices,
            legacyDrain = sender,
            processing = processing,
            repository = repository,
            api = api,
            reminders = env.reminders(vault, repository),
            surfaces = env.surfaces,
            scope = env.scope,
            mailReplies = env.mailReplies?.invoke(vault, repository),
            meetingPrepNotices = env.meetingPrepNotices?.invoke(vault, repository),
            onDoorbellSync = ::syncDoorbell,
            onDoorbellClear = ::clearDoorbell,
        )
        vault.todosChangedListener = { data.requestReminderReschedule() }
        deals.brief.onChanged = { data.requestReminderReschedule() }
        repository.watches.onChanged = { data.requestReminderReschedule() }
        repository.onMeetingMappingChanged = { data.requestReminderReschedule() }
        env.scope.launch {
            repository.calendarCoordinator.changes.drop(1).collect {
                data.requestReminderReschedule()
            }
        }
        env.scope.launch {
            repository.gmailConnection.map { it.state }.distinctUntilChanged().drop(1).collect { state ->
                val connected = state == GmailConnectionStateUi.CONNECTED
                val wasConnected = runCatching { vault.setting(KEY_GMAIL_CONNECTED_HINT) }.getOrNull() == "1"
                val shouldClear = !connected && (
                    wasConnected ||
                        runCatching { GmailDoorbellScope.isActive(vault) }.getOrDefault(false) ||
                        (state == GmailConnectionStateUi.NOT_CONNECTED &&
                            runCatching { GmailDoorbellScope.hasSynced(vault) }.getOrDefault(false))
                    )
                saveGmailConnectedHint(vault, connected)
                if (connected) {
                    syncDoorbell(onlyIfChanged = false)
                } else if (shouldClear) {
                    clearDoorbell()
                }
                data.requestReminderReschedule()
            }
        }
        env.scope.launch {
            repository.contactsRevision.drop(1).collect {
                if (repository.gmailConnection.value.state == GmailConnectionStateUi.CONNECTED) {
                    syncDoorbell(onlyIfChanged = true)
                }
            }
        }
        data
    }

    /** 這一組的請求只有在目前登入的就是它時才拿得到 token；一次讀成一對，不是就當作沒登入。 */
    private fun tokensFor(workspaceId: String): String? =
        env.session.session()?.takeIf { it.workspaceId == workspaceId }?.token
}
