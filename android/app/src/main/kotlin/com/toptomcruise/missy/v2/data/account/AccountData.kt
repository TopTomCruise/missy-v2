package com.toptomcruise.missy.v2.data.account

import android.app.Activity
import android.content.Context
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationSender
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 一個帳號那一組：資料庫、雲端身分、送出佇列、補拉、處理流程與 Repository 都在這裡。
 * 建立後 workspace 不變；換帳號是換掉整個物件，不是在這裡改身分。
 */
class AccountData internal constructor(
    val workspaceId: String,
    val database: MissyDatabase,
    val vault: Vault,
    val draftEditor: DraftEditor,
    val mutationSender: MutationSender,
    val processing: ProcessingCoordinator,
    val repository: MissyRepository,
    val reminders: DueReminderCoordinator,
    private val scope: CoroutineScope,
) {
    private var reminderJob: Job? = null

    /** 這一組的待辦變了、或剛登回來：只用自己這份資料重算提醒。 */
    fun requestReminderReschedule() {
        reminderJob?.cancel()
        reminderJob = scope.launch(Dispatchers.IO) { runCatching { reminders.run() } }
    }
}

/** 跟帳號無關、整個 process 共用；每一組只從這裡拿自己需要的東西。 */
class AccountEnvironment(
    val context: Context,
    val clock: Clock,
    val session: SessionAccess,
    val connectivity: NetworkMonitor,
    val scope: CoroutineScope,
    val onDraftReady: (draftId: String, recordingId: String) -> Unit,
    val scheduleFlush: (delayMs: Long) -> Unit,
    val openDatabase: (fileName: String) -> MissyDatabase,
    /** 這一組的雲端身分：只有目前登入的就是它時，[TokenProvider] 才拿得到 token。 */
    val api: (workspaceId: String, tokens: TokenProvider) -> CloudApi,
    val reminders: (Vault) -> DueReminderCoordinator,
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
    private val switchLock = Any()
    private val groups = mutableMapOf<String, AccountData>()
    private val _current = MutableStateFlow<AccountData?>(null)
    val current: StateFlow<AccountData?> = _current.asStateFlow()

    val auth = AuthRepository(authApi, env.session, googleToken, clientId)

    init {
        auth.canSwitchTo = ::canSwitchTo
        // 舊呼叫端留下的錄音錯誤歸給當下登入的帳號，不會跟著使用者換過去。
        com.toptomcruise.missy.v2.data.recording.RecordingRuntime.currentWorkspace = { _current.value?.workspaceId }
        // 更新後第一次開：先把舊檔歸給一個帳號，之後才有人開資料庫。
        files.attributeLegacy(auth.state.value.workspaceId)
        resync()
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
     */
    @Synchronized
    fun resync() {
        val state = auth.state.value
        val wanted = state.workspaceId?.takeIf { state.signedIn }
        if (_current.value?.workspaceId == wanted) return
        _current.value = wanted?.let(::group)
        _current.value?.let {
            // 回來就自己接著送：佇列裡還沒送出的修改用同一個 id 收尾，雲端只生效一次。
            env.scheduleFlush(0)
            it.requestReminderReschedule()
        }
    }

    fun requestReminderReschedule() {
        _current.value?.requestReminderReschedule()
    }

    private fun group(workspaceId: String): AccountData = groups.getOrPut(workspaceId) {
        val database = env.openDatabase(files.fileFor(workspaceId))
        val vault = Vault(database, env.clock)
        val api = env.api(workspaceId) { tokensFor(workspaceId) }
        val processing = ProcessingCoordinator(
            vault = vault,
            api = api,
            uploader = SegmentUploader(api) { vault.rememberedTerms() },
            clock = env.clock,
            onDraftReady = { draft -> env.onDraftReady(draft.draftId, draft.recordingId) },
        )
        val editor = DraftEditor(vault, api, env.clock, env.scheduleFlush)
        val sender = MutationSender(
            vault = vault,
            api = api,
            clock = env.clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
            onUnknown = { mutation -> editor.onUnknown(mutation) },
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
        )
        val data = AccountData(
            workspaceId = workspaceId,
            database = database,
            vault = vault,
            draftEditor = editor,
            mutationSender = sender,
            processing = processing,
            repository = repository,
            reminders = env.reminders(vault),
            scope = env.scope,
        )
        vault.todosChangedListener = { data.requestReminderReschedule() }
        data
    }

    /** 這一組的請求只有在目前登入的就是它時才拿得到 token；一次讀成一對，不是就當作沒登入。 */
    private fun tokensFor(workspaceId: String): String? =
        env.session.session()?.takeIf { it.workspaceId == workspaceId }?.token
}
