package com.toptomcruise.missy.v2.ui
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.TranscriptCoverage
import com.toptomcruise.missy.v2.data.terms.TermNews
import com.toptomcruise.missy.v2.data.brand.UNNAMED_BRAND_NAME
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactCloudBase
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.cloudBase
import com.toptomcruise.missy.v2.data.contact.savesThroughCloud
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactProblem
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.contact.ContactStore
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.state.confirmDisambiguatedContact
import com.toptomcruise.missy.v2.data.state.createCallContactWithName
import com.toptomcruise.missy.v2.data.state.undoCallPrefillOnline
import com.toptomcruise.missy.v2.data.contact.maskPhone
import com.toptomcruise.missy.v2.data.draft.RewriteChoice
import org.json.JSONArray
import org.json.JSONObject
import com.toptomcruise.missy.v2.data.deal.CrossBrandRetry
import com.toptomcruise.missy.v2.data.deal.DealAssignmentRetry
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealUpdateFailure
import com.toptomcruise.missy.v2.data.deal.DealUpdateSubmitResult
import com.toptomcruise.missy.v2.data.deal.FactActionKind
import com.toptomcruise.missy.v2.data.deal.NewBrandStart
import com.toptomcruise.missy.v2.data.deal.moveDraftBrand
import com.toptomcruise.missy.v2.data.deal.dealUpdateRequestId
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.state.DealFactState
import com.toptomcruise.missy.v2.data.state.DealFactUi
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.CalendarSettingsUi
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.DraftUi
import com.toptomcruise.missy.v2.data.state.DueUi
import com.toptomcruise.missy.v2.data.state.HomeUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.isTodoAskAction
import com.toptomcruise.missy.v2.data.state.hasLocalTranscript
import com.toptomcruise.missy.v2.data.state.readChatDeal
import com.toptomcruise.missy.v2.data.state.todoChanges
import com.toptomcruise.missy.v2.data.state.DRAFT_DELETE_UNDO_PREFIX
import com.toptomcruise.missy.v2.data.state.deleteDraft
import com.toptomcruise.missy.v2.data.state.deleteDraftPrompt
import com.toptomcruise.missy.v2.data.state.deleteSilentRecording
import com.toptomcruise.missy.v2.data.state.restoreDraftDeletion
import com.toptomcruise.missy.v2.data.state.NextEventUi
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.data.state.ProcessingUi
import com.toptomcruise.missy.v2.data.state.RecordingUi
import com.toptomcruise.missy.v2.data.state.RetryOutcome
import com.toptomcruise.missy.v2.data.state.DueReplyState
import com.toptomcruise.missy.v2.data.state.GmailConnectFailure
import com.toptomcruise.missy.v2.data.state.GmailConnectResult
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.data.state.GmailConnectionUi
import com.toptomcruise.missy.v2.data.state.GmailDisconnectResult
import com.toptomcruise.missy.v2.data.state.SourcePanelUi
import com.toptomcruise.missy.v2.data.state.SkippedCallsUi
import com.toptomcruise.missy.v2.data.state.SkipRuleAddOutcome
import com.toptomcruise.missy.v2.data.state.addSkipRuleFromSkippedCall
import com.toptomcruise.missy.v2.data.state.cancelSkipRule
import com.toptomcruise.missy.v2.data.state.undoSkipRule
import com.toptomcruise.missy.v2.data.judgement.SKIP_RULE_UNDO_PREFIX
import com.toptomcruise.missy.v2.data.state.TranscriptUi
import com.toptomcruise.missy.v2.data.state.SyncUi
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.AuthState
import com.toptomcruise.missy.v2.data.auth.GmailAuthOutcome
import com.toptomcruise.missy.v2.data.auth.LogoutAllResult
import com.toptomcruise.missy.v2.data.auth.SignInFailure
import com.toptomcruise.missy.v2.data.draft.LetterActionAvailability
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.handoff.AndroidRecorderHelperGateway
import com.toptomcruise.missy.v2.data.handoff.LastHandoffReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperGateway
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReading
import com.toptomcruise.missy.v2.data.recording.PendingRecordingStart
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.localSourceRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
private const val LOGGED_OUT_ALL_MESSAGE = "已登出所有裝置，這台也要重新登入"
private const val GMAIL_CANCELLED_MESSAGE = "沒有連上 Gmail，原本的狀態沒變。"
private const val GMAIL_AUTH_FAILED_MESSAGE = "Google 授權沒有成功，再試一次就好。"
/** 本機草稿「稍後」的復原快訊用這個前綴；不是同步 mutation id。 */
private const val DRAFT_SNOOZE_UNDO_PREFIX = "draft-snooze:"
private const val TERM_UNDO_PREFIX = "term-learned:"
private fun List<String>.quoted() = joinToString("") { "「$it」" }
/** 票 #224：更新狀況輸入上限與契約 CreateDealUpdateRequest.text 相同（1–4000 字）。 */
private const val MAX_STATUS_UPDATE_CHARS = 4_000
private const val NOTICE_TODO_CHARS = 22
/** 希望卡「稍後」：明天 09:00 台北時間再問，由手機換算成絕對時間。 */
private val FACT_SNOOZE_ZONE: ZoneId = ZoneId.of("Asia/Taipei")
private const val FACT_SNOOZE_HOUR = 9
/**
 * 資料層與畫面之間的唯一轉接頭：只讀 MissyRepository 的 Flow、只呼叫它的動作函式。
 * 畫面不碰網路與資料庫；寄出排在 T3，T1 沒有任何寄出入口。
 */
class T1Presenter(
    repository: MissyRepository?,
    private val auth: AuthRepository,
    private val context: Context,
    private val scope: CoroutineScope,
    /** 正式路徑與資料層共用同一個時鐘；測試用固定時鐘推過稍後到期時間。 */
    private val clock: Clock = Clock.System,
    /** 票 #183：助手查詢與開啟的系統邊界；測試注入替身，正式路徑走 Android gateway。 */
    private val callHelperGateway: RecorderHelperGateway = AndroidRecorderHelperGateway(context.applicationContext),
    private val zone: ZoneId = ZoneId.systemDefault(),
    /** 票 #230：測試可注入會失敗的聯絡人本機儲存；正式路徑走 repository 的 Vault。 */
    private val contactStore: ContactStore? = null,
    /** 票 #224：只有按「貼上」才讀剪貼簿；啟動與聚焦都不讀。 */
    private val clipboardText: () -> String? = {
        val manager = context.applicationContext.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        manager?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context.applicationContext)?.toString()
    },
) : T1Actions {
    private val _ui = MutableStateFlow(T1Ui())
    val ui: StateFlow<T1Ui> = _ui.asStateFlow()
    var requestMicrophone: () -> Unit = {}
    var requestNotifications: (() -> Unit)? = null
    /** 票 #192：名片掃描的系統邊界（權限、相機、選照片、設定）；測試注入替身。 */
    internal var cardRecognizer: suspend (Context, android.net.Uri) -> com.toptomcruise.missy.v2.ocr.CardOcrResult = { ctx, uri ->
        com.toptomcruise.missy.v2.ocr.CardOcrEngine.recognize(ctx, uri)
    }
    var requestCardCamera: () -> Unit = {}
    var requestCardPhotoPicker: () -> Unit = {}
    var openCardCameraSettings: () -> Unit = {}
    private var notificationAsked = false
    private var micDenied = false
    /** 剛按完登出所有裝置：回到登入畫面時多一句說明，開始登入或登入完成就收掉。 */
    private var loggedOutAll = false
    private var home: HomeUi? = null
    private var skippedCalls: SkippedCallsUi? = null
    private var processing: ProcessingUi? = null
    private var draft: DraftUi? = null
    private var due: DueUi? = null
    private var loadedTranscript: TranscriptUi? = null
    /** 換頁不清快取（同一場不會重新發送），只認畫面上這一場。 */
    private val transcript: TranscriptUi?
        get() = loadedTranscript?.takeIf { it.recordingId == shownRecording(_ui.value.screen, processingId.value, recordingId.value) }
    /** 畫面上是哪一場：處理頁認它打開的那一場，其他頁認草稿或逐字稿頁的那一場。 */
    private fun shownRecording(screen: T1Screen, processing: String?, opened: String?): String? =
        if (screen == T1Screen.Processing) processing else opened
    /** 詞表裡已記住的正確寫法；直接訂閱詞表，不靠逐字稿載到沒。 */
    private var rememberedWords: Set<String> = emptySet()
    private var recording: RecordingUi? = null
    private var sync = SyncUi(true, 0)
    private var authState: AuthState = auth.state.value
    /** 系統的通知權限；回到前景時重讀，首頁那張提示卡才會跟著收掉。 */
    private var notificationsAllowed: Boolean = notificationsAllowedNow()
    private val draftId = MutableStateFlow<String?>(null)
    /** 品牌頁正在看哪一個品牌；換帳號整組清掉。 */
    private val brandId = MutableStateFlow<String?>(null)
    private var brandPage: BrandPageUi? = null
    /** 個案頁（S9）正在看哪一案；返回品牌或回首頁就清掉。 */
    private var openedDealId: String? = null
    // ------------------------------------------------------------ 票 #224 更新狀況
    private data class StatusDraft(
        var text: String,
        var alert: StatusUpdateAlertUi = StatusUpdateAlertUi.NONE,
        var leaveConfirm: Boolean = false,
    )
    private data class StatusSending(
        val dealId: String,
        val text: String,
        val atMs: Long,
        val requestId: String,
        val token: Long,
    )
    private data class StatusPagerState(val dealId: String, val suggestionId: String, val index: Int = 0)
    private var statusComposeDealId: String? = null
    private var statusPager: StatusPagerState? = null
    private val statusDrafts = mutableMapOf<String, StatusDraft>()
    private val statusSending = mutableMapOf<String, StatusSending>()
    /** 票 #413：建議和你填的不一樣時，按了「用這次」的項目序號。 */
    private val statusUseNew = mutableMapOf<String, Set<Int>>()
    private val statusEpoch = mutableMapOf<String, Int>()
    private var statusRequestSeq = 0L
    /** 票 #340：上一頁紀錄；換帳號整份丟掉。 */
    private val history = PageHistory()
    /** 同一段文字在同一 session 內固定同一個送出編號；重開 App 是新的 session，不會撞到已套用的舊編號。 */
    private val statusSessionSalt = java.util.UUID.randomUUID().toString().take(12)
    private var mailPickerOpen = false
    private var mailPickerLetterId: String? = null
    private var mailPickerRowIndex: Int? = null
    private var mailPendingEmail: PendingRowEmail? = null
    private var mailFailedMessage: String? = null
    private var mailFailedLetterId: String? = null
    private var mailChangedMessage: String? = null
    private var mailChangedLetterId: String? = null
    /** 待補 Email 綁定信稿、那一列與進入時的整份名單；選了聯絡人再記聯絡人編號，重試只重送信稿。 */
    private data class PendingRowEmail(
        val draftId: String,
        val letterId: String,
        val rowIndex: Int,
        val baseRecipients: List<Recipient>,
        val text: String = "",
        val contactId: String? = null,
        val contactName: String? = null,
        val savedEmail: String? = null,
        /** 票 #292：挑這位聯絡人時看到的雲端版本。 */
        val contactBase: ContactCloudBase? = null,
        /** 票 #292：存回撞到別的手機的修改，那一列顯示雲端現在的內容。 */
        val cloudNotice: ContactCloudNoticeView? = null,
    )
    private var mailContactSaving = false
    /** 通知點進來的那一件；null 代表不在那一頁。 */
    private val dueTodoId = MutableStateFlow<String?>(null)
    private var dueRequest = 0
    private val processingId = MutableStateFlow<String?>(null)
    private val recordingId = MutableStateFlow<String?>(null)
    private var noticeJob: Job? = null
    /** 已經按過重試、還在等快照換掉的舊 clientMutationId；成功後永遠留著，換帳號整組清掉。 */
    private val retries = mutableSetOf<String>()
    /** 單件待辦頁的改期限區；狀態只從資料層推導（佇列那一筆回覆與卡片版號），這裡只留畫面那一次打開的選擇。 */
    private var dueEdit: DueEditView? = null
    /** 「已改好」成立時卡片的版號；版本再變（別台、補拉）就回到一般顯示。 */
    private var dueDoneRevision: Long? = null
    /** 這一頁第一次拿到資料時，從佇列還原等待／被拒絕；之後收起來就不會自己再長回來。 */
    private var dueEditDerived = false
    /** 這一次打開的單件頁上按過稍後的那一件；重新打開就清掉。 */
    private var snoozedOnDuePage: String? = null
    private var playbackJob: Job? = null
    private var player: MediaPlayer? = null
    internal fun activePlayerForTest(): MediaPlayer? = player
    private var recordingNavigation = RecordingNavigation()
    // ------------------------------------------------------------ 票 #60 Gmail 連接
    private var gmailState: GmailConnectionUi = GmailConnectionUi()
    private var gmailBusy = false
    private var gmailReconnectAttempt = false
    private var gmailMessage: String? = null
    private var gmailRetryAvailable = false
    private var gmailDisconnectVisible = false
    private var gmailDisconnectBusy = false
    private var gmailDisconnectError: String? = null
    /** 這趟 Google 授權是為哪一個帳號發起的；換帳號後晚到的回應不寫進新帳號。 */
    private var gmailAttemptWorkspace: String? = null
    // ------------------------------------------------------------ 票 #183 通話自動錄音
    /** 最近一次助手查詢結果；null＝還沒回覆（顯示正在確認）。 */
    private var callHelperReading: RecorderHelperReading? = null
    /** 使用者主動重查中顯示正在確認；前景背景重查保留已確認畫面不閃動。 */
    private var callHelperChecking = true
    private var callHelperLastHandoff: LastHandoffReading = LastHandoffReading.None
    /** onForeground 已要求查詢後，換帳號重新綁定時要替新帳號重查一次。 */
    private var callHelperRequested = false
    /** 每次查詢的序號：舊回應晚到或換帳號後一律丟棄。 */
    private var callHelperGeneration = 0L
    private var callHelperSheet: CallHelperSheetKind? = null
    /** MainActivity 在使用者按連接時提供 Google 授權畫面；Presenter 只收結果，不保存 Activity。 */
    var requestGmailAuthorization: () -> Unit = {}
    // ------------------------------------------------------------ 票 #185 讀手機行事曆
    private var calendarState: CalendarSettingsUi = CalendarSettingsUi()
    private var calendarPage: CalendarPage = CalendarPage.NONE
    internal val meetingPrep = MeetingPrepController(boundScope = { boundScope }, repository = { repository }, online = { _ui.value.home.online }, onNavigateOpen = { turnPage { _ui.value = _ui.value.copy(screen = T1Screen.MeetingPrep) } }, onNavigateBack = ::leavePage, onOpenDeal = ::openDealOf, onOpenTodo = ::openTodoById, onOpenDraft = { id -> openDraftById(id, DraftTab.Summary) }, onStartRecording = ::startRecordingForOccurrence, onNotice = ::notice, onOpenNote = { b, d, n -> openDealOf(b, d); notes.openWhenLoaded(d, n) })
    /** 已經跳過「下一場已更新」快訊的版本（同識別＋新起訖）；只留記憶體，綁新帳號就清掉。 */
    private var announcedNextUpdate: String? = null
    /** MainActivity 在使用者按「允許讀取」時提供系統權限視窗；Presenter 只收結果。 */
    var requestCalendarPermission: () -> Unit = {}
    var requestArmedMicrophone: () -> Unit = {}; var requestArmedNotifications: () -> Unit = {}
    private var pendingArmedEnable = false
    /** 目前帳號那一組的資料入口；沒登入就是 null，畫面只停在上面的登入卡。 */
    private var repository: MissyRepository? = null
    private var bound: Job? = null
    /** 這次綁定開始、在換組時一起取消的範圍：跟帳號有關的協程都跑在這裡。 */
    private var boundScope: CoroutineScope = CoroutineScope(Job())
    private val _boundWorkspace = MutableStateFlow<String?>(null)
    /** 畫面用來確認「畫的這一組就是 presenter 綁的那一組」；還沒對上就不畫上一個帳號的內容。 */
    val boundWorkspace: StateFlow<String?> = _boundWorkspace.asStateFlow()
    private val dealNames = DealNameController(
        repository = { this.repository }, host = this, page = { brandPage }, openedDealId = { openedDealId },
        currentScreen = { _ui.value.screen }, currentBrandId = { brandId.value }, online = { sync.online },
        keepStatusText = { dealId, text -> statusDrafts.getOrPut(dealId) { StatusDraft(text) } },
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, notify = { notice(it) },
    )
    private val dealStages = DealStageController(
        repository = { this.repository }, page = { brandPage }, currentScreen = { _ui.value.screen },
        openedDealId = { openedDealId }, online = { sync.online },
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, notify = { notice(it) },
    )
    private val dealCloses = DealCloseController(
        repository = { this.repository }, page = { brandPage }, currentScreen = { _ui.value.screen },
        openedDealId = { openedDealId }, online = { sync.online },
        today = { java.time.Instant.ofEpochMilli(clock.nowMs()).atZone(zone).toLocalDate() },
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, notify = { notice(it) },
        notifyUndo = { message, token -> noticeWithUndo(message, token) },
    )
    private val dealProgressEdits = DealProgressController(
        repository = { this.repository }, page = { brandPage }, currentScreen = { _ui.value.screen },
        openedDealId = { openedDealId }, online = { sync.online }, launchBound = { block -> boundScope.launch { block() } },
        rebuild = { rebuild() }, notify = { notice(it) }, notifyUndo = { message, token -> noticeWithUndo(message, token) },
    )
    private val draftAutoActions = DraftAutoActionsController(
        repository = { this.repository }, online = { sync.online },
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, notify = { notice(it) },
    )
    private val notes = NoteController(
        repository = { this.repository }, page = { brandPage }, currentScreen = { _ui.value.screen },
        openedDealId = { openedDealId }, online = { sync.online },
        today = { java.time.Instant.ofEpochMilli(clock.nowMs()).atZone(zone).toLocalDate() },
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, notify = { notice(it) },
    )
    private val brandNotes = BrandNoteController(
        repository = { this.repository }, page = { brandPage }, currentScreen = { _ui.value.screen },
        online = { sync.online },
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, notify = { notice(it) },
    )
    private val brandNames = BrandNameController(
        repository = { this.repository }, currentScreen = { _ui.value.screen }, online = { sync.online },
        currentBrandId = { brandId.value }, currentBrandName = { brandPage?.brandDisplayName.orEmpty() },
        openBrand = { openBrand(it) }, launchBound = { block -> boundScope.launch { block() } },
        rebuild = { rebuild() }, notify = { notice(it) },
    )
    private val contactEditor = ContactEditorController(
        repository = { this.repository },
        store = { contactStore ?: this.repository },
        knownBrands = { this.repository?.knownBrands() ?: emptyList() },
        brandPageName = { id ->
            if (id == _ui.value.brandPage?.brandId) _ui.value.brandPage?.brandDisplayName.orEmpty() else ""
        },
        currentScreen = { _ui.value.screen },
        currentBrandId = { brandId.value.orEmpty() },
        currentOpenedDealId = { openedDealId },
        restoreOrigin = { screen, brand, dealId ->
            if (brand.isNotBlank()) brandId.value = brand
            if (screen == T1Screen.Deal && dealId != null) openedDealId = dealId
            _ui.value = _ui.value.copy(screen = screen)
        },
        launchBound = { block -> boundScope.launch { block() } },
        isBoundTo = { repo -> this.repository === repo },
        rebuild = { rebuild() },
        notify = { notice(it) },
        notifyUndo = { message, id -> noticeWithUndo(message, id) },
        clearUndoNotice = { id -> clearUndoNotice(id) },
        context = context,
        recognizeCard = { uri -> cardRecognizer(context, uri) },
    )
    override val contactCards: ContactCardActions get() = contactEditor.cards
    private val segmentActions = ProcessingSegmentActions({ this.repository }, { block -> boundScope.launch { block() } }, { rebuild() }, ::notice)
    private val watches = WatchController { this.repository }; override fun startBrief(itemId: String, kind: com.toptomcruise.missy.v2.data.brief.BriefActionKind) = repository.startBrief(itemId, kind, ::noticeWithUndo); override fun retryBrief(clientMutationId: String) = repository.retryBrief(clientMutationId, scope); override fun actOnPendingMail(mailId: String, kind: com.toptomcruise.missy.v2.PendingMailActionKind, brandId: String, brandName: String) = repository.actOnPendingMail(mailId, kind, brandId, brandName, scope, ::notice); override fun ackGmailExpiryNotice() = repository.ackGmailExpiryNotice(scope); override fun startImportOpportunity(opportunityId: String, kind: com.toptomcruise.missy.v2.data.brandimport.OpportunityActionKind) = repository.startImportOpportunity(opportunityId, kind, ::noticeWithUndo); override fun retryImportOpportunity(clientMutationId: String) = repository.retryImportOpportunity(clientMutationId, scope); override fun updateWatch(watchId: String, request: com.toptomcruise.missy.v2.UpdateWatchRequest) { scope.launch { watches.update(watchId, request).onFailure { notice(it.message ?: "更新失敗，請稍後再試") }; rebuild() } }; override fun stopWatch(watchId: String) { scope.launch { watches.stop(watchId).onFailure { notice(it.message ?: "停掉失敗，請稍後再試") }; rebuild() } }; override fun resumeWatch(watchId: String) { scope.launch { watches.resume(watchId).onFailure { notice(it.message ?: "復原失敗，請稍後再試") }; rebuild() } }
    private val todoAsks = TodoAskController({ this.repository }, { sync.online }, { block -> boundScope.launch { block() } }, { rebuild() }) { clock.nowMs() }
    /** 票 #495：自我介紹；收音畫面與改內容面板也走它。 */
    private val profile = ChatProfile({ this.repository }, { sync.online }, { block -> boundScope.launch { block() } }, { rebuild() }) { clock.nowMs() }; private val companyInfo = ChatCompanyInfo({ this.repository }, { rebuild() }) { clock.nowMs() }; private val companyLibrary: CompanyInfoLibraryPage = CompanyInfoLibraryPage({ this.repository }, { sync.online }, { block -> boundScope.launch { block() } }, { rebuild() }, { clock.nowMs() }, object : CompanyInfoLibraryPage.Host { override fun show() { if (_ui.value.screen == T1Screen.CompanyInfo) rebuild() else turnPage { _ui.value = _ui.value.copy(screen = T1Screen.CompanyInfo, sheet = null); rebuild() } }; override fun leave() = leavePage(); override fun openChat(invitation: String?) { invitation?.let(chat::invite); openMissy() }; override fun closeChat() = closeMissy(); override fun notice(message: String) = this@T1Presenter.notice(message); override fun noticeWithUndo(message: String, undoId: String) = this@T1Presenter.noticeWithUndo(message, undoId) })
    private var profileMicPending = false
    private val chat = ChatController(
        repository = { this.repository }, brandNames = brandNames,
        contacts = ChatContacts({ this.repository }, contactEditor.cards, brandNames) { clock.nowMs() },
        deals = ChatDeals({ this.repository }, brandNames, dealNames) { clock.nowMs() },
        todos = ChatTodos({ this.repository }, brandNames, dealNames, DealTodoController({ this.repository }, ::toSync)) { clock.nowMs() },
        found = ChatFound({ this.repository }, DealTodoController({ this.repository }, ::toSync), brandNames, dealNames, contactEditor.cards, { block -> boundScope.launch { block() } }, { rebuild() }) { clock.nowMs() },
        sources = ChatSources({ this.repository }, { missyStep != null && foreground }, { openChatOrigin(it, this, notes::openWhenLoaded) }, { block -> boundScope.launch { block() } }, { rebuild() }) { clock.nowMs() }, watches = watches,
        currentBrandId = { brandId.value?.takeIf { _ui.value.screen == T1Screen.Brand || _ui.value.screen == T1Screen.Deal } },
        startRecording = { (_ui.value.home.run { recording != null || interrupted != null } || this.repository.canStartRecording()).also { missyRecord() } },
        updateStatus = { dealId -> updateStatusFor(this.repository?.brandsWithDeals().orEmpty(), dealId, ::missyPickDeal, ::missyUpdateStatus) },
        profile = profile, companyInfo = companyInfo, moveDraftBrand = MissyRepository::moveDraftBrand, attended = { missyStep != null && foreground }, online = { sync.online }, answerTodoAsk = todoAsks::answerTyped,
        launchBound = { block -> boundScope.launch { block() } }, rebuild = { rebuild() }, clock = { clock.nowMs() },
    )
    init {
        _ui.value = _ui.value.copy(
            home = HomeView(signedIn = auth.state.value.signedIn, loaded = false),
            login = LoginView(canSignIn = !auth.state.value.missingClientId),
            callHelper = callHelperView(),
        )
        auth.state.onEach {
            authState = it
            rebuild()
        }.launchIn(scope)
        bind(repository)
    }
    /**
     * 綁到目前帳號那一組。換帳號時整份畫面狀態都丟掉：回首頁，開著的草稿、打到一半的字、
     * 稍後與送出中都不得留到下一組。沒登入就沒有資料來源。
     */
    fun bind(next: MissyRepository?) {
        if (next === repository) return
        // 登出或換帳號：原帳號的聯絡人表單草稿清掉，不帶到新帳號也不跳提示。
        repository?.clearContactEditorDraft()
        repository?.clearNewBrandDraftState()
        next?.clearNewBrandDraftState()
        // 換帳號／登出：上一個帳號的待開始請求立刻取消，晚到的權限／空間回呼不能再拿它開錄音。
        repository?.let { old -> runCatching { old.clearPendingRecordingStart() } }
        bound?.cancel()
        stopPlayback()
        noticeJob?.cancel()
        repository = next
        home = null
        skippedCalls = null
        draft = null
        due = null
        dueEdit = null
        dueDoneRevision = null
        dueEditDerived = false
        processing = null
        loadedTranscript = null
        rememberedWords = emptySet()
        recording = null
        brandPage = null
        brandId.value = null
        brandNames.reset()
        chat.reset(); todoAsks.reset(); companyLibrary.reset()
        dealNames.reset()
        dealStages.reset()
        dealCloses.reset()
        dealProgressEdits.reset()
        draftAutoActions.reset()
        notes.reset()
        brandNotes.reset()
        openedDealId = null
        statusComposeDealId = null
        statusPager = null
        history.clear()
        statusDrafts.clear()
        statusSending.clear()
        statusUseNew.clear()
        statusEpoch.clear()
        statusRequestSeq = 0
        contactEditor.reset()
        mailPickerOpen = false
        mailPickerLetterId = null
        mailPickerRowIndex = null
        mailPendingEmail = null
        mailFailedMessage = null
        mailFailedLetterId = null
        mailChangedMessage = null
        mailChangedLetterId = null
        draftId.value = null
        dueTodoId.value = null
        dueRequest = 0
        processingId.value = null
        recordingId.value = null
        retries.clear()
        recordingNavigation = RecordingNavigation()
        startingRecording = false
        missyStep = null
        sync = SyncUi(true, 0)
        gmailState = GmailConnectionUi()
        gmailBusy = false
        gmailReconnectAttempt = false
        gmailMessage = null
        gmailRetryAvailable = false
        gmailDisconnectVisible = false
        gmailDisconnectBusy = false
        gmailDisconnectError = null
        gmailAttemptWorkspace = null
        calendarState = CalendarSettingsUi(); calendarPage = CalendarPage.NONE; meetingPrep.resetForAccountSwitch()
        pendingArmedEnable = false
        announcedNextUpdate = null
        // 換帳號／登出立刻清掉舊的助手畫面與晚到的回應；上次交接也依新帳號金庫重讀。
        callHelperGeneration++
        callHelperReading = null
        callHelperChecking = true
        callHelperLastHandoff = LastHandoffReading.None
        callHelperSheet = null
        if (next != null) loggedOutAll = false
        val state = auth.state.value
        _ui.value = T1Ui(
            // 沒登入就沒有要讀的東西：直接顯示登入卡，不要卡在「正在讀取首頁」。
            home = HomeView(signedIn = state.signedIn, loaded = next == null),
            login = LoginView(
                canSignIn = !state.missingClientId,
                message = if (next == null && loggedOutAll) LOGGED_OUT_ALL_MESSAGE else null,
            ),
            callHelper = callHelperView(),
        )
        val source = next ?: run {
            _boundWorkspace.value = null
            boundScope = CoroutineScope(Job())
            return
        }
        _boundWorkspace.value = source.workspaceId
        val subscriptions = Job(scope.coroutineContext[Job])
        bound = subscriptions
        val jobs = scope + subscriptions
        boundScope = CoroutineScope(scope.coroutineContext + subscriptions)
        bindRecordingEvents(
            source = source,
            scope = jobs,
            navigation = { recordingNavigation },
            currentScreen = { _ui.value.screen },
            onRecording = { if (it != null || recording != null) startingRecording = false; recording = it; rebuild() },
            onEnterRecording = { contactEditor.runAfterGuard { turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Recording) } } },
            onProcessEnded = { id -> contactEditor.runAfterGuard { showProcessing(id) } },
            onShortDiscarded = { id, token -> goHomeAfterShortRecording(id); token?.let { noticeWithUndo(SHORT_RECORDING_DISCARDED_MESSAGE, it) } },
        )
        source.recordingError.onEach {
            if (it != null) startingRecording = false
            rebuild()
        }.launchIn(jobs)
        source.sync().onEach {
            val reconnected = it.online && !sync.online
            sync = it
            if (reconnected && _ui.value.screen == T1Screen.BrandList) source.refreshBrandList() else if (reconnected && _ui.value.screen == T1Screen.CompanyInfo) companyLibrary.refresh()
            rebuild()
        }.launchIn(jobs)
        // 改期限的回執在資料層落地時就重算一次：畫面不必等下一張快照，也不靠自己記旗標。
        source.dueReplies.onEach {
            rebuild()
        }.launchIn(jobs)
        source.skippedCallsFlow().onEach {
            skippedCalls = it
            rebuild()
        }.launchIn(jobs)
        source.home().onEach {
            home = it
            rebuild()
            announceNextEventUpdate(it)
        }.launchIn(jobs)
        draftId.flatMapLatest { id -> if (id == null) flowOf<DraftUi?>(null) else source.draft(id) }
            .onEach {
                draft = it
                if (it != null) {
                    recordingId.value = it.draft.recordingId.ifEmpty { null }
                }
                rebuild()
            }.launchIn(jobs)
        dueTodoId.flatMapLatest { id -> if (id == null) flowOf<DueUi?>(null) else source.due(id) }
            .onEach { value ->
                val id = dueTodoId.value
                if (value == null && id != null && _ui.value.screen == T1Screen.Due) {
                    // 補拉正在換這份草稿的卡時可能短暫讀不到：先保留舊畫面，重讀真的不在才回首頁。
                    boundScope.launch {
                        val target = withContext(Dispatchers.IO) { runCatching { source.dueTarget(id) }.getOrNull() }
                        if (dueTodoId.value != id || _ui.value.screen != T1Screen.Due) return@launch
                        if (target != null) {
                            due = target
                        } else {
                            contactEditor.runAfterGuard {
                                due = null
                                dueTodoId.value = null
                                _ui.value = _ui.value.copy(screen = T1Screen.Home, due = null)
                                notice("這件待辦暫時打不開")
                            }
                        }
                        rebuild()
                    }
                    return@onEach
                }
                due = value
                rebuild()
            }.launchIn(jobs)
        processingId.flatMapLatest { id -> if (id == null) flowOf<ProcessingUi?>(null) else source.processing(id) }
            .onEach {
                processing = it
                rebuild()
            }.launchIn(jobs)
        combine(_ui.map { it.screen }, processingId, recordingId, ::shownRecording)
            .distinctUntilChanged()
            .flatMapLatest { id -> if (id == null) flowOf<TranscriptUi?>(null) else source.transcript(id) }
            .onEach {
                loadedTranscript = it
                rebuild()
            }.launchIn(jobs)
        source.rememberedWords().onEach {
            rememberedWords = it
            rebuild()
        }.launchIn(jobs)
        source.dealNotices.onEach { message ->
            if (_boundWorkspace.value == source.workspaceId) notice(message)
        }.launchIn(jobs)
        source.termLearning.news.onEach { news ->
            // 票 #578：不蓋掉別的「復原」，也不在背景白白跳完。
            while (!foreground || _ui.value.notice?.undo != null) delay(500)
            if (_boundWorkspace.value == source.workspaceId) when (news) {
                is TermNews.Learned -> noticeWithUndo("記住${news.words.quoted()}，下次照這樣寫", TERM_UNDO_PREFIX + news.token)
                is TermNews.Full -> notice("記住的詞已滿，這次沒記${news.words.quoted()}")
            }
        }.launchIn(jobs)
        source.brandCatalogRevision.onEach {
            contactEditor.syncKnownBrands()
            rebuild()
        }.launchIn(jobs)
        source.brandListRead.onEach { rebuild() }.launchIn(jobs)
        source.contactsRevision.onEach { rebuild() }.launchIn(jobs)
        source.todoChanges().onEach { rebuild() }.launchIn(jobs)
        source.contactCloud.deletes.notices.onEach { notice(it) }.launchIn(jobs)
        brandId.flatMapLatest { id -> if (id == null) flowOf<BrandPageUi?>(null) else source.brand(id) }
            .onEach {
                brandPage = it
                rebuild()
            }.launchIn(jobs)
        source.gmailConnection.onEach {
            gmailState = it
            if (it.state == GmailConnectionStateUi.CONNECTED && !gmailBusy && gmailRetryAvailable) {
                // 例如回應遺失後重新查詢發現雲端其實已連接：舊的失敗訊息與重試提示收掉。
                gmailMessage = null
                gmailRetryAvailable = false
            }
            rebuild()
        }.launchIn(jobs)
        source.calendar.onEach {
            calendarState = it
            syncCalendarPage()
            rebuild()
        }.launchIn(jobs)
        contactEditor.restoreDraft(source)
        refreshGmailInBackground(source)
        refreshContactsInBackground(source)
        if (callHelperRequested) startCallHelperLookup(showChecking = true)
    }
    private fun refreshGmailInBackground(source: MissyRepository) {
        boundScope.launch(Dispatchers.IO) { runCatching { source.refreshGmailConnection() } }
    }
    private fun refreshBrandsInBackground(source: MissyRepository) {
        boundScope.launch(Dispatchers.IO) { runCatching { source.refreshBrandCatalog() } }
    }
    /** 登入／開 App：先補品牌目錄再拉聯絡人清單合併（背景執行，不擋畫面）。 */
    private fun refreshContactsInBackground(source: MissyRepository) {
        boundScope.launch(Dispatchers.IO) { runCatching { source.syncContacts() } }
    }
    /** 補拉所有品牌的案子時不重複開一次（面板連點不會打兩次雲端）。 */
    private var loadingAllDeals = false
    private fun rebuild() {
        syncDueEdit()
        val homeView = home?.let { toHome(it) }
            ?: HomeView(signedIn = authState.signedIn, loaded = repository == null)
        val draftView = draft?.let { toDraft(it) }
        val pendingMail = mailPendingEmail
        if (pendingMail != null && (draftView?.draftId != pendingMail.draftId || _ui.value.screen != T1Screen.Draft)) {
            clearMailTransient()
        } else if (mailPickerOpen && (draftView == null || _ui.value.screen != T1Screen.Draft)) {
            clearMailTransient()
        }
        val processingView = processing?.let { toProcessing(it) }
        val brandView = brandPage?.let(::toBrandPage)
        val dealView = openedDealId?.let { id -> brandView?.deals?.firstOrNull { it.dealId == id } }
        val currentDealId = openedDealId
        val statusComposeView = statusComposeDealId
            ?.takeIf { it == currentDealId && _ui.value.screen == T1Screen.Deal }
            ?.let { id ->
                statusDrafts[id]?.let { draft ->
                    StatusUpdateComposeView(
                        dealId = id,
                        text = draft.text,
                        alert = draft.alert,
                        leaveConfirm = draft.leaveConfirm,
                    )
                }
            }
        val statusProcessingView = currentDealId?.let { id ->
            statusSending[id]?.let { StatusUpdateProcessingView(id, it.text, T1Format.dateTime(it.atMs, zone)) }
        }
        val updateCards = currentDealId?.let { id -> dealUpdateCards(id, dealView) }.orEmpty()
        val pagerState = statusPager?.takeIf { it.dealId == currentDealId && _ui.value.screen == T1Screen.Deal }
        val pagerView = pagerState?.let { state -> statusPagerView(state, dealView, brandView?.brandDisplayName.orEmpty()) }
        if (pagerState != null && pagerView == null) statusPager = null
        // 跟案情同一份投影；另外讀記憶體會配上還沒重畫的舊案情（票 #328）。
        val skipped = brandPage?.deals?.firstOrNull { it.dealId == currentDealId }?.updateSkipped.orEmpty()
        val skippedViews = dealUpdateSkippedViews(skipped, dealView, repository)
        val applyActive = currentDealId?.let { repository?.hasActiveStatusUpdateApply(it) } == true
        _ui.value = _ui.value.copy(
            missy = missyView(),
            skipped = skippedCalls?.toView() ?: SkippedView(), companyInfo = companyLibrary.view(),
            home = homeView.copy(
                microphoneDenied = micDenied || (homeView.recording?.error != null),
                notificationDenied = !notificationsAllowed,
            ),
            recording = recording?.let { toRecording(it) },
            processing = processingView,
            draft = draftView,
            brandPage = brandView,
            brandList = if (_ui.value.screen == T1Screen.BrandList) brandNames.list() else null,
            brandNamePanel = brandNames.panelView(),
            dealNamePanel = dealNames.panelView(),
            dealStagePanel = dealStages.panelView(),
            expectedClosePanel = dealCloses.panelView(),
            expectedCloseBusy = dealCloses.deciding,
            dealProgressBusy = dealProgressEdits.busy || draftAutoActions.busy,
            noteEditor = notes.view(),
            brandNotePanel = brandNotes.view(),
            updateRecord = updateRecordView(dealView),
            dealPage = dealView, watches = repository?.watches?.watches?.value.orEmpty(),
            statusCompose = statusComposeView,
            statusProcessing = statusProcessingView,
            dealUpdates = updateCards,
            statusPager = pagerView,
            dealUpdateSkipped = skippedViews,
            statusApplyActive = applyActive,
            contactEditor = contactEditor.state,
            contactCard = contactEditor.state?.contactId?.let(contactEditor.cards::state),
            mailContacts = buildMailContacts(draftView),
            due = due?.let(::toDue),
            dueEdit = dueEdit,
            transcript = transcript?.let { toTranscript(it, draft) },
            sync = SyncView(sync.online, sync.pendingMutations),
            login = _ui.value.login.copy(canSignIn = !authState.missingClientId),
            gmail = GmailView(
                state = gmailState.state,
                email = gmailState.email,
                busy = gmailBusy,
                message = gmailMessage,
                retryAvailable = gmailRetryAvailable && repository?.hasGmailRetry() == true,
                disconnectConfirmVisible = gmailDisconnectVisible,
                disconnecting = gmailDisconnectBusy,
                disconnectError = gmailDisconnectError,
            ),
            armed = home?.armed ?: com.toptomcruise.missy.v2.data.armed.ArmedPageUi(),
            calendar = calendarView(),
            calendarPage = calendarPage,
            callHelper = callHelperView(),
            callHelperSheet = callHelperSheet,
        )
    }
    private fun calendarView(): CalendarView {
        val state = calendarState
        val summary = when {
            !state.allowed -> "未允許"
            state.readFailed -> "讀取失敗"
            state.catalogLoaded -> numberWithUnit(state.selectedCount, "個")
            else -> "已允許"
        }
        return CalendarView(
            allowed = state.allowed,
            readFailed = state.readFailed,
            calendars = state.calendars.map { CalendarRowView(it.id, it.displayName, it.accountName, it.selected) },
            selectedCount = state.selectedCount,
            summaryLabel = summary,
            lastSuccessLabel = state.lastSuccessAtMs?.let { T1Format.started(it, clock.nowMs()) },
            catalogLoaded = state.catalogLoaded,
        )
    }
    /** 子頁跟著同一份行事曆狀態走：撤銷權限一律回未允許、讀取失敗自動停到 C13、重試成功回 C12。 */
    private fun syncCalendarPage() {
        calendarPage = when (calendarPage) {
            CalendarPage.NONE -> CalendarPage.NONE
            CalendarPage.NOT_ALLOWED -> if (!calendarState.allowed) CalendarPage.NOT_ALLOWED else if (calendarState.readFailed) CalendarPage.READ_FAILED else CalendarPage.SELECTION
            CalendarPage.SELECTION -> when {
                !calendarState.allowed -> CalendarPage.NOT_ALLOWED
                calendarState.readFailed -> CalendarPage.READ_FAILED
                else -> CalendarPage.SELECTION
            }
            CalendarPage.READ_FAILED -> when {
                !calendarState.allowed -> CalendarPage.NOT_ALLOWED
                !calendarState.readFailed -> CalendarPage.SELECTION
                else -> CalendarPage.READ_FAILED
            }
        }
    }
    private fun pullCalendarState() {
        val data = repository ?: return
        calendarState = data.calendar.value
        syncCalendarPage()
    }

    private fun callHelperView(): CallHelperView = CallHelperProjection.view(
        reading = callHelperReading,
        checking = callHelperChecking,
        last = callHelperLastHandoff,
        nowMs = clock.nowMs(),
        zone = zone,
    )

    /**
     * 改期限區的狀態只從資料層推導（佇列那一筆回覆＋卡片版號），畫面快照不參與：
     * 佇列上還有回覆就顯示等待、被拒絕就顯示被拒絕（原文一起帶回來）；佇列空了才看卡片版號
     * 是不是這一筆的下一版（是才標已改好）。使用者自己打的字（編輯區已打開）不被翻掉，
     * 但資料層說佇列上有一筆、或版本衝突被拒絕時，以資料層為準。
     */
    private fun syncDueEdit() {
        val todoId = due?.todoId
        if (todoId == null) {
            dueEdit = null
            dueDoneRevision = null
            dueEditDerived = false
            return
        }
        val state = try {
            repository?.dueReplyState(todoId) ?: DueReplyState.None
        } catch (_: Exception) {
            // 讀不到就維持現在這樣，不要拿不確定的東西把畫面收掉。
            return
        }
        // 重試中：資料層說被拒絕，但這一筆已經在重送，畫面維持等待。
        val retrying = (state as? DueReplyState.Rejected)?.clientMutationId?.let { it in retries } == true
        if (!dueEditDerived) {
            dueEditDerived = true
            if (dueEdit == null) {
                dueEdit = when {
                    state is DueReplyState.Waiting -> DueEditView(state.text, DueEditPhase.Waiting)
                    state is DueReplyState.Rejected && retrying -> DueEditView(state.text, DueEditPhase.Waiting)
                    state is DueReplyState.Rejected -> rejectedView(state)
                    else -> null
                }
            }
        }
        val edit = dueEdit ?: return
        val next = when (edit.phase) {
            // 已改好只認那一次雲端回來的版號；版本再變（別台、補拉）就回到一般顯示。
            DueEditPhase.Done -> {
                val revision = runCatching { repository?.todoRevision(todoId) }.getOrNull()
                if (revision != null && dueDoneRevision != null && revision > dueDoneRevision!!) null else edit
            }
            // 使用者自己打的字：只有資料層說佇列上有一筆、或版本衝突只能重送時才接手。
            DueEditPhase.Editing, DueEditPhase.Offline -> when {
                state is DueReplyState.Rejected && state.rejection == MutationRejection.VERSION_CONFLICT && !retrying ->
                    rejectedView(state)
                state is DueReplyState.Waiting -> DueEditView(state.text, DueEditPhase.Waiting)
                else -> edit
            }
            // 等待中：字以佇列為準；佇列空了就看這一筆是不是真的讀懂。
            DueEditPhase.Waiting -> when (state) {
                is DueReplyState.Waiting ->
                    if (edit.text == state.text) edit else DueEditView(state.text, DueEditPhase.Waiting)
                is DueReplyState.Rejected -> if (retrying) edit else rejectedView(state)
                is DueReplyState.Settled -> if (state.confirmed) {
                    dueDoneRevision = runCatching { repository?.todoRevision(todoId) }.getOrNull()
                    DueEditView(state.text, DueEditPhase.Done)
                } else {
                    null
                }
                // 資料層已經沒有這一頁的事（那一筆被放棄、或本來就不是這一頁送的）：收掉。
                DueReplyState.None -> null
            }
            // 被拒絕：那一筆還在就照它顯示（使用者剛打的字留著）；不見了就是別處重試或放棄了。
            DueEditPhase.Rejected -> when {
                state is DueReplyState.Waiting -> DueEditView(state.text, DueEditPhase.Waiting)
                state is DueReplyState.Rejected -> if (edit.text == state.text) {
                    rejectedView(state)
                } else {
                    edit.copy(rejection = state.rejection?.let(::toRejection), rejectedMutationId = state.clientMutationId)
                }
                else -> DueEditView(text = edit.text, phase = DueEditPhase.Editing)
            }
        }
        if (next == null) dueDoneRevision = null
        dueEdit = next
    }

    private fun rejectedView(state: DueReplyState.Rejected): DueEditView = DueEditView(
        text = state.text,
        phase = DueEditPhase.Rejected,
        rejection = state.rejection?.let(::toRejection),
        rejectedMutationId = state.clientMutationId,
    )

    // ------------------------------------------------------------ 登入

    /** MainActivity 在按下時提供 Activity 給 Credential Manager；Presenter 不保存 Activity。 */
    var requestGoogleSignIn: () -> Unit = {}

    override fun signInWithGoogle() {
        if (_ui.value.login.signingIn) return
        loggedOutAll = false
        _ui.value = _ui.value.copy(login = _ui.value.login.copy(signingIn = true, message = null))
        requestGoogleSignIn()
    }

    fun finishGoogleSignIn(failure: SignInFailure?) {
        _ui.value = _ui.value.copy(
            login = LoginView(
                signingIn = false,
                message = failure?.let(::loginMessage),
                canSignIn = !auth.state.value.missingClientId,
            ),
        )
    }

    private fun loginMessage(failure: SignInFailure): String = when (failure) {
        SignInFailure.Cancelled -> "登入被取消，再試一次就好"
        SignInFailure.NoGoogleAccount -> "這台手機還沒有 Google 帳號，先到系統設定加入"
        SignInFailure.Network -> "沒有網路，連上網路再試一次"
        SignInFailure.Other -> "登入沒有成功，再試一次"
        SignInFailure.MissingClientId -> "這個版本還沒設定 Google 登入"
        SignInFailure.RecordingActive -> "先停止錄音，再換帳號"
    }

    // ------------------------------------------------------------ 錄音

    /** 已經送出開始錄音、等系統真的開場前，連按第二次不開第二場。 */
    private var startingRecording = false

    override fun startRecording() = beginStartRecording(occurrenceKey = null)

    override fun startRecordingForOccurrence(occurrenceKey: String) =
        beginStartRecording(occurrenceKey.takeIf { it.isNotBlank() })
    override fun openMeetingPrep(occurrenceKey: String) = meetingPrep.openMeetingPrep(occurrenceKey)

    private fun beginStartRecording(occurrenceKey: String?) {
        val data = repository ?: return
        if (startingRecording) return
        // 按下的那一刻產生一筆待開始請求（帳號、行程、請求編號）；存在本帳號 Vault 的 local_setting，
        // 權限／空間回呼與 Activity 重建都只認這一筆，不存標題。
        val request = PendingRecordingStart(
            workspaceId = data.workspaceId,
            occurrenceKey = occurrenceKey,
            requestId = java.util.UUID.randomUUID().toString(),
        )
        data.savePendingRecordingStart(request)
        // 新的一次開始先把上一次留下的訊息收掉，避免重按還看到上一次的錯誤。
        data.clearRecordingError()
        checkMicrophoneAndContinue(data, request)
    }

    private fun checkMicrophoneAndContinue(data: MissyRepository, request: PendingRecordingStart) {
        if (!data.hasMicrophonePermission()) {
            micDenied = true
            rebuild()
            notice("先開啟麥克風權限才能錄音")
            requestMicrophone()
            return
        }
        micDenied = false
        rebuild()
        if (data.availableRecordingMinutes() in 0..29) {
            _ui.value = _ui.value.copy(sheet = SheetState(SheetKind.Storage, pendingRequestId = request.requestId))
            return
        }
        beginRecording(data, request)
    }

    /** 只認按下時存下、而且仍屬於目前登入帳號的那一筆請求；帳號不同／登出／取消就清掉回 null。 */
    private fun activePendingRequest(data: MissyRepository): PendingRecordingStart? {
        val request = data.pendingRecordingStart() ?: return null
        val current = auth.state.value
        val valid = request.workspaceId == data.workspaceId &&
            current.signedIn &&
            current.workspaceId == data.workspaceId
        if (!valid) {
            data.clearPendingRecordingStart()
            return null
        }
        return request
    }

    /** 麥克風權限回來：只認按下時那一筆請求；換帳號、登出、取消或讀不到就不開始也不提示。 */
    fun finishMicrophonePermission(granted: Boolean) {
        if (profileMicPending) {
            profileMicPending = false
            if (granted) chat.startProfileRecording() else chat.profileMicDenied()
            return
        }
        val data = repository
        if (data == null) {
            clearNotice()
            return
        }
        val request = activePendingRequest(data)
        if (request == null) {
            clearNotice()
            return
        }
        if (!granted) {
            data.clearPendingRecordingStart()
            notice("沒有麥克風權限，無法錄音")
            return
        }
        checkMicrophoneAndContinue(data, request)
    }

    /**
     * Android 13+ 的通知權限在使用者第一次要錄音時問，時機才說得通；
     * 拒絕也照常開始錄音，草稿仍在首頁，不擋主流程。
     */
    private fun beginRecording(data: MissyRepository, request: PendingRecordingStart) {
        val listener = requestNotifications
        if (!notificationAsked && listener != null) {
            notificationAsked = true
            runCatching { listener() }.onFailure { finishNotificationPermission() }
            return
        }
        startNow(data, request)
    }

    fun finishNotificationPermission() {
        // 系統對話框回來：權限可能剛被開啟或關掉，先讓首頁的提示卡跟上，再繼續原本的錄音流程。
        refreshNotificationPermission()
        val data = repository
        if (data == null) {
            clearNotice()
            return
        }
        val request = activePendingRequest(data)
        if (request == null) {
            clearNotice()
            return
        }
        startNow(data, request)
    }

    /**
     * 從系統設定回來時重讀通知權限。只有真的變了才重畫；
     * 讀不到就當作有開（不拿未知狀態去責怪使用者）。
     */
    fun refreshNotificationPermission() {
        val allowed = notificationsAllowedNow()
        if (allowed == notificationsAllowed) return
        notificationsAllowed = allowed
        repository?.refreshArmed()
        rebuild()
    }

    private fun notificationsAllowedNow(): Boolean = runCatching {
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }.getOrDefault(true)

    private fun startNow(data: MissyRepository, request: PendingRecordingStart) {
        if (startingRecording) return
        // 冷啟動或通知／空間回呼之後都可能拖了一段時間；真正開新場前再查一次。
        // 查不到未結束場次時也一律不開，未知狀態不能放行第二場。
        if (!data.canStartNewRecording()) {
            data.clearPendingRecordingStart()
            _ui.value = _ui.value.copy(screen = T1Screen.Home, sheet = null)
            data.refreshHome()
            return
        }
        startingRecording = true
        data.clearPendingRecordingStart()
        val id = data.startRecording(meetingId = request.occurrenceKey.orEmpty())
        recordingNavigation.onUserStart(id)
        turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Recording, sheet = null) }
    }

    override fun startRecordingAnyway() = startRecordingFromStorage(requestId = null)

    override fun startRecordingAnyway(requestId: String) = startRecordingFromStorage(requestId)

    /** 空間不足面板的「仍要開始」：只認那一筆有效的待開始請求，取消／換帳號就不開始也不提示。 */
    private fun startRecordingFromStorage(requestId: String?) {
        val data = repository
        if (data == null) {
            _ui.value = _ui.value.copy(sheet = null)
            clearNotice()
            return
        }
        val request = activePendingRequest(data)
        if (request == null) {
            _ui.value = _ui.value.copy(sheet = null)
            clearNotice()
            return
        }
        // 舊面板晚到的回呼不能關掉／影響現在這筆更新的請求。
        if (requestId != null && request.requestId != requestId) return
        _ui.value = _ui.value.copy(sheet = null)
        beginRecording(data, request)
    }

    override fun openStopConfirm() {
        _ui.value = _ui.value.copy(sheet = SheetState(SheetKind.StopConfirm))
    }

    override fun stopRecording() {
        val current = recording; val id = current?.recordingId
        startingRecording = false; recordingNavigation.onUserStop(id)
        val likelyShort = isLikelyShortRecording(repository, current)
        repository?.stopRecording()
        if (likelyShort) goHomeAfterShortRecording(id) else showProcessing(id)
    }

    private fun goHomeAfterShortRecording(recordingId: String?) {
        if (shouldGoHomeAfterShortRecording(_ui.value.screen, recordingId, processingId.value)) {
            if (recordingId != null && processingId.value == recordingId) { processing = null; processingId.value = null }
            turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Home, sheet = null) }; rebuild()
        } else if (_ui.value.sheet?.kind == SheetKind.StopConfirm) { _ui.value = _ui.value.copy(sheet = null); rebuild() }
    }

    override fun extendRecording() {
        repository?.extendRecording()
    }

    override fun resumeRecording(recordingId: String) {
        recordingNavigation.onUserStart(recordingId)
        repository?.resumeRecording(recordingId)
        turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Recording, sheet = null) }
    }

    override fun finishInterrupted(recordingId: String) {
        startingRecording = false
        repository?.finishInterrupted(recordingId)
        showProcessing(recordingId)
    }

    override fun retrySegment(recordingId: String, index: Int) {
        segmentActions.retry(recordingId, index)
    }

    override fun skipSegment(recordingId: String, index: Int) {
        segmentActions.skip(recordingId, index)
    }

    override fun retryProcessing(recordingId: String) {
        repository?.retryProcessing(recordingId)
    }

    override fun openRecording() {
        contactEditor.runAfterGuard {
            clearMailTransient()
            turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Recording) }
        }
    }

    override fun openProcessing(recordingId: String) {
        contactEditor.runAfterGuard {
            clearMailTransient()
            showProcessing(recordingId)
        }
    }

    /** 進處理頁只走這裡；換場當下就重算，上一場的逐字稿不留到下一個畫格。 */
    private fun showProcessing(recordingId: String?) = turnPage {
        if (recordingId != null) processingId.value = recordingId
        _ui.value = _ui.value.copy(screen = T1Screen.Processing, sheet = null)
        rebuild()
    }

    // ------------------------------------------------------------ 設定與登出所有裝置

    override fun openSettings() {
        contactEditor.runAfterGuard {
            clearMailTransient()
            calendarPage = CalendarPage.NONE
            repository?.refreshCalendarPermission()
            pullCalendarState()
            turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Settings, settings = SettingsView()) }
            rebuild()
            repository?.let(::refreshGmailInBackground)
        }
    }

    override fun closeSettings() {
        if (_ui.value.settings.loggingOutAll || gmailDisconnectBusy) return
        gmailDisconnectVisible = false
        gmailDisconnectError = null
        calendarPage = CalendarPage.NONE
        if (_ui.value.screen == T1Screen.Settings) return leavePage()
        _ui.value = _ui.value.copy(settings = SettingsView())
        rebuild()
    }

    // ------------------------------------------------------------ 票 #185 讀手機行事曆

    override fun openCalendarSettings() {
        val data = repository
        if (data != null) {
            data.refreshCalendarPermission()
            pullCalendarState()
        }
        calendarPage = when {
            data == null || !calendarState.allowed -> CalendarPage.NOT_ALLOWED
            calendarState.readFailed -> CalendarPage.READ_FAILED
            else -> CalendarPage.SELECTION
        }
        if (data != null && calendarState.allowed && !calendarState.catalogLoaded && !calendarState.readFailed) {
            data.refreshCalendar()
        }
        rebuild()
    }

    override fun closeCalendarSettings() {
        calendarPage = CalendarPage.NONE
        rebuild()
    }

    override fun askCalendarPermission() {
        val data = repository
        if (data != null) {
            data.refreshCalendarPermission()
            pullCalendarState()
            if (calendarState.allowed) {
                calendarPage = if (calendarState.readFailed) CalendarPage.READ_FAILED else CalendarPage.SELECTION
                rebuild()
                return
            }
            if (_ui.value.screen == T1Screen.Armed) {
                runCatching { requestCalendarPermission.invoke() }
                return
            }
        }
        runCatching { requestCalendarPermission.invoke() }
    }

    /** MainActivity 的系統權限視窗回來：重新檢查權限，允許就進 C12，否則留在 C11。 */
    fun finishCalendarPermission(granted: Boolean) {
        val data = repository ?: return
        data.refreshCalendarPermission()
        pullCalendarState()
        if (_ui.value.screen == T1Screen.Armed) {
            calendarPage = when {
                !granted || !calendarState.allowed -> CalendarPage.NONE
                calendarState.readFailed -> CalendarPage.READ_FAILED
                else -> CalendarPage.SELECTION
            }
            data.refreshArmed()
            rebuild()
            return
        }
        calendarPage = when {
            !granted || !calendarState.allowed -> CalendarPage.NOT_ALLOWED
            calendarState.readFailed -> CalendarPage.READ_FAILED
            else -> CalendarPage.SELECTION
        }
        rebuild()
    }

    // ------------------------------------------------------------ 票 #257 待錄
    override fun openArmedPage() { contactEditor.runAfterGuard {
        calendarPage = CalendarPage.NONE; repository?.refreshCalendarPermission(); pullCalendarState(); repository?.refreshCalendar(); repository?.refreshArmed()
        turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Armed) }; rebuild()
    } }
    override fun closeArmedPage() { pendingArmedEnable = false; calendarPage = CalendarPage.NONE; if (_ui.value.screen == T1Screen.Armed) leavePage() else rebuild() }
    override fun enableArmed() {
        val data = repository ?: return
        if (_ui.value.screen != T1Screen.Armed) turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Armed, calendarPage = CalendarPage.NONE) }
        pendingArmedEnable = false; data.refreshCalendarPermission(); pullCalendarState(); if (data.armedBlocker() == null && !data.enableArmed()) notice("待錄沒有啟用"); data.refreshArmed(); rebuild()
    }
    override fun disableArmed() { val data = repository ?: return; pendingArmedEnable = false; data.disableArmed(); notice("已停用待錄"); rebuild() }
    override fun toggleArmedEvent(occurrenceKey: String, checked: Boolean) { val title = repository?.toggleArmedEvent(occurrenceKey, checked) ?: return; notice(if (checked) "已勾選：$title" else "已取消勾選：$title"); rebuild() }
    override fun askArmedMicrophone() { pendingArmedEnable = true; if (repository?.hasMicrophonePermission() == true) finishArmedPermission() else runCatching { requestArmedMicrophone.invoke() } }
    override fun askArmedNotifications() { pendingArmedEnable = true; if (notificationsAllowedNow()) finishArmedPermission() else runCatching { requestArmedNotifications.invoke() } }
    fun finishArmedPermission() {
        notificationsAllowed = notificationsAllowedNow(); repository?.refreshArmed(); val data = repository
        if (pendingArmedEnable && _ui.value.screen == T1Screen.Armed && data != null && data.armedBlocker() == null) { pendingArmedEnable = false; data.enableArmed(); data.refreshArmed() }
        rebuild()
    }
    fun refreshArmedOnForeground() { val data = repository ?: return; boundScope.launch(Dispatchers.IO) { runCatching { data.onArmedForeground() } } }

    /** 回到前景（MainActivity.onResume）：權限被系統收回時立刻收掉舊清單與舊行程。 */
    fun refreshCalendarPermission() {
        val data = repository ?: return
        data.refreshCalendarPermission()
        pullCalendarState()
        rebuild()
    }

    override fun retryCalendar() {
        val data = repository ?: return
        data.refreshCalendarPermission()
        pullCalendarState()
        if (!calendarState.allowed) {
            calendarPage = CalendarPage.NOT_ALLOWED
            rebuild()
            return
        }
        data.refreshCalendar()
        rebuild()
    }

    override fun setCalendarSelected(calendarId: String, selected: Boolean) {
        val data = repository ?: return
        data.setCalendarSelected(calendarId, selected)
        pullCalendarState()
        rebuild()
    }

    override fun finishCalendarSelection() {
        if (!calendarState.allowed) return
        val message = when {
            calendarState.readFailed -> "已保留上次讀到的行事曆"
            calendarState.selectedCount == 0 -> "還沒有勾選行事曆"
            else -> "已選 ${numberWithUnit(calendarState.selectedCount, "個")}行事曆"
        }
        calendarPage = CalendarPage.NONE
        notice(message)
        rebuild()
    }

    // ------------------------------------------------------------ 票 #183 通話自動錄音

    /** 回到前景時呼叫：有已確認畫面就保留到新結果回來，首次還沒有答案才顯示正在確認。 */
    fun refreshCallHelper() {
        callHelperRequested = true
        startCallHelperLookup(showChecking = callHelperReading == null)
    }

    private fun startCallHelperLookup(showChecking: Boolean) {
        val ticket = ++callHelperGeneration
        val data = repository
        val workspace = data?.workspaceId
        if (showChecking) callHelperChecking = true
        rebuild()
        scope.launch {
            val reading = runCatching { callHelperGateway.lookup() }
                .getOrElse { RecorderHelperReading.Unreadable }
            val last = if (data != null) {
                withContext(Dispatchers.IO) { readLastHandoff(data) }
            } else {
                LastHandoffReading.None
            }
            // 查詢中途換帳號、登出或已有更新的重查：晚到的回應只丟掉，不改畫面。
            if (ticket != callHelperGeneration) return@launch
            if (data !== repository) return@launch
            if (data != null && data.workspaceId != workspace) return@launch
            callHelperReading = reading
            callHelperLastHandoff = last
            callHelperChecking = false
            if (callHelperSheet == CallHelperSheetKind.DOWNLOAD_NOTICE && reading != RecorderHelperReading.NotInstalled) {
                callHelperSheet = null
            }
            if (callHelperSheet == CallHelperSheetKind.UPDATE_NOTICE && reading != RecorderHelperReading.UpdateRequired) {
                callHelperSheet = null
            }
            rebuild()
        }
    }

    private fun readLastHandoff(data: MissyRepository): LastHandoffReading = try {
        data.latestStoredHandoffAtMs()?.let { LastHandoffReading.Stored(it) } ?: LastHandoffReading.None
    } catch (_: Exception) {
        LastHandoffReading.Unreadable
    }

    override fun openCallHelperPage() {
        callHelperSheet = null
        turnPage { _ui.value = _ui.value.copy(screen = T1Screen.CallRecording, callHelperSheet = null) }
        if (!callHelperRequested) {
            callHelperRequested = true
            startCallHelperLookup(showChecking = callHelperReading == null)
        } else {
            rebuild()
        }
    }

    override fun closeCallHelperPage() {
        if (_ui.value.screen != T1Screen.CallRecording) return
        leavePage()
    }

    override fun recheckCallHelper() {
        callHelperRequested = true
        callHelperSheet = null
        startCallHelperLookup(showChecking = true)
    }

    override fun openCallHelperApp() {
        val action = callHelperView().actionKind
        if (action != CallHelperActionKind.OPEN_PAIR &&
            action != CallHelperActionKind.OPEN_REPAIR &&
            action != CallHelperActionKind.OPEN_APP
        ) {
            return
        }
        scope.launch {
            val opened = runCatching { callHelperGateway.openHelper() }.getOrDefault(false)
            if (!opened) {
                notice("無法開啟助手，請重新確認。")
                startCallHelperLookup(showChecking = true)
            }
        }
    }

    override fun openCallHelperDownloadNotice() {
        if (callHelperView().kind != CallHelperKind.NOT_INSTALLED) return
        callHelperSheet = CallHelperSheetKind.DOWNLOAD_NOTICE
        rebuild()
    }

    override fun openCallHelperUpdateNotice() {
        if (callHelperView().kind != CallHelperKind.UPDATE_REQUIRED) return
        callHelperSheet = CallHelperSheetKind.UPDATE_NOTICE
        rebuild()
    }

    override fun dismissCallHelperSheet() {
        if (callHelperSheet == null) return
        callHelperSheet = null
        rebuild()
    }

    // ------------------------------------------------------------ Gmail 連接（票 #60）

    override fun connectGmail() {
        val data = repository ?: return
        if (!sync.online || gmailBusy) return
        // 已有一筆可原碼重試的連接（回應遺失）：按連接直接重送同一個 id 與授權碼，不再向 Google 要第二個。
        if (data.hasGmailRetry()) {
            retryGmailConnect()
            return
        }
        val started = data.workspaceId
        gmailAttemptWorkspace = started
        gmailReconnectAttempt = gmailState.state == GmailConnectionStateUi.EXPIRED
        gmailBusy = true
        gmailMessage = null
        gmailRetryAvailable = false
        rebuild()
        runCatching { requestGmailAuthorization() }.onFailure {
            finishGmailAuthorization(GmailAuthOutcome.Failed)
        }
    }

    /** MainActivity 帶回 Google 授權結果。取消或失敗只說一句白話，狀態不變；換帳號後晚到的不算。 */
    fun finishGmailAuthorization(outcome: GmailAuthOutcome) {
        val started = gmailAttemptWorkspace ?: return
        val data = repository ?: return
        if (_boundWorkspace.value != started || data.workspaceId != started) {
            gmailAttemptWorkspace = null
            return
        }
        when (outcome) {
            GmailAuthOutcome.Cancelled -> {
                gmailAttemptWorkspace = null
                gmailBusy = false
                gmailReconnectAttempt = false
                gmailMessage = GMAIL_CANCELLED_MESSAGE
                gmailRetryAvailable = false
                rebuild()
            }
            GmailAuthOutcome.Failed -> {
                gmailAttemptWorkspace = null
                gmailBusy = false
                gmailReconnectAttempt = false
                gmailMessage = GMAIL_AUTH_FAILED_MESSAGE
                gmailRetryAvailable = false
                rebuild()
            }
            is GmailAuthOutcome.Authorized -> {
                gmailAttemptWorkspace = null
                val reconnect = gmailReconnectAttempt
                boundScope.launch {
                    val result = data.connectGmail(outcome.serverAuthCode)
                    if (repository?.workspaceId != started || _boundWorkspace.value != started) return@launch
                    applyGmailConnectResult(data, result, reconnect)
                }
            }
        }
    }

    override fun retryGmailConnect() {
        val data = repository ?: return
        if (!sync.online || gmailBusy || !data.hasGmailRetry()) return
        val started = data.workspaceId
        gmailReconnectAttempt = gmailState.state == GmailConnectionStateUi.EXPIRED
        gmailBusy = true
        gmailMessage = null
        rebuild()
        val reconnect = gmailReconnectAttempt
        boundScope.launch {
            val result = data.retryGmailConnect()
            if (repository?.workspaceId != started || _boundWorkspace.value != started) return@launch
            if (result == null) {
                gmailBusy = false
                gmailRetryAvailable = false
                gmailReconnectAttempt = false
                rebuild()
                return@launch
            }
            applyGmailConnectResult(data, result, reconnect)
        }
    }

    override fun abandonGmailConnect() {
        if (gmailBusy) return
        repository?.discardGmailConnect()
        gmailMessage = null
        gmailRetryAvailable = false
        gmailReconnectAttempt = false
        rebuild()
    }

    private fun applyGmailConnectResult(data: MissyRepository, result: GmailConnectResult, reconnect: Boolean) {
        gmailBusy = false
        gmailReconnectAttempt = false
        when (result) {
            is GmailConnectResult.Connected -> {
                gmailMessage = null
                gmailRetryAvailable = false
                notice(if (reconnect) "Gmail 已重新連接" else "Gmail 已連接")
            }
            is GmailConnectResult.Failed -> {
                if (result.failure == GmailConnectFailure.UNAUTHORIZED) {
                    // 已撤銷的登入：走既有的過期登入流程（回首頁看「用 Google 登入」）。
                    gmailMessage = null
                    gmailRetryAvailable = false
                    gmailDisconnectVisible = false
                    gmailDisconnectBusy = false
                    gmailDisconnectError = null
                    _ui.value = _ui.value.copy(screen = T1Screen.Home, settings = SettingsView(), sheet = null)
                } else {
                    gmailMessage = gmailConnectMessage(result.failure)
                    gmailRetryAvailable = result.retryable && data.hasGmailRetry()
                }
            }
        }
        rebuild()
    }

    private fun gmailConnectMessage(failure: GmailConnectFailure): String? = when (failure) {
        GmailConnectFailure.CANCELLED -> GMAIL_CANCELLED_MESSAGE
        GmailConnectFailure.MISSING_READ_SCOPE -> "沒有勾選讀信權限，Gmail 沒有連接。"
        GmailConnectFailure.WRONG_ACCOUNT -> "連接的 Google 帳號必須和登入 Missy 的是同一個，Gmail 沒有連接。"
        GmailConnectFailure.INVALID_CODE -> "Google 授權碼無效或已用過，請重新連接。"
        GmailConnectFailure.NETWORK -> "連不上 Gmail，請檢查網路後再試一次。"
        GmailConnectFailure.UNAUTHORIZED -> null
        GmailConnectFailure.OTHER -> "Gmail 沒有連接，再試一次就好。"
    }

    override fun askDisconnectGmail() {
        if (!sync.online || gmailBusy || gmailDisconnectBusy) return
        if (gmailState.state == GmailConnectionStateUi.NOT_CONNECTED) return
        gmailDisconnectVisible = true
        gmailDisconnectError = null
        rebuild()
    }

    override fun cancelDisconnectGmail() {
        if (gmailDisconnectBusy) return
        gmailDisconnectVisible = false
        gmailDisconnectError = null
        rebuild()
    }

    override fun confirmDisconnectGmail() {
        val data = repository ?: return
        if (!gmailDisconnectVisible || gmailDisconnectBusy || gmailBusy || !sync.online) return
        val started = data.workspaceId
        gmailDisconnectBusy = true
        gmailDisconnectError = null
        rebuild()
        boundScope.launch {
            val result = data.disconnectGmail()
            if (repository?.workspaceId != started || _boundWorkspace.value != started) return@launch
            gmailDisconnectBusy = false
            when (result) {
                GmailDisconnectResult.Disconnected -> {
                    gmailDisconnectVisible = false
                    gmailDisconnectError = null
                    gmailMessage = null
                    gmailRetryAvailable = false
                    notice("已中斷 Gmail 連接")
                }
                is GmailDisconnectResult.Failed -> {
                    if (result.failure == GmailConnectFailure.UNAUTHORIZED) {
                        gmailDisconnectVisible = false
                        gmailDisconnectError = null
                        gmailMessage = null
                        gmailRetryAvailable = false
                        _ui.value = _ui.value.copy(screen = T1Screen.Home, settings = SettingsView(), sheet = null)
                    } else {
                        gmailDisconnectError = "中斷連接沒有成功，請再試一次。"
                    }
                }
            }
            rebuild()
        }
    }

    override fun askLogoutAll() {
        val settings = _ui.value.settings
        if (settings.loggingOutAll || !authState.signedIn) return
        _ui.value = _ui.value.copy(
            settings = settings.copy(logoutAllConfirmVisible = true, logoutAllError = null),
        )
    }

    override fun cancelLogoutAll() {
        val settings = _ui.value.settings
        if (settings.loggingOutAll) return
        _ui.value = _ui.value.copy(settings = SettingsView())
    }

    override fun confirmLogoutAll() {
        val settings = _ui.value.settings
        val startedWorkspace = repository?.workspaceId ?: return
        if (!settings.logoutAllConfirmVisible || settings.loggingOutAll) return
        _ui.value = _ui.value.copy(settings = settings.copy(loggingOutAll = true, logoutAllError = null))
        boundScope.launch {
            val result = auth.logoutAll()
            if (result == LogoutAllResult.SignedOut) {
                // AuthRepository 只在同一個登入被這次登出清掉時回 SignedOut；bind(null) 可能先後於這裡執行，兩邊都補上提示。
                loggedOutAll = true
                if (repository == null) {
                    _ui.value = _ui.value.copy(login = _ui.value.login.copy(message = LOGGED_OUT_ALL_MESSAGE))
                } else if (_boundWorkspace.value == startedWorkspace && repository?.workspaceId == startedWorkspace) {
                    _ui.value = _ui.value.copy(screen = T1Screen.Home, settings = SettingsView())
                }
                return@launch
            }
            // 結果只寫回發起它的那個帳號；途中換了帳號就不再碰新帳號的畫面或提示。
            if (_boundWorkspace.value != startedWorkspace || repository?.workspaceId != startedWorkspace) return@launch
            when (result) {
                LogoutAllResult.Superseded -> Unit
                LogoutAllResult.Failed -> {
                    if (auth.state.value.workspaceId != startedWorkspace) return@launch
                    _ui.value = _ui.value.copy(
                        settings = _ui.value.settings.copy(
                            loggingOutAll = false,
                            logoutAllError = "登出失敗，請檢查網路後再試一次。",
                        ),
                    )
                }
                LogoutAllResult.RecordingActive -> {
                    if (auth.state.value.workspaceId != startedWorkspace) return@launch
                    _ui.value = _ui.value.copy(
                        settings = _ui.value.settings.copy(
                            loggingOutAll = false,
                            logoutAllError = "先停止錄音，再登出所有裝置。",
                        ),
                    )
                }
                LogoutAllResult.SignedOut -> Unit
            }
        }
    }

    // ------------------------------------------------------------ 導覽

    override fun openDraft(tab: DraftTab) {
        val id = DraftOpeningPolicy.draftId(
            screen = _ui.value.screen,
            loadedDraftId = draft?.draft?.draftId,
            homeDraftId = latestHomeDraftId(),
        )
        if (id == null) {
            notice("目前沒有草稿")
            return
        }
        openDraftById(id, tab)
    }

    /** 知道是哪一份草稿時只開那一份；通知、處理頁完成鈕都走這裡，不退回最新一份。 */
    override fun openDraftById(draftId: String, tab: DraftTab) {
        contactEditor.runAfterGuard { openDraftByIdNow(draftId, tab) }
    }

    override fun openMeddicSource(draftId: String) = openSourceDraft(draftId) { DraftTab.Summary }

    // 票 #412：逐字稿在這台手機上就直接開逐字稿，否則開摘要。
    override fun openExpectedCloseSource(draftId: String) = openSourceDraft(draftId) { data ->
        if (data.hasLocalTranscript(draftId)) DraftTab.Transcript else DraftTab.Summary
    }

    private fun openSourceDraft(draftId: String, tab: (MissyRepository) -> DraftTab) {
        val data = repository ?: return
        if (data.canOpenDraft(draftId)) return openDraftById(draftId, tab(data))
        // 換手機：來源在雲端快照裡、整份草稿還沒抓下來。抓到時人已經離開這個商機就不搶畫面。
        val dealId = _ui.value.dealPage?.dealId
        boundScope.launch {
            withContext(Dispatchers.IO) { runCatching { data.refreshDraft(draftId) } }
            if (_ui.value.screen == T1Screen.Deal && _ui.value.dealPage?.dealId == dealId) {
                openDraftById(draftId, tab(data))
            }
        }
    }

    // 票 #340：從通知直接打開的頁沒有上一頁，返回回「下一步」。
    fun openDraftFromNotification(draftId: String, tab: DraftTab) {
        contactEditor.runAfterGuard { openDraftByIdNow(draftId, tab, fromNotification = true) }
    }

    fun openTodoFromNotification(todoId: String) {
        if (todoId.isBlank()) return
        contactEditor.runAfterGuard { openTodoByIdNow(todoId, fromNotification = true) }
    }

    fun openArmedFromNotification() {
        contactEditor.runAfterGuard {
            openArmedPage()
            history.clear()
        }
    }

    private fun openDraftByIdNow(draftId: String, tab: DraftTab, fromNotification: Boolean = false, openDealPicker: Boolean = false) {
        if (draftId.isBlank()) {
            notice("目前沒有草稿")
            return
        }
        // 通知可能在首頁隔離壞草稿後才被點開；讀不到內容就留在原畫面，
        // 不先標已讀、也不換成空白詳情。換成別的帳號後甲的舊通知也會走到這裡。
        val data = repository ?: return
        if (!data.canOpenDraft(draftId)) {
            notice("這份草稿暫時打不開")
            return
        }
        clearMailTransient()
        turnPage {
            if (draft?.draft?.draftId != draftId) draft = null
            this.draftId.value = draftId
            data.markDraftRead(draftId)
            _ui.value = _ui.value.copy(screen = T1Screen.Draft, tab = resolveDraftTab(tab), sheet = null, sendStage = null, openDealPickerForDraftId = draftId.takeIf { openDealPicker })
        }
        if (fromNotification) history.clear()
        rebuild()
    }

    override fun openDraftDealPicker(draftId: String) {
        if (draftId.isNotBlank()) contactEditor.runAfterGuard { openDraftByIdNow(draftId, DraftTab.Summary, openDealPicker = true) }
    }

    override fun consumeDraftDealPickerRequest() {
        if (_ui.value.openDealPickerForDraftId != null) _ui.value = _ui.value.copy(openDealPickerForDraftId = null)
    }

    /**
     * 點期限提醒：先確認那一件真的讀得到，再換到只顯示這一張的頁面。
     * 讀不到時正在錄音就留在錄音頁、其他情況回首頁，都用現有提示。
     * 連續點兩則時只有最後一次生效。這一頁只看一件待辦，不算看過整份草稿，所以不標已讀。
     */
    override fun openTodoById(todoId: String) {
        if (todoId.isNotBlank()) contactEditor.runAfterGuard { openTodoByIdNow(todoId) }
    }

    override fun openDueEditForTodo(todoId: String) {
        if (todoId.isNotBlank()) contactEditor.runAfterGuard { openTodoByIdNow(todoId, openEditAfter = true) }
    }

    private fun openTodoByIdNow(todoId: String, fromNotification: Boolean = false, openEditAfter: Boolean = false) {
        clearMailTransient()
        val data = repository ?: run {
            notice("這件待辦暫時打不開")
            return
        }
        // 換一件（或再點同一件）就是重新打開：改期限區與打過的字都不帶過去，
        // 等待中／被拒絕的狀態會從佇列重新推導。
        dueEdit = null
        dueDoneRevision = null
        dueEditDerived = false
        snoozedOnDuePage = null
        val request = ++dueRequest
        boundScope.launch {
            val target = withContext(Dispatchers.IO) { runCatching { data.dueTarget(todoId) }.getOrNull() }
            if (request != dueRequest) return@launch
            if (target == null) {
                // 讀不到：正在錄音時留在錄音頁只跳提示；其他情況回首頁用現有提示說一次。
                dueTodoId.value = null
                due = null
                if (_ui.value.screen != T1Screen.Recording) {
                    _ui.value = _ui.value.copy(screen = T1Screen.Home, due = null, sheet = null, sendStage = null)
                }
                notice("這件待辦暫時打不開")
                return@launch
            }
            turnPage {
                due = target
                if (draft?.draft?.draftId != target.draftId) draft = null
                draftId.value = target.draftId
                dueTodoId.value = todoId
                _ui.value = _ui.value.copy(screen = T1Screen.Due, sheet = null, sendStage = null, pagerIndex = null)
            }
            if (fromNotification) history.clear()
            if (openEditAfter) openDueEdit() else rebuild()
        }
    }

    /** 從處理頁看逐字稿：一律用這一場 recordingId；沒有草稿也能進逐字稿頁。 */
    override fun openTranscript(recordingId: String) {
        contactEditor.runAfterGuard {
            clearMailTransient()
            turnPage {
                draftId.value = null
                draft = null
                this.recordingId.value = recordingId
                _ui.value = _ui.value.copy(screen = T1Screen.Transcript, tab = DraftTab.Transcript, sheet = null, sendStage = null)
            }
            rebuild()
        }
    }

    override fun openDraftTab(tab: DraftTab) {
        _ui.value = _ui.value.copy(tab = resolveDraftTab(tab))
    }

    override fun openPager() {
        val id = DraftOpeningPolicy.draftId(
            screen = _ui.value.screen,
            loadedDraftId = draft?.draft?.draftId,
            homeDraftId = latestHomeDraftId(),
        )
        if (id == null) {
            notice("目前沒有草稿")
            return
        }
        openPagerById(id)
    }

    /** 逐項處理只翻點到的那一份；從這裡進去也算看過。 */
    override fun openPagerById(draftId: String) {
        contactEditor.runAfterGuard { openPagerByIdNow(draftId) }
    }

    private fun openPagerByIdNow(draftId: String) {
        if (draftId.isBlank()) {
            notice("目前沒有草稿")
            return
        }
        val data = repository ?: return
        if (!data.canOpenDraft(draftId)) {
            notice("這份草稿暫時打不開")
            return
        }
        clearMailTransient()
        turnPage {
            if (draft?.draft?.draftId != draftId) draft = null
            this.draftId.value = draftId
            data.markDraftRead(draftId)
            _ui.value = _ui.value.copy(screen = T1Screen.Pager, pagerIndex = 0)
        }
        rebuild()
    }

    override fun snoozeDraft(draftId: String) {
        repository?.snoozeDraft(draftId)
    }

    override fun askDeleteDraft(draftId: String) {
        val prompt = repository?.deleteDraftPrompt(draftId) ?: run { notice("這份草稿暫時打不開"); return }
        _ui.value = _ui.value.copy(deletePrompt = prompt.toView(clock.nowMs()))
    }

    override fun dismissDeleteDraft() { _ui.value = _ui.value.copy(deletePrompt = null) }

    override fun openSkippedCalls() {
        contactEditor.runAfterGuard {
            clearMailTransient()
            turnPage { _ui.value = _ui.value.copy(screen = T1Screen.Skipped, sheet = null) }
            rebuild()
        }
    }

    override fun closeSkippedCalls() {
        if (_ui.value.screen != T1Screen.Skipped) return
        leavePage()
    }

    override fun rescueSkippedCall(recordingId: String) {
        val data = repository ?: return
        if (!data.rescueCall(recordingId)) notice("錄音已到期，救不回來")
    }

    override fun addSkipRuleFromSkippedCall(recordingId: String, alias: String) {
        val data = repository ?: return
        when (val r = data.addSkipRuleFromSkippedCall(recordingId, alias)) {
            is SkipRuleAddOutcome.Added -> noticeWithUndo("已設定以後都略過 ${r.label}", r.token)
            is SkipRuleAddOutcome.LabelTaken -> notice("這個稱呼已經有人用了，換一個。")
            else -> Unit
        }
    }

    override fun removeSkipRule(ruleId: String) {
        val change = repository?.cancelSkipRule(ruleId) ?: return
        noticeWithUndo("已取消以後都略過 ${change.label}", change.token)
    }

    override fun deleteDraft(draftId: String, alwaysSkip: Boolean) {
        val data = repository ?: return
        val prompt = _ui.value.deletePrompt
        _ui.value = _ui.value.copy(deletePrompt = null)
        val token = data.deleteDraft(draftId, alwaysSkip) ?: run { notice("這份草稿暫時打不開"); return }
        if (draft?.draft?.draftId == draftId || _ui.value.screen == T1Screen.Pager || _ui.value.screen == T1Screen.Draft) {
            draft = null; this.draftId.value = null; recordingId.value = null
            _ui.value = _ui.value.copy(screen = T1Screen.Home, sheet = null, sendStage = null, pagerIndex = null)
        }
        rebuild(); noticeWithUndo(draftDeletedMessage(prompt, alwaysSkip), token)
    }

    override fun deleteSilentRecording(recordingId: String) {
        val token = repository?.deleteSilentRecording(recordingId) ?: run { notice("這筆錄音現在不能刪"); return }
        if (processing?.recordingId == recordingId || _ui.value.screen == T1Screen.Processing) {
            processing = null; processingId.value = null
            _ui.value = _ui.value.copy(screen = T1Screen.Home, sheet = null)
        }
        rebuild(); noticeWithUndo("已刪除這筆錄音", token)
    }

    override fun restoreDraft(draftId: String) {
        repository?.restoreDraft(draftId)
    }

    override fun todoNudgeSeen(key: String): Boolean = repository?.todoNudgeSeen(key) == true

    override fun markTodoNudgeSeen(key: String) {
        repository?.markTodoNudgeSeen(key)
    }

    override fun refreshHome() {
        repository?.refreshHome()
    }

    override fun closePager() {
        _ui.value = _ui.value.copy(screen = T1Screen.Home, pagerIndex = null)
    }

    override fun nextPager() {
        val current = _ui.value.pagerIndex ?: 0
        _ui.value = _ui.value.copy(pagerIndex = current + 1)
    }

    override fun prevPager() {
        val current = _ui.value.pagerIndex ?: 0
        _ui.value = _ui.value.copy(pagerIndex = (current - 1).coerceAtLeast(0))
    }

    override fun openPagerAt(index: Int) {
        if (_ui.value.screen != T1Screen.Pager) return
        _ui.value = _ui.value.copy(pagerIndex = index.coerceAtLeast(0))
    }

    override fun backHome() {
        contactEditor.runAfterGuard {
            clearMailTransient()
            dueTodoId.value = null
            due = null
            dueEdit = null
            dueDoneRevision = null
            dueEditDerived = false
            brandId.value = null
            brandPage = null
            openedDealId = null
            statusComposeDealId = null
            statusPager = null
            _ui.value = _ui.value.copy(
                screen = T1Screen.Home,
                sheet = null,
                sendStage = null,
                pagerIndex = null,
                due = null,
                dueEdit = null,
                brandPage = null,
                dealPage = null,
            )
        }
    }

    override fun confirmDeal(draftId: String) {
        val data = repository ?: return
        val deal = _ui.value.draft?.deal
        val brand = deal?.brandDisplayName.orEmpty()
        val short = deal?.shortName.orEmpty()
        val label = if (brand.isBlank() || short.isBlank()) short else "$brand・$short"
        // 票 #111：確認是連網送出。按鈕能不能按由資料層那一個答案決定，這裡只收下與回報。
        val id = data.confirmDraftDealOnline(draftId) ?: run {
            notice(if (_ui.value.sync.online) "這個商機現在不能歸入" else "現在連不上，等一下再按")
            return
        }
        noticeWithUndo("已歸到〈$label〉", id)
    }

    override fun assignDeal(draftId: String, dealId: String) {
        val data = repository ?: return
        val deal = _ui.value.draft?.deal
        val short = (deal?.choices.orEmpty() + deal?.allChoices.orEmpty())
            .firstOrNull { it.dealId == dealId }?.shortName
            ?: UNNAMED_DEAL_NAME
        val brand = deal?.brandDisplayName.orEmpty()
        val label = if (brand.isBlank()) short else "$brand・$short"
        val id = data.assignDraftToDealOnline(draftId, dealId) ?: run {
            notice(if (_ui.value.sync.online) "這個商機現在不能歸入" else "現在連不上，等一下再選")
            return
        }
        noticeWithUndo("已移到〈$label〉", id)
    }

    /** 開「選品牌或案子」：補拉這個帳號所有品牌的案子（沒網路就用本機快取，別的品牌組會變灰）。 */
    override fun loadAllDeals() {
        val data = repository ?: return
        if (!_ui.value.sync.online || loadingAllDeals) return
        loadingAllDeals = true
        boundScope.launch {
            try {
                data.refreshBrandCatalog()
                data.refreshAllDeals()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 補拉失敗不擋人：本機快取有什麼就列什麼。
            } finally {
                loadingAllDeals = false
                rebuild()
            }
        }
    }

    /**
     * 選了別的品牌的案子：品牌、案子、這一場的待辦與事實一起搬過去（一筆改選品牌的指令）。
     * 新動作要連網：沒網路或雲端還沒回就不能開始；沒網路時畫面本來就把那幾組畫成灰的。
     */
    override fun assignDealToBrand(draftId: String, brandId: String, dealId: String) {
        val data = repository ?: return
        val deal = _ui.value.draft?.deal
        val group = deal?.brandGroups.orEmpty().firstOrNull { it.brandId == brandId }
        val short = group?.deals?.firstOrNull { it.dealId == dealId }?.shortName ?: UNNAMED_DEAL_NAME
        val brand = group?.brandDisplayName.orEmpty()
        val label = when {
            brand.isBlank() -> short
            short.isBlank() -> brand
            else -> "$brand・$short"
        }
        val id = data.assignDraftToDealAcrossBrands(draftId, brandId, dealId)
        if (id == null) {
            notice(if (_ui.value.sync.online) "這個商機現在不能歸入" else "現在連不上，等一下再選")
            return
        }
        noticeWithUndo("已歸到〈$label〉", id)
    }

    override fun pickCallBrand(draftId: String, brandId: String) {
        val data = repository ?: return
        val brandName = data.knownBrands().firstOrNull { it.id == brandId }?.name ?: UNNAMED_BRAND_NAME
        val id = data.pickCallBrand(draftId, brandId)
        if (id == null) { notice(if (_ui.value.sync.online) "這個品牌現在不能選" else "現在連不上，等一下再選"); return }
        noticeWithUndo("已選 $brandName", id)
    }

    override fun changeCallBrand(draftId: String, brandId: String) {
        val data = repository ?: return
        val brandName = data.knownBrands().firstOrNull { it.id == brandId }?.name ?: UNNAMED_BRAND_NAME
        val id = data.pickCallBrand(draftId, brandId, override = true)
        if (id == null) {
            if (brandId == _ui.value.draft?.callMatch?.chosenBrandId) return
            notice(if (_ui.value.sync.online) "這個品牌現在不能選" else "現在連不上，等一下再選")
            return
        }
        noticeWithUndo("已改到 $brandName，其他通話不變", id)
    }

    override fun confirmSuggestedCallBrand(draftId: String) {
        val data = repository ?: return
        val brandName = _ui.value.draft?.callMatch?.suggestedBrandName.orEmpty()
        val id = data.confirmSuggestedCallBrand(draftId)
        if (id == null) { notice(if (_ui.value.sync.online) "這個品牌現在不能選" else "現在連不上，等一下再選"); return }
        noticeWithUndo(if (brandName.isBlank()) "已選品牌" else "已選 $brandName", id)
    }

    override fun rememberCallContact(draftId: String) {
        val data = repository ?: return
        val source = _ui.value.draft?.callMatch?.source
        if (data.rememberCallContact(draftId) == null) { notice("沒有記住"); return }
        notice(if (source == CallSource.LINE_CALL) "已記住這個 LINE 名稱" else "已記住這支電話")
    }

    override fun declineRememberCall(draftId: String) { if (repository?.declineRememberCall(draftId) == true) notice("沒有記住") }

    override fun undoCallPrefill(draftId: String) {
        val data = repository ?: return
        scope.launch {
            val outcome = data.undoCallPrefillOnline(draftId)
            if (repository !== data) return@launch
            if (!outcome.undone) { notice(outcome.errorMessage ?: "沒有東西可以復原"); return@launch }
            notice(when {
                outcome.keptContact -> "已復原歸屬，你改過的聯絡人留著"
                outcome.deletedContact && outcome.clearedBrand -> "已復原 Missy 填的品牌與聯絡人"
                outcome.deletedContact -> "已移除 Missy 建的聯絡人"
                else -> "已復原 Missy 填的歸屬"
            })
        }
    }

    override fun confirmDisambiguatedContact(draftId: String, contactId: String) {
        val data = repository ?: return
        if (data.confirmDisambiguatedContact(draftId, contactId) == null) { notice("沒有存好，再試一次"); return }
        notice("已對應到這位聯絡人")
    }

    override fun createSeparateCallContact(draftId: String, name: String) {
        val data = repository ?: return
        if (data.createCallContactWithName(draftId, name) == null) { notice("沒有建好，再試一次"); return }
        notice("已新增另一位聯絡人")
    }

    override fun pickSuggestedCounterpartOption(draftId: String, optionName: String) {
        val data = repository ?: return
        if (data.createCallContactWithName(draftId, optionName) == null) { notice("沒有記住，再試一次"); return }
        notice("已記住「$optionName」")
    }

    override fun saveCallContactName(draftId: String, name: String) {
        val data = repository ?: return
        if (_ui.value.callNameSave?.saving == true) return
        val shown = _ui.value.callNameSave?.takeIf { it.draftId == draftId }?.cloudNotice
        _ui.value = _ui.value.copy(callNameSave = CallNameSaveView(draftId, name, saving = true, cloudNotice = shown))
        boundScope.launch {
            val result = runCatching { data.saveCallContactName(draftId, name) }.getOrNull()
            if (repository !== data) return@launch
            val pending = _ui.value.callNameSave?.takeIf { it.draftId == draftId }
            if (result is ContactEditResult.Written && result.result is ContactWriteResult.Saved) {
                // 面板看到 done 才收；使用者已經按取消就只跳提示。
                _ui.value = _ui.value.copy(callNameSave = pending?.copy(saving = false, done = true))
                notice("已補上姓名")
                return@launch
            }
            val message = contactEditFailure(result, "姓名沒有存好，再試一次")
            val cloudNotice = (result as? ContactEditResult.Stale)?.let { cloudNoticeFor(data, it) } ?: pending?.cloudNotice
            if (pending == null) notice(message) else {
                _ui.value = _ui.value.copy(callNameSave = pending.copy(saving = false, error = message, cloudNotice = cloudNotice))
            }
        }
    }

    override fun dismissCallNameSave() {
        _ui.value = _ui.value.copy(callNameSave = null)
    }

    private fun cloudNoticeFor(data: MissyRepository, stale: ContactEditResult.Stale) =
        stale.cloud.toCloudNotice(data.knownBrands().map { KnownBrandView(it.id, it.name) })

    private fun contactEditFailure(result: ContactEditResult?, fallback: String): String = when (result) {
        is ContactEditResult.Failed -> result.message.ifBlank { fallback }
        is ContactEditResult.Stale -> "這筆聯絡人已在其他裝置更新，請確認後再存"
        ContactEditResult.Gone -> "這筆聯絡人已在其他裝置刪除"
        is ContactEditResult.Written -> if (result.result is ContactWriteResult.Existing) "這個電話或 Email 已經是另一位聯絡人" else fallback
        null -> fallback
    }

    override fun retryContactDelete(contactId: String) {
        val data = repository ?: return
        boundScope.launch { data.contactCloud.deletes.retry(contactId) }
    }

    override fun dismissContactDelete(contactId: String) {
        repository?.contactCloud?.deletes?.dismiss(contactId)
    }

    override fun createBrandForDraft(draftId: String, rawName: String): NewBrandStart {
        val data = repository ?: return NewBrandStart.Failed("現在不能新增品牌")
        val result = data.createBrandForDraft(draftId, rawName)
        if (result is NewBrandStart.Started) {
            noticeWithUndo("已歸到〈${result.name}〉", result.clientMutationId)
        }
        return result
    }

    /**
     * 跨品牌選案被拒或斷線：同一個 client_mutation_id、同一個 base 再送一次（雲端有冪等）。
     * 資料層回什麼就說什麼：一定看得到結果，不會按了沒反應。
     */
    override fun retryCrossBrand(clientMutationId: String): Boolean {
        if (clientMutationId in retries) return false
        val data = repository ?: return false
        val deal = _ui.value.draft?.deal
        val draftId = _ui.value.draft?.draftId.orEmpty()
        val newBrandName = deal?.newBrandName?.takeIf { it.isNotBlank() }
            ?: data.newBrandDraftName(draftId).takeIf { it.isNotBlank() }
        // 重試前就拿定搬去哪裡（票 #115）：失敗後畫面已回到原本的案子，不能從畫面讀。
        val label = data.crossBrandTargetLabel(clientMutationId)
        retries += clientMutationId
        boundScope.launch {
            val result = try {
                data.retryCrossBrandNow(clientMutationId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                CrossBrandRetry.STILL_FAILED
            } finally {
                retries.remove(clientMutationId)
            }
            when (result) {
                CrossBrandRetry.APPLIED -> when {
                    label.isBlank() -> notice("已歸到")
                    newBrandName != null -> notice("已歸到〈$label〉")
                    else -> noticeWithUndo("已歸到〈$label〉", clientMutationId)
                }
                CrossBrandRetry.STILL_FAILED -> notice("還沒送出：現在連不上，等一下再按重試")
                CrossBrandRetry.REJECTED -> if (newBrandName != null) {
                    notice("新增品牌沒有成功：${data.newBrandDraftError(draftId).orEmpty().ifBlank { "請再試一次" }}")
                } else {
                    notice("雲端不收這次歸入商機，這一筆已經收掉；草稿回到原本的商機")
                }
                CrossBrandRetry.STALE -> notice("這次跨品牌歸入商機已被較新的改動取代，草稿維持現在的商機")
                CrossBrandRetry.GONE -> Unit
            }
            rebuild()
        }
        return true
    }

    /** 放棄這一筆跨品牌歸案：不再送，畫面回到原本的案子。 */
    override fun discardCrossBrand(clientMutationId: String): Boolean {
        val data = repository ?: return false
        if (!data.dismissCrossBrand(clientMutationId)) return false
        notice("已經放棄這次歸入商機，草稿回到原本的商機")
        rebuild()
        return true
    }

    override fun createDealForDraft(draftId: String, shortName: String) {
        val data = repository ?: return
        val name = shortName.trim()
        if (name.isEmpty()) return
        val brand = _ui.value.draft?.deal?.brandDisplayName.orEmpty()
        val label = if (brand.isBlank()) name else "$brand・$name"
        // 票 #111：開新案是連網送出；打的名字留在本機，成功建立後才清掉。
        val id = data.createDealForDraftOnline(draftId, name) ?: run {
            notice(if (_ui.value.sync.online) "這個名字現在不能建立商機" else "現在連不上，等一下再按")
            return
        }
        noticeWithUndo("已建立並歸到〈$label〉", id)
    }

    /**
     * 歸案被拒或斷線：同一個 client_mutation_id 再送一次（雲端有冪等）。
     * 資料層回什麼就說什麼：一定看得到結果，不會按了沒反應。
     */
    override fun retryDealAssignment(clientMutationId: String): Boolean {
        if (clientMutationId in retries) return false
        val data = repository ?: return false
        val label = data.dealAssignmentTargetLabel(clientMutationId)
        retries += clientMutationId
        boundScope.launch {
            val result = try {
                data.retryDealAssignmentNow(clientMutationId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                DealAssignmentRetry.STILL_FAILED
            } finally {
                retries.remove(clientMutationId)
            }
            when (result) {
                // 重試已經是送出後的事：4 秒復原窗過了，這裡只交代結果，不給一顆按了會失敗的復原。
                DealAssignmentRetry.APPLIED ->
                    if (label.isBlank()) notice("已歸到") else notice("已歸到〈$label〉")
                DealAssignmentRetry.STILL_FAILED -> notice("還沒送出：現在連不上，等一下再按重試")
                DealAssignmentRetry.REJECTED -> notice("雲端不收這次歸入商機，這一筆已經收掉；草稿回到原本的商機")
                DealAssignmentRetry.GONE -> Unit
            }
            rebuild()
        }
        return true
    }

    /** 放棄這一筆歸案：不再送，畫面回到原本的案子。 */
    override fun discardDealAssignment(clientMutationId: String): Boolean {
        val data = repository ?: return false
        if (!data.dismissDealAssignment(clientMutationId)) return false
        notice("已經放棄這次歸入商機，草稿回到原本的商機")
        rebuild()
        return true
    }

    override fun rememberDealName(draftId: String, name: String) {
        repository?.rememberNewDealName(draftId, name)
    }

    override fun snoozeDeal(draftId: String) {
        repository?.snoozeDeal(draftId)
    }

    override fun restoreDeal(draftId: String) {
        repository?.restoreDeal(draftId)
    }

    override fun openBrand(brandId: String) {
        if (brandId.isBlank()) return
        contactEditor.runAfterGuard {
            clearMailTransient()
            turnPage {
                this.brandId.value = brandId
                brandNames.dismiss()
                openedDealId = null
                statusComposeDealId = null
                statusPager = null
                _ui.value = _ui.value.copy(
                    screen = T1Screen.Brand,
                    sheet = null,
                    sendStage = null,
                    pagerIndex = null,
                    dealPage = null,
                )
            }
            repository?.let(::refreshGmailInBackground)
        }
    }

    override fun openDeal(dealId: String) {
        if (dealId.isBlank()) return
        contactEditor.runAfterGuard { turnToDeal(dealId) }
    }

    /** 換到案子頁；[otherBrandId] 是從品牌頁以外直接挑了別的品牌的案子。 */
    private fun turnToDeal(dealId: String, otherBrandId: String? = null) {
        clearMailTransient()
        turnPage {
            if (otherBrandId != null && otherBrandId != brandId.value) {
                brandPage = null
                brandId.value = otherBrandId
            }
            openedDealId = dealId
            statusComposeDealId = null
            statusPager = null
            val deal = _ui.value.brandPage?.deals?.firstOrNull { it.dealId == dealId }
            _ui.value = _ui.value.copy(
                screen = T1Screen.Deal,
                sheet = null,
                sendStage = null,
                pagerIndex = null,
                dealPage = deal,
            )
        }
        rebuild()
        repository?.let { data ->
            boundScope.launch {
                runCatching { data.refreshDealUpdates(dealId) }
                if (repository === data && _boundWorkspace.value == data.workspaceId) rebuild()
            }
        }
    }

    override fun backToBrand() = goBack()

    // ------------------------------------------------------------ 票 #342 底部 Missy 按鈕

    private enum class MissyStep { CHAT, PICK_DEAL }

    /** 開到哪一步；null = 沒開。 */
    private var missyStep: MissyStep? = null

    /** App 在不在前景（MainActivity 告訴我們）；不在就不替使用者開麥克風。 */
    private var foreground = true

    fun setForeground(value: Boolean) {
        foreground = value
        if (value) todoAsks.refresh() else profile.interrupt()
    }

    private fun missyView(): MissyView? {
        val step = missyStep ?: return null
        if (step == MissyStep.CHAT) return MissyView(chat = todoAsks.mergeInto(chat.view()))
        val brands = repository?.brandsWithDeals().orEmpty().map { group ->
            BrandPickerBrand(
                group.brandId,
                group.brandDisplayName,
                group.deals.map { BrandPickerDeal(it.dealId, it.shortName) },
            )
        }
        return MissyView(picking = true, brands = brands)
    }

    override fun openMissy() {
        val data = repository
        if (data == null) {
            notice("先登入才能和 Missy 說話")
            return
        }
        missyStep = MissyStep.CHAT; todoAsks.refresh(); _ui.value.notice?.undo?.clientMutationId?.takeIf(data::isTodoAskAction)?.let(::clearUndoNotice); chat.opened()
        rebuild(); loadAllDeals(); refreshBrandsInBackground(data)
    }

    override fun closeMissy() {
        profile.interrupt()
        missyStep = null
        _ui.value = _ui.value.copy(missy = null)
    }

    override fun openChatSource(sourceId: String) = chat.openSource(sourceId)
    override fun answerTodoAsk(todoId: String, answer: TodoAskAnswer) = todoAsks.answer(todoId, answer); override fun undoTodoAsk(todoId: String) = todoAsks.undo(todoId); override fun confirmDealWonFromAsk(dealId: String) = todoAsks.confirmWon(dealId)
    override fun setChatDraft(text: String) = chat.setDraft(text)
    override fun sendChat(text: String) = chat.send(text)
    override val chatFiles: ChatFileActions get() = chat.files; internal val chatFilePlatform get() = chat.files; internal val chatBusy get() = chat.view().busy /* 忙時送的話和語音都不收 */
    override fun retryChat(entryId: String) = chat.retry(entryId)
    override fun undoChatCard(entryId: String) = chat.undo(entryId)
    override fun openProfileEditor() = profile.form.openEditor()
    override fun closeProfileEditor() = profile.form.closeEditor()
    override fun saveProfile(values: List<String>) = profile.form.saveEditor(values)
    override fun finishProfileRecording() = chat.finishProfileRecording()
    override fun cancelProfileRecording() = profile.form.cancelRecording()
    override fun discardProfileRecording(entryId: String) = profile.discard(entryId); override val companyPage: CompanyInfoPageActions get() = companyLibrary; override fun setCompanyInfoEnabled(enabled: Boolean, insteadOfDelete: Boolean) = companyLibrary.setEnabled(enabled, insteadOfDelete); override fun deleteCompanyInfo() = companyLibrary.delete(); override fun restoreCompanyInfo(infoId: String) = companyLibrary.restore(infoId); override fun pickCompanyInfoChoice(group: Int, option: String) = companyLibrary.pickChoice(group, option); override fun saveCompanyInfoEdit(content: String) = companyLibrary.save(content); override fun openCompanyCitation(citationId: String) = companyInfo.openCitation(citationId); override fun closeCompanyCitation() = companyInfo.closeCitation()
    override fun startProfileRecording() {
        val data = repository ?: return
        if (data.hasMicrophonePermission()) return chat.startProfileRecording()
        profileMicPending = true
        requestMicrophone()
    }

    override fun missyRecord() {
        if (missyStep == null) return
        val home = _ui.value.home
        closeMissy()
        // 跟首頁錄音那一格同一個順序；開不了新場的兩種狀況不能按了沒反應。
        val interrupted = home.interrupted
        when {
            repository == null -> notice("先登入才能錄音")
            home.recording != null -> openRecording()
            interrupted != null -> resumeRecording(interrupted.recordingId)
            else -> startRecording()
        }
    }

    override fun missyUpdateStatus() {
        if (missyStep == null) return
        val dealHere = openedDealId?.takeIf { _ui.value.screen == T1Screen.Deal }
        if (dealHere == null) {
            missyStep = MissyStep.PICK_DEAL
            rebuild()
            return
        }
        closeMissy()
        openStatusUpdate(dealHere)
    }

    override fun missyPickDeal(brandId: String, dealId: String) {
        if (missyStep == null || dealId.isBlank()) return
        closeMissy()
        contactEditor.runAfterGuard {
            turnToDeal(dealId, brandId)
            openStatusUpdate(dealId)
        }
    }

    // ------------------------------------------------------------ 票 #340 返回

    /** 頁面左上角返回鍵和系統返回都走這裡：先收疊在頁面上的行事曆設定，再回剛才那一頁。 */
    override fun goBack() {
        val screen = _ui.value.screen
        if (screen == T1Screen.Home) return
        if (calendarPage != CalendarPage.NONE && (screen == T1Screen.Settings || screen == T1Screen.Armed)) {
            return closeCalendarSettings()
        }
        when (screen) {
            T1Screen.Settings -> closeSettings(); T1Screen.CompanyInfo -> companyLibrary.back()
            T1Screen.Armed -> closeArmedPage()
            else -> leavePage()
        }
    }

    private fun leavePage() {
        contactEditor.runAfterGuard {
            val screen = _ui.value.screen
            clearMailTransient()
            callHelperSheet = null
            val page = (history.back(::stillThere) ?: here().copy(screen = parentScreen(screen), openedDealId = null))
                .orBrandList()
            if (page.screen == T1Screen.Home) backHome() else show(page)
        }
    }

    private fun here() = PageRef(
        screen = _ui.value.screen,
        visit = history.visit,
        draftId = draftId.value,
        draft = draft,
        recordingId = recordingId.value,
        processingId = processingId.value,
        processing = processing,
        brandId = brandId.value,
        brandPage = brandPage,
        openedDealId = openedDealId,
        dueTodoId = dueTodoId.value,
        due = due,
        tab = _ui.value.tab,
        pagerIndex = _ui.value.pagerIndex,
    )

    /** 換到不同的頁面才記下原頁；收完音換到處理進度時，收音頁已經沒得回。 */
    private inline fun turnPage(open: () -> Unit) {
        val from = here()
        open()
        val to = _ui.value.screen
        if (to != from.screen && missyStep != null) closeMissy()
        if (to == from.screen || (from.screen == T1Screen.Recording && to == T1Screen.Processing)) return
        history.turned(from)
        _ui.value = _ui.value.copy(visit = history.visit)
    }

    private fun stillThere(page: PageRef): Boolean = when (page.screen) {
        T1Screen.Home, T1Screen.Settings, T1Screen.Armed, T1Screen.BrandList, T1Screen.Brand, T1Screen.CallRecording, T1Screen.Skipped, T1Screen.MeetingPrep, T1Screen.CompanyInfo -> true
        T1Screen.Recording -> recording != null
        T1Screen.Processing -> page.processingId != null
        T1Screen.Draft, T1Screen.Pager -> page.draftId?.let { repository?.canOpenDraft(it) } == true
        T1Screen.Transcript -> page.recordingId != null
        T1Screen.Due -> page.dueTodoId != null
        T1Screen.Deal -> page.openedDealId != null
    }

    /** 同一個對象的資料層訂閱還在，內容是新的就不拿舊的蓋掉；換了對象才先墊上離開時的內容。 */
    private fun show(page: PageRef) {
        if (draftId.value != page.draftId) {
            draft = page.draft
            draftId.value = page.draftId
        }
        recordingId.value = page.recordingId
        if (processingId.value != page.processingId) {
            processing = page.processing
            processingId.value = page.processingId
        }
        if (brandId.value != page.brandId) {
            brandPage = page.brandPage
            brandId.value = page.brandId
        }
        openedDealId = page.openedDealId
        if (dueTodoId.value != page.dueTodoId) {
            due = page.due
            dueTodoId.value = page.dueTodoId
        }
        dueEdit = null
        dueDoneRevision = null
        dueEditDerived = false
        statusComposeDealId = null
        statusPager = null
        _ui.value = _ui.value.copy(
            screen = page.screen,
            visit = history.visit,
            tab = page.tab,
            pagerIndex = page.pagerIndex,
            sheet = null,
            sendStage = null,
            settings = SettingsView(),
            callHelperSheet = null,
        )
        rebuild()
    }

    // ------------------------------------------------------------ 票 #224 更新狀況

    override fun openStatusUpdate(dealId: String) {
        if (dealId.isBlank() || statusSending.containsKey(dealId)) return
        val draft = statusDrafts[dealId] ?: StatusDraft("")
        statusDrafts[dealId] = draft.copy(leaveConfirm = false)
        statusComposeDealId = dealId
        statusPager = null
        rebuild()
    }

    override fun setStatusUpdateText(text: String) {
        val dealId = statusComposeDealId ?: return
        val draft = statusDrafts[dealId] ?: return
        if (draft.text == text) return
        statusDrafts[dealId] = draft.copy(text = text, alert = StatusUpdateAlertUi.NONE, leaveConfirm = false)
        rebuild()
    }

    override fun pasteStatusUpdate() {
        val dealId = statusComposeDealId ?: return
        val draft = statusDrafts[dealId] ?: return
        val pasted = clipboardText().orEmpty()
        if (pasted.isBlank()) {
            notice("剪貼簿沒有文字")
            return
        }
        statusDrafts[dealId] = draft.copy(text = pasted, alert = StatusUpdateAlertUi.NONE, leaveConfirm = false)
        rebuild()
    }

    override fun requestLeaveStatusUpdate() {
        val dealId = statusComposeDealId ?: return
        val draft = statusDrafts[dealId] ?: return
        if (draft.text.isBlank()) {
            statusDrafts.remove(dealId)
            statusComposeDealId = null
        } else {
            statusDrafts[dealId] = draft.copy(leaveConfirm = true)
        }
        rebuild()
    }

    override fun keepEditingStatusUpdate() {
        val dealId = statusComposeDealId ?: return
        val draft = statusDrafts[dealId] ?: return
        statusDrafts[dealId] = draft.copy(leaveConfirm = false)
        rebuild()
    }

    override fun discardStatusUpdate() {
        val dealId = statusComposeDealId ?: return
        statusDrafts.remove(dealId)
        statusComposeDealId = null
        rebuild()
    }

    override fun submitStatusUpdate() {
        val data = repository ?: return
        val dealId = statusComposeDealId ?: return
        val draft = statusDrafts[dealId] ?: return
        if (statusSending.containsKey(dealId)) return
        val text = draft.text.trim()
        if (text.isEmpty()) return
        if (text.codePointCount(0, text.length) > MAX_STATUS_UPDATE_CHARS) {
            statusDrafts[dealId] = draft.copy(alert = StatusUpdateAlertUi.TOO_LONG, leaveConfirm = false)
            rebuild()
            return
        }
        val epoch = statusEpoch[dealId] ?: 0
        val requestId = dealUpdateRequestId(data.workspaceId, dealId, text, epoch, statusSessionSalt)
        val token = ++statusRequestSeq
        statusSending[dealId] = StatusSending(dealId, text, clock.nowMs(), requestId, token)
        statusComposeDealId = null
        rebuild()
        boundScope.launch {
            val result = try {
                data.submitDealUpdate(dealId, text, requestId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                DealUpdateSubmitResult.Failed(DealUpdateFailure.OTHER)
            }
            if (repository !== data || _boundWorkspace.value != data.workspaceId) return@launch
            if (statusSending[dealId]?.token != token) return@launch
            statusSending.remove(dealId)
            val current = statusDrafts[dealId] ?: draft.copy(text = text)
            when (result) {
                is DealUpdateSubmitResult.Suggested -> {
                    statusDrafts.remove(dealId)
                    statusEpoch[dealId] = epoch + 1
                }
                DealUpdateSubmitResult.NoSuggestion -> {
                    statusDrafts[dealId] = current.copy(
                        text = current.text.ifBlank { text },
                        alert = StatusUpdateAlertUi.UNCLEAR,
                        leaveConfirm = false,
                    )
                    if (_ui.value.screen == T1Screen.Deal && openedDealId == dealId) statusComposeDealId = dealId
                }
                is DealUpdateSubmitResult.Failed -> {
                    if (result.failure == DealUpdateFailure.EXPIRED) statusEpoch[dealId] = epoch + 1
                    statusDrafts[dealId] = current.copy(
                        text = current.text.ifBlank { text },
                        alert = statusAlert(result.failure),
                        leaveConfirm = false,
                    )
                    if (_ui.value.screen == T1Screen.Deal && openedDealId == dealId) statusComposeDealId = dealId
                }
            }
            rebuild()
        }
    }

    private fun statusAlert(failure: DealUpdateFailure): StatusUpdateAlertUi = when (failure) {
        DealUpdateFailure.NETWORK, DealUpdateFailure.TIMEOUT -> StatusUpdateAlertUi.OFFLINE
        DealUpdateFailure.EXPIRED -> StatusUpdateAlertUi.EXPIRED
        else -> StatusUpdateAlertUi.FAILED
    }

    /** 票 #396：往來上點「更新狀況」看當時套用的項目。 */
    private fun updateRecordView(deal: DealSummaryView?): UpdateRecordView? {
        val (dealId, suggestionId) = notes.openedRecord() ?: return null
        val record = deal?.takeIf { it.dealId == dealId }?.appliedUpdates
            ?.firstOrNull { it.suggestionId == suggestionId } ?: return null
        return UpdateRecordView(
            timeLabel = T1Format.dateTime(record.createdAt.seconds * 1_000, zone),
            items = record.itemsList.map { updateRecordItemView(it, dealId, repository) },
        )
    }

    private fun statusApplySyncView(suggestionId: String): MutationSyncView? {
        val sync = repository?.statusUpdateApplySync(suggestionId) ?: return null
        return MutationSyncView(
            state = when (sync.state) {
                MutationSyncState.SYNCED -> MutationSyncStateUi.SYNCED
                MutationSyncState.WAITING -> MutationSyncStateUi.WAITING
                MutationSyncState.REJECTED -> MutationSyncStateUi.REJECTED
            },
            clientMutationId = sync.clientMutationId,
            rejection = sync.rejection?.let(::toRejection),
            retrying = sync.clientMutationId != null && sync.clientMutationId in retries,
            onlineAction = true,
            retryEnabled = _ui.value.sync.online,
        )
    }

    private fun dealUpdateCards(dealId: String, deal: DealSummaryView?): List<DealUpdateCardView> {
        val suggestions = repository?.visibleDealUpdateSuggestions(dealId).orEmpty()
        return suggestions.map { suggestion ->
            val items = suggestion.itemsList.map { dealUpdateItemView(it, deal, repository) }
            val quotes = items.map { it.quote.trim() }.filter { it.isNotEmpty() }.distinct()
            val timeMs = if (suggestion.hasCreatedAt()) suggestion.createdAt.toEpochMs() else clock.nowMs()
            val previewTitle = items.firstOrNull { it.kind == DealUpdateItemKindUi.ADD_FACT || it.kind == DealUpdateItemKindUi.REPLACE_FACT }
                ?.title?.ifBlank { null }
                ?: items.firstOrNull {
                    it.kind == DealUpdateItemKindUi.ADD_TODO ||
                        it.kind == DealUpdateItemKindUi.ANSWER_PENDING ||
                        it.kind == DealUpdateItemKindUi.UPDATE_TODO ||
                        it.kind == DealUpdateItemKindUi.REVISE_LETTER ||
                        it.kind == DealUpdateItemKindUi.RENAME_BRAND ||
                        it.kind == DealUpdateItemKindUi.SET_EXPECTED_CLOSE ||
                        it.kind == DealUpdateItemKindUi.SET_PROGRESS
                }?.title?.ifBlank { null }
                ?: items.firstOrNull()?.title?.ifBlank { null }
                ?: "更新建議"
            DealUpdateCardView(
                suggestionId = suggestion.suggestionId,
                dealId = dealId,
                timeLabel = T1Format.dateTime(timeMs, zone),
                quotes = quotes,
                items = items,
                previewTitle = previewTitle,
                applySync = statusApplySyncView(suggestion.suggestionId),
            )
        }
    }

    private fun statusPagerView(state: StatusPagerState, deal: DealSummaryView?, brandName: String): StatusUpdatePagerView? {
        val current = deal ?: return null
        val suggestion = repository?.dealUpdateSuggestions(state.dealId)
            ?.firstOrNull { it.suggestionId == state.suggestionId } ?: return null
        val chosen = statusUseNew[state.suggestionId].orEmpty()
        val items = suggestion.itemsList.mapIndexed { index, item ->
            dealUpdateItemView(item, current, repository).copy(index = index, useNew = index in chosen)
        }
        val quotes = items.map { it.quote.trim() }.filter { it.isNotEmpty() }.distinct()
        val closeIds = suggestion.itemsList.mapNotNull { if (it.hasCloseTodo()) it.closeTodo.todoId else null }.toSet()
        val timeMs = if (suggestion.hasCreatedAt()) suggestion.createdAt.toEpochMs() else clock.nowMs()
        return StatusUpdatePagerView(
            dealId = state.dealId,
            suggestionId = state.suggestionId,
            index = state.index.coerceIn(0, 1),
            brandName = brandName,
            shortName = current.shortName,
            brandMonogram = brandName.ifBlank { current.shortName }.take(1),
            timeLabel = T1Format.dateTime(timeMs, zone),
            quotes = quotes,
            suggestedFacts = items.filter { it.kind == DealUpdateItemKindUi.ADD_FACT || it.kind == DealUpdateItemKindUi.REPLACE_FACT },
            addedTodos = items.filter { it.kind == DealUpdateItemKindUi.ADD_TODO },
            answeredPendings = items.filter { it.kind == DealUpdateItemKindUi.ANSWER_PENDING },
            updatedTodos = items.filter { it.kind == DealUpdateItemKindUi.UPDATE_TODO },
            revisedLetters = items.filter { it.kind == DealUpdateItemKindUi.REVISE_LETTER },
            renamedBrands = items.filter { it.kind == DealUpdateItemKindUi.RENAME_BRAND },
            expectedCloses = items.filter { it.kind == DealUpdateItemKindUi.SET_EXPECTED_CLOSE },
            progressItems = items.filter { it.kind == DealUpdateItemKindUi.SET_PROGRESS },
            todos = current.todos,
            closeTodoIds = closeIds,
        )
    }

    override fun openStatusPager(dealId: String, suggestionId: String) {
        val exists = repository?.visibleDealUpdateSuggestions(dealId)?.any { it.suggestionId == suggestionId } == true
        if (!exists) return
        statusComposeDealId = null
        statusPager = StatusPagerState(dealId, suggestionId, 0)
        rebuild()
        if (staleProgress(suggestionId)) catchUpDeal(dealId)
    }

    private fun staleProgress(suggestionId: String): Boolean =
        _ui.value.statusPager?.takeIf { it.suggestionId == suggestionId }?.progressItems.orEmpty().any { it.stale }

    /** 建議看得到別台改過的值、這台還沒有（票 #413）：補讀這一案。 */
    private fun catchUpDeal(dealId: String) {
        val data = repository ?: return
        boundScope.launch {
            data.readChatDeal(dealId)
            if (repository === data) rebuild()
        }
    }

    override fun openStatusPagerAt(index: Int) {
        val current = statusPager ?: return
        statusPager = current.copy(index = index.coerceIn(0, 1))
        rebuild()
    }

    override fun closeStatusPager() {
        statusPager = null
        rebuild()
    }

    override fun chooseStatusProgress(suggestionId: String, index: Int, useNew: Boolean) {
        val chosen = statusUseNew[suggestionId].orEmpty()
        statusUseNew[suggestionId] = if (useNew) chosen + index else chosen - index
        rebuild()
    }

    override fun completeStatusUpdate(dealId: String, suggestionId: String) {
        val data = repository ?: return
        if (staleProgress(suggestionId)) {
            notice("推進清單別處改過，讀到目前的值再按一次")
            catchUpDeal(dealId)
            return
        }
        // 推進清單只套看得到、沒被填過不同值的，加上你選了「用這次」的。
        val progress = _ui.value.statusPager?.takeIf { it.suggestionId == suggestionId }?.progressItems.orEmpty()
            .filter { it.targetText == null || it.useNew }
            .map { it.index }
        val id = data.startStatusUpdateApply(suggestionId, progress)
        if (id == null) {
            notice(if (_ui.value.sync.online) "這次現在不能完成" else "現在連不上，等一下再按")
            return
        }
        statusPager = null
        noticeWithUndo("已更新案情", id)
        rebuild()
    }

    override fun finishStatusStamp(todoId: String) {
        repository?.finishStatusStamp(todoId)
        rebuild()
    }

    override fun retryStatusUpdateApply(clientMutationId: String): Boolean {
        if (clientMutationId in retries) return false
        val data = repository ?: return false
        if (!data.hasStatusUpdateApply(clientMutationId)) return false
        retries += clientMutationId
        rebuild()
        boundScope.launch {
            try {
                data.retryStatusUpdateApplyNow(clientMutationId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 還是連不上：留在原狀，畫面保留重試與放棄。
            } finally {
                retries.remove(clientMutationId)
                rebuild()
            }
        }
        return true
    }

    override fun discardStatusUpdateApply(clientMutationId: String): Boolean {
        val data = repository ?: return false
        if (!data.discardStatusUpdateApply(clientMutationId)) return false
        rebuild()
        return true
    }

    /** 明天 09:00（台北時間）的絕對毫秒：由手機用現在時間算出，不信雲端也不寫死日期。 */
    private fun nextFactAskAtMs(): Long {
        val today = java.time.Instant.ofEpochMilli(clock.nowMs()).atZone(FACT_SNOOZE_ZONE).toLocalDate()
        return today.plusDays(1).atTime(FACT_SNOOZE_HOUR, 0).atZone(FACT_SNOOZE_ZONE).toInstant().toEpochMilli()
    }

    override fun promoteFact(factId: String) {
        val data = repository ?: return
        val id = data.startFactAction(factId, FactActionKind.PROMOTE) ?: return
        noticeWithUndo("已改成已確認", id)
        rebuild()
    }

    override fun snoozeFact(factId: String) {
        val data = repository ?: return
        val until = nextFactAskAtMs()
        val id = data.startFactAction(factId, FactActionKind.SNOOZE, laterUntilMs = until) ?: return
        noticeWithUndo("已稍後，明天 09:00 再問你", id)
        rebuild()
    }

    override fun retryFactAction(clientMutationId: String): Boolean {
        if (clientMutationId in retries) return false
        val data = repository ?: return false
        if (!data.hasOnlineFactAction(clientMutationId)) return false
        retries += clientMutationId
        rebuild()
        boundScope.launch {
            try {
                data.retryFactAction(clientMutationId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // 還是連不上：留在原狀等使用者再按重試；不另外跳新的說明。
            } finally {
                retries.remove(clientMutationId)
                rebuild()
            }
        }
        return true
    }

    override fun discardFactAction(clientMutationId: String): Boolean {
        val data = repository ?: return false
        if (!data.discardFactAction(clientMutationId)) return false
        rebuild()
        return true
    }

    override fun openBrands() {
        contactEditor.runAfterGuard {
            clearMailTransient()
            val data = repository
            if (data == null) {
                notice("先登入才能看品牌")
                return@runAfterGuard
            }
            turnPage {
                brandId.value = null
                brandPage = null
                brandNames.dismiss()
                openedDealId = null
                statusComposeDealId = null
                statusPager = null
                _ui.value = _ui.value.copy(screen = T1Screen.BrandList, sheet = null, sendStage = null, pagerIndex = null, dealPage = null)
            }
            history.clear() // 分頁是第一層：返回回「下一步」。
            data.refreshBrandList()
            rebuild()
        }
    }

    override fun openNewBrand() = brandNames.openNew()
    override val brandImport: BrandImportActions get() = brandNames.import
    override fun openRenameBrand(fromChat: String?) = brandNames.openRename(fromChat)
    override fun dismissBrandName() = brandNames.close()
    override fun submitBrandName(name: String) = brandNames.submit(name)
    override fun openNewDeal() = dealNames.openNew()
    override fun openRenameDeal(fromChat: String?) = dealNames.openRename(fromChat)
    override fun openDealOf(brandId: String, dealId: String) {
        if (brandId.isNotBlank() && dealId.isNotBlank()) contactEditor.runAfterGuard { turnToDeal(dealId, brandId) }
    }
    override fun dismissDealName() = dealNames.close()
    override fun submitDealName(name: String, status: String) = dealNames.submit(name, status)
    override fun undoDraftAssignment(draftId: String) = draftAutoActions.undoAssignment(draftId)
    override fun undoDraftTodo(draftId: String, todoId: String) = draftAutoActions.undoTodo(draftId, todoId)
    override fun undoDraftAutoAll(draftId: String) = draftAutoActions.undoAll(draftId)
    override fun undoDraftProgress(draftId: String, itemId: String) = draftAutoActions.undoProgress(draftId, itemId)
    override fun undoDraftStage(draftId: String) = draftAutoActions.undoStage(draftId)
    override fun undoDraftExpectedClose(draftId: String) = draftAutoActions.undoExpectedClose(draftId)
    override fun undoDraftCareItem(draftId: String, factId: String) = draftAutoActions.undoCareItem(draftId, factId)
    override fun applyDraftStage(draftId: String, stage: com.toptomcruise.missy.v2.data.deal.DealPhase) = draftAutoActions.applyStage(draftId, stage)
    override fun assignDraftTodoDeal(draftId: String, todoId: String, dealId: String) = draftAutoActions.answerTodo(draftId, todoId, dealId)
    override fun renameDraftBrand(draftId: String, brandId: String, newName: String) = draftAutoActions.renameBrand(draftId, brandId, newName)
    override fun renameDraftDeal(draftId: String, dealId: String, newName: String) = draftAutoActions.renameDeal(draftId, dealId, newName)
    override fun pickSimilarBrand(draftId: String, brandId: String) = draftAutoActions.pickSimilarBrand(draftId, brandId)
    override fun pickSimilarDeal(draftId: String, brandId: String, dealId: String) =
        if (brandId.isNotBlank() && brandId != _ui.value.draft?.deal?.brandId) assignDealToBrand(draftId, brandId, dealId)
        else assignDeal(draftId, dealId)
    override fun openExpectedClose() = dealCloses.open()
    override fun dismissExpectedClose() = dealCloses.close()
    override fun saveExpectedClose(date: String) = dealCloses.save(date)
    override fun decideExpectedClose(adopt: Boolean) = dealCloses.decide(adopt)
    override fun checkDealProgress(itemId: String, done: Boolean, note: String) = dealProgressEdits.check(itemId, done, note)
    override fun saveDealTerm(itemId: String, value: com.toptomcruise.missy.v2.DealTermValue?) = dealProgressEdits.saveTerm(itemId, value)
    override fun confirmStageSuggestion() = dealProgressEdits.confirmSuggestion()
    override fun dismissStageSuggestion() = dealProgressEdits.dismiss()
    override fun decideProgressCandidate(
        dealId: String,
        draftId: String,
        itemId: String,
        decision: com.toptomcruise.missy.v2.DealProgressDecision,
        baseRevision: Long,
    ) = dealProgressEdits.decide(dealId, draftId, itemId, decision, baseRevision)
    override fun openDealStage() = dealStages.open()
    override fun dismissDealStage() = dealStages.close()
    override fun submitDealStage(stage: com.toptomcruise.missy.v2.data.deal.DealPhase) = dealStages.submit(stage)
    override fun openNote(noteId: String?) = notes.open(noteId)
    override fun closeNote() = notes.close()
    override fun submitNote(text: String, date: java.time.LocalDate?) = notes.submit(text, date)
    override fun deleteNote() = notes.delete()
    override fun openUpdateRecord(suggestionId: String) = notes.openRecord(suggestionId)
    override fun dismissUpdateRecord() = notes.closeRecord()
    override fun openBrandNote() = brandNotes.open()
    override fun dismissBrandNote() = brandNotes.close()
    override fun submitBrandNote(text: String) = brandNotes.submit(text)
    override fun dismissNotification() {
        _ui.value = _ui.value.copy(notificationVisible = false)
    }

    override fun dismissSheet() {
        if (_ui.value.sheet?.kind == SheetKind.Storage) repository?.clearPendingRecordingStart()
        _ui.value = _ui.value.copy(sheet = null)
    }

    override fun setDraftTab(tab: DraftTab) {
        _ui.value = _ui.value.copy(tab = resolveDraftTab(tab))
    }

    override fun setMailMode(mode: MailMode) {
        _ui.value = _ui.value.copy(mailMode = mode)
    }

    // ------------------------------------------------------------ 待查、待辦、信稿

    override fun answerPending(pendingId: String, kind: PendingAnswerKind, text: String): String? {
        // 票 #109：四種回答都是連網送出；沒網路或這一題還有動作在路上時資料層會回 null，畫面留著打的字。
        val id = repository?.pendingAnswerOnline(pendingId, kind, text)
        if (id != null) {
            when (kind) {
                PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM -> noticeWithUndo("已補上這句", id)
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT -> noticeWithUndo("已補上你的答案", id)
                PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED -> noticeWithUndo("這場沒談到", id)
                PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN -> noticeWithUndo("之後不再問這題", id)
                else -> Unit
            }
        }
        return id
    }

    override fun confirmPending(pendingId: String): String? {
        val id = repository?.confirmPendingOnline(pendingId)
        if (id != null) noticeWithUndo("已補上這句", id)
        return id
    }

    /**
     * 重試只在原地顯示「正在送出」，不讓同一張卡再按一次。
     * 一次重試成功，舊 id 就作廢（`DraftEditor.retry` 一定換新 id）：舊 id 留在集合裡不用收，
     * 哪一頁的快照還拿著它就會顯示「正在送出」，換成新 id 自然解鎖。
     * 只有失敗、或按下去時那一筆其實已經不是被拒絕（id 沒有換），才把它拿掉；
     * 這樣同一個 id 之後再被拒絕時還能再按。
     */
    override fun retryRejected(clientMutationId: String): String? {
        if (clientMutationId in retries) return null
        val data = repository ?: return null
        retries += clientMutationId
        rebuild()
        boundScope.launch {
            val outcome = try {
                data.retryRejected(clientMutationId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                RetryOutcome.Failed
            }
            when (outcome) {
                // 舊 id 作廢：留著，等每一頁的快照換成新 id。新的一筆與它的 base 由資料層記下
                // （dueReplyState 讀得到），畫面不用自己記；晚回來時也不會蓋掉使用者後來送的那一筆。
                is RetryOutcome.Retried -> Unit
                RetryOutcome.NotRejected -> retries.remove(clientMutationId)
                RetryOutcome.Failed -> {
                    retries.remove(clientMutationId)
                    notice("現在連不上，內容還在，等一下再送一次")
                }
            }
            rebuild()
        }
        return null
    }


    override fun discardRejected(clientMutationId: String): Boolean = repository?.discardRejected(clientMutationId) == true

    /**
     * 連網送出的完成／稍後／移除被拒或斷線：同一個 client_mutation_id 再送一次。
     * 送出中由資料層擋住重複點，畫面只等下一次快照換成「已送出」或再失敗。
     */
    override fun retryPendingTodo(clientMutationId: String): Boolean {
        val data = repository ?: return false
        if (clientMutationId in retries) return false
        if (!data.hasOnlineTodoAction(clientMutationId)) return false
        retries += clientMutationId
        boundScope.launch {
            try {
                data.retryOnlineTodoNow(clientMutationId)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                notice("現在連不上，等一下再送一次")
            } finally {
                retries.remove(clientMutationId)
                rebuild()
            }
        }
        return true
    }

    // ------------------------------------------------------------ 單件待辦：改期限

    override fun openDueEdit() {
        val current = due ?: return
        // 一張卡同一時間只讓一筆改動在路上：等待中或被拒絕時，只處理那一筆，不能另外開改期限。
        // 這一條只問資料層：畫面那份快照可能還停在等待中（剛讀懂的那一瞬間），
        // 拿它擋就會把使用者真的按下去的那一下吃掉（「已改好」卻按不下去）。
        if (repository?.hasUnsyncedTodoMutation(current.todoId) == true) return
        // 票 #87：完成／稍後／移除正在連網送出（含等重試）時，這一張卡只處理那一筆。
        if (repository?.hasPendingOnlineTodo(current.todoId) == true) return
        if (
            current.state == TodoState.TODO_STATE_DONE ||
            current.state == TodoState.TODO_STATE_DISMISSED ||
            current.state == TodoState.TODO_STATE_SNOOZED
        ) return
        dueEdit = DueEditView(text = "", phase = DueEditPhase.Editing)
        dueDoneRevision = null
        dueEditDerived = true
        rebuild()
    }

    override fun closeDueEdit() {
        val edit = dueEdit ?: return
        val todoId = due?.todoId ?: return
        val state = runCatching { repository?.dueReplyState(todoId) }.getOrNull()
        // 送出中的回覆不能默默收掉：它會自己讀懂，或變成被拒絕讓使用者決定。
        if (state is DueReplyState.Waiting || (edit.phase == DueEditPhase.Waiting && state is DueReplyState.Rejected)) return
        if (state is DueReplyState.Rejected) {
            // 等於放棄這次修改：回到原本期限，原本那天的提醒照樣響（不看畫面相位，離線也一樣）。
            repository?.discardRejected(state.clientMutationId)
        }
        dueEdit = null
        dueDoneRevision = null
        dueEditDerived = true
        rebuild()
    }

    override fun setDueText(text: String) {
        val edit = dueEdit ?: return
        if (edit.phase == DueEditPhase.Waiting || edit.phase == DueEditPhase.Done) return
        // 版本衝突只能重送原本那句：拒絕那一筆還在佇列上時不可改字（不看畫面相位，離線也一樣）。
        val todoId = due?.todoId ?: return
        val state = runCatching { repository?.dueReplyState(todoId) }.getOrNull()
        if (state is DueReplyState.Rejected && state.rejection == MutationRejection.VERSION_CONFLICT) return
        dueEdit = edit.copy(text = text, phase = if (edit.phase == DueEditPhase.Offline) DueEditPhase.Editing else edit.phase)
        rebuild()
    }

    override fun submitDue() {
        val current = due ?: return
        val edit = dueEdit ?: return
        val text = edit.text.trim()
        if (text.isEmpty()) return
        if (edit.phase == DueEditPhase.Waiting || edit.phase == DueEditPhase.Done) return
        val data = repository ?: return
        // 回覆只有資料層那一份答案：等復原、送出中就是等待，被拒就是被拒（原文一起帶回來）。
        val state = runCatching { data.dueReplyState(current.todoId) }.getOrNull() ?: DueReplyState.None
        val retrying = (state as? DueReplyState.Rejected)?.clientMutationId?.let { it in retries } == true
        val inFlightText = when {
            state is DueReplyState.Waiting -> state.text
            state is DueReplyState.Rejected && retrying -> state.text
            else -> null
        }
        if (inFlightText != null) {
            dueEdit = edit.copy(text = inFlightText, phase = DueEditPhase.Waiting)
            rebuild()
            return
        }
        if (!sync.online) {
            // 連網送出：沒網路不排待送，字留著；送出鈕由 due.actions.reply 變灰，連上網再按。
            dueEdit = if (state is DueReplyState.Rejected) rejectedView(state) else edit.copy(text = text, phase = DueEditPhase.Offline)
            rebuild()
            return
        }
        if (state is DueReplyState.Rejected) {
            // 同一句：送出鍵就是重試那一筆（斷線用同一個 id；看不懂／衝突由資料層換新 id 與 base）。
            // 改過字（只有看不懂等非衝突的拒絕能改字）：用新的字取代被拒的那一筆。
            if (state.text == text) {
                dueEdit = DueEditView(text = state.text, phase = DueEditPhase.Waiting)
                if (data.hasOnlineTodoAction(state.clientMutationId)) {
                    retryPendingTodo(state.clientMutationId)
                } else {
                    // 升級前留在佇列的舊回覆：照舊走佇列那一條重試。
                    retryRejected(state.clientMutationId)
                }
                rebuild()
                return
            }
        }
        // 第一次送出，或看不懂／額度／其他拒絕後改字再送：新的那一筆取代舊的拒絕。
        val id = todo(current.todoId, com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = text)
        if (id == null) {
            rebuild()
            return
        }
        dueEdit = DueEditView(text = text, phase = DueEditPhase.Waiting)
        rebuild()
    }

    override fun todo(
        todoId: String,
        kind: com.toptomcruise.missy.v2.TodoActionKind,
        snoozeUntilMs: Long?,
        replyText: String,
        removalReason: com.toptomcruise.missy.v2.SuppressionReason?,
    ): String? {
        // 票 #87／#108：加入、完成、稍後、移除、改期限回覆都只走資料層那一個答案
        // （連網、佇列舊列、是否已到目標狀態、停住的那一筆）。畫面不再自己拼一套。
        val onDue = due?.todoId == todoId
        // 單件頁的改期限被拒絕時先讓使用者處理那一筆；回覆本身要能改字再送，不在這裡擋。
        if (onDue && kind != com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REPLY &&
            dueEdit?.phase == DueEditPhase.Rejected
        ) return null
        val data = repository ?: return null
        // 動作一收下，清單就可能拿掉這一件：提示要寫的名字先記下（票 #365）。
        val title = todoNoticeTitle(todoId)
        val id = data.todoActionOnline(todoId, kind, snoozeUntilMs, replyText, removalReason)
        if (id != null) {
            when (kind) {
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                    if (onDue) snoozedOnDuePage = todoId
                    noticeWithUndo(
                        snoozeUntilMs?.let { "已移到稍後${NO_BREAK_SPACE}·${NO_BREAK_SPACE}${T1Format.date(it)} ${T1Format.clock(it)} 再出現" }
                            ?: "已移到稍後",
                        id,
                    )
                }
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_REMOVE ->
                    noticeWithUndo("已移除這張待辦卡", id, reasons = TODO_REMOVAL_REASON_LABELS)
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_ADD -> noticeWithUndo("已加入待辦", id)
                com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_COMPLETE -> noticeWithUndo("已完成「$title」", id)
                else -> Unit
            }
        }
        return id
    }

    /** 提示裡寫的待辦內容；太長截斷（單件頁、草稿頁、案子頁同一份）。 */
    private fun todoNoticeTitle(todoId: String): String {
        val text = due?.takeIf { it.todoId == todoId }?.text
            ?: draft?.todos?.firstOrNull { it.todoId == todoId }?.text
            ?: _ui.value.dealPage?.todos?.firstOrNull { it.todoId == todoId }?.text
            ?: _ui.value.home.dueTodos.firstOrNull { it.todoId == todoId }?.text
            ?: _ui.value.home.brief.firstOrNull { it.card.todo?.todoId == todoId }?.card?.nextStep
            ?: return "這件待辦"
        if (text.codePointCount(0, text.length) <= NOTICE_TODO_CHARS) return text
        return text.substring(0, text.offsetByCodePoints(0, NOTICE_TODO_CHARS)) + "…"
    }

    override fun recordTodoRemovalReason(
        clientMutationId: String,
        reason: com.toptomcruise.missy.v2.SuppressionReason,
    ): Boolean {
        val data = repository ?: return false
        if (!data.setTodoRemovalReason(clientMutationId, reason) && data.deals?.brief?.setRemovalReason(clientMutationId, reason) != true && data.deals?.opportunities?.setRemovalReason(clientMutationId, reason) != true) return false
        val notice = _ui.value.notice
        if (notice?.undo?.clientMutationId == clientMutationId) {
            val label = removalReasonLabel(reason)
            if (label.isNotEmpty()) {
                _ui.value = _ui.value.copy(
                    notice = notice.copy(message = "已記下原因：$label", reasons = emptyList()),
                )
            }
        }
        return true
    }

    override fun editTodoText(todoId: String, text: String, baseRevision: Long): String? {
        val data = repository ?: return null
        val id = data.todoActionOnline(
            todoId,
            com.toptomcruise.missy.v2.TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT,
            text = text,
            baseRevision = baseRevision,
        )
        if (id != null) noticeWithUndo("已改好這件待辦", id)
        return id
    }

    override fun todoDraft(todoId: String, editing: TodoEditDraft): TodoEditDraft {
        val data = repository ?: return editing
        val (revision, original) = data.rebaseTodoEdit(todoId, editing.baseRevision, editing.originalText)
        return editing.copy(baseRevision = revision, originalText = original)
    }

    override fun todoDraft(todoId: String): TodoEditDraft? {
        val data = repository ?: return null
        val text = data.todoDraftText(todoId) ?: return null
        return TodoEditDraft(
            text = text,
            baseRevision = data.todoDraftBaseRevision(todoId) ?: 0L,
            originalText = data.todoDraftOriginalText(todoId) ?: text,
        )
    }

    override fun setTodoDraft(todoId: String, draft: TodoEditDraft?) {
        val data = repository ?: return
        if (draft == null) {
            data.setTodoDraftText(todoId, "", 0L, "")
        } else {
            data.setTodoDraftText(todoId, draft.text, draft.baseRevision, draft.originalText)
        }
    }

    /**
     * 票 #110：改字與附件都是連網送出。按下立刻變、4 秒可在快訊上復原；
     * 收下來才算數，本機留著的打字稿到這時才收掉（沒收下就留著，斷網或 App 被殺都還在）。
     */
    override fun editLetter(
        letterId: String,
        field: LetterField,
        text: String,
        recipients: List<Recipient>,
        paragraphIndex: Int,
        whenFree: Boolean,
    ): String? {
        val data = repository ?: return null
        val kind = when (field) {
            LetterField.LETTER_FIELD_TO -> LetterActionKind.TO
            LetterField.LETTER_FIELD_CC -> LetterActionKind.CC
            LetterField.LETTER_FIELD_BCC -> LetterActionKind.BCC
            LetterField.LETTER_FIELD_SUBJECT -> LetterActionKind.SUBJECT
            else -> LetterActionKind.BODY
        }
        val id = data.letterActionOnline(letterId, kind, text, recipients, paragraphIndex)
        if (id == null) {
            // 上一筆還沒送完：排在它後面。沒有可復原的那一筆，回空字串代表收下了。
            if (whenFree && data.queueLetterEdit(letterId, kind, text, recipients)) return ""
            // 沒網路：打的字留在本機稿裡，不跳提示、不假裝存好了。
            return null
        }
        // 打的字先留著：雲端回執成功或使用者明確放棄時，資料層才清掉屬於這一筆的版本。
        noticeWithUndo(letterChangedNotice(field), id)
        return id
    }

    override fun addAttachment(letterId: String, attachmentId: String, fileName: String, sizeBytes: Long): String? {
        val id = repository?.letterActionOnline(
            letterId = letterId,
            kind = LetterActionKind.ATTACHMENT_ADD,
            attachmentId = attachmentId,
            fileName = fileName,
            sizeBytes = sizeBytes,
        )
        if (id != null) noticeWithUndo("已加上附件 $fileName", id)
        return id
    }

    override fun removeAttachment(letterId: String, attachmentId: String): String? {
        val id = repository?.letterActionOnline(
            letterId = letterId,
            kind = LetterActionKind.ATTACHMENT_REMOVE,
            attachmentId = attachmentId,
        )
        if (id != null) noticeWithUndo("已移除這個附件", id)
        return id
    }

    override fun letterDraft(letterId: String, field: LetterField): String? =
        repository?.takeUnless { it.letterDraftUndone(letterId, field) }?.letterDraftText(letterId, field)

    override fun letterDraftUndone(letterId: String, field: LetterField): Boolean =
        repository?.letterDraftUndone(letterId, field) == true

    override fun setLetterDraft(letterId: String, field: LetterField, text: String) {
        repository?.setLetterDraftText(letterId, field, text)
    }

    override fun discardLetterDraft(letterId: String, field: LetterField) {
        repository?.discardLetterDraftText(letterId, field)
    }

    private fun letterChangedNotice(field: LetterField): String = when (field) {
        LetterField.LETTER_FIELD_SUBJECT -> "已改好信件主旨"
        LetterField.LETTER_FIELD_BODY -> "已改好信件內文"
        LetterField.LETTER_FIELD_TO -> "已改好收件人"
        LetterField.LETTER_FIELD_CC -> "已改好副本"
        LetterField.LETTER_FIELD_BCC -> "已改好密件副本"
        else -> "已改好這封信"
    }

    override fun rewrite(letterId: String, field: LetterField, paragraphIndex: Int, ask: String): String? {
        // 一開始就拿定這一組：換帳號後恢復執行也不再用新帳號的 repository 送舊帳號的信。
        val data = repository ?: return null
        val draftId = _ui.value.draft?.draftId
        // 按下就算在路上：按鈕立刻鎖住，同一封信不會送第二筆。
        if (!data.rewrites.begin(letterId, ask)) return null
        // 失敗只在還停在同一個帳號、同一份草稿時說。
        fun failed(message: String) {
            if (repository === data && _ui.value.draft?.draftId == draftId) notice(message)
        }
        boundScope.launch {
            delay(300)
            runCatching { data.rewrite(letterId, field, paragraphIndex, ask) }
                .onSuccess { if (it == null) failed("Missy 這次沒有改出來") }
                .onFailure { failed("改寫沒有成功，原文沒有動") }
        }.invokeOnCompletion { data.rewrites.end(letterId) }
        return null
    }

    override fun decideSuggestion(suggestionId: String, accept: Boolean): String? {
        // 票 #109：採用與保留原文都走連網送出；沒網路或這封信還有決定在路上時回 null。
        return repository?.suggestionDecisionOnline(
            suggestionId,
            if (accept) com.toptomcruise.missy.v2.SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT
            else com.toptomcruise.missy.v2.SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL,
        )
    }

    override fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) {
        repository?.editTranscriptLine(recordingId, ordinal, text)
    }

    override fun renameSpeaker(recordingId: String, speakerLabel: String, displayName: String) {
        repository?.renameSpeaker(recordingId, speakerLabel, displayName)
    }

    override fun rememberTerm(original: String, replacement: String): (() -> Unit)? {
        val undo = repository?.rememberTerm(original, replacement)
        if (undo == null) notice("記住的詞已滿，這次只改字")
        return undo
    }

    override fun forgetTerm(original: String) {
        repository?.forgetTerm(original)
    }

    override fun source(ref: SourceTargetView): SourceView? {
        val local = localSourceRef {
            deviceId = ref.deviceId
            recordingId = ref.recordingId
            startMs = ref.startMs
            endMs = ref.endMs
            localDigest = ref.digest
            excerpt = ref.excerpt
        }
        return sourcePanel(local, ref)
    }

    private fun sourcePanel(local: LocalSourceRef, ref: SourceTargetView): SourceView {
        val panel = repository?.sourcePanel(local)
            ?: return SourceView(
                availability = SourceAvailability.SOURCE_AVAILABILITY_UNSPECIFIED,
                timecode = T1Format.timecode(local.startMs),
                text = ref.excerpt,
                excerpt = ref.excerpt,
                title = "",
                dateLabel = null,
                audioUntilLabel = null,
                transcriptUntilLabel = null,
            )
        val draftView = draft?.let { toDraft(it) }
        val line = transcript?.takeIf { it.recordingId == local.recordingId }
            ?.lines
            ?.firstOrNull { local.startMs >= it.startMs && local.startMs < it.endMs }
        val clipStart = (local.startMs - panel.segmentStartMs).coerceAtLeast(0)
        val clipEnd = (local.endMs - panel.segmentStartMs).coerceAtLeast(clipStart)
        return SourceView(
            availability = panel.availability,
            timecode = T1Format.timecode(local.startMs),
            text = panel.excerpt.ifEmpty { ref.excerpt },
            excerpt = panel.excerpt.ifEmpty { ref.excerpt },
            title = draftView?.title.orEmpty(),
            dateLabel = draftView?.dateLabel,
            audioUntilLabel = panel.expiresAtMs?.takeIf { panel.availability == SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO }?.let { T1Format.date(it) },
            transcriptUntilLabel = draftView?.transcriptUntilLabel,
            audioPath = panel.audioPath,
            speakerName = line?.speakerName?.takeIf { it.isNotBlank() },
            audioStartMs = clipStart,
            audioEndMs = clipEnd,
            recordingId = local.recordingId,
        )
    }

    override fun undo(clientMutationId: String) { if (clientMutationId.startsWith(COMPANY_INFO_UNDO_PREFIX)) return clearUndoNotice(clientMutationId).also { companyLibrary.restore(clientMutationId.removePrefix(COMPANY_INFO_UNDO_PREFIX)) }
        if (clientMutationId.startsWith(TERM_UNDO_PREFIX)) {
            clearUndoNotice(clientMutationId)
            val ok = repository?.termLearning?.undo(clientMutationId.removePrefix(TERM_UNDO_PREFIX)) == true
            notice(if (ok) "已復原" else "沒有復原：後面已經改過")
            return
        }
        if (clientMutationId.startsWith(SKIP_RULE_UNDO_PREFIX)) {
            val ok = repository?.undoSkipRule(clientMutationId) == true
            if (_ui.value.notice?.undo?.clientMutationId == clientMutationId) {
                noticeJob?.cancel(); _ui.value = _ui.value.copy(notice = null)
            }
            notice(if (ok) "已復原" else "沒有復原：可能超過 4${NO_BREAK_SPACE}秒，或後面已經改過")
            return
        }
        if (clientMutationId.startsWith(DRAFT_DELETE_UNDO_PREFIX)) {
            val restored = repository?.restoreDraftDeletion(clientMutationId) == true
            if (_ui.value.notice?.undo?.clientMutationId == clientMutationId) {
                noticeJob?.cancel(); _ui.value = _ui.value.copy(notice = null)
            }
            if (restored) notice("已復原草稿") else notice("沒有復原：可能超過 4${NO_BREAK_SPACE}秒，或後面已經改過")
            return
        }
        if (isRecordingDeletionUndo(clientMutationId)) {
            val ok = restoreRecordingDeletion(repository, clientMutationId)
            clearUndoNotice(clientMutationId)
            notice(if (ok) "已復原這筆錄音" else "沒有復原：可能超過 4${NO_BREAK_SPACE}秒，或後面已經改過")
            return
        }
        if (clientMutationId.startsWith(DRAFT_SNOOZE_UNDO_PREFIX)) {
            repository?.restoreDraft(clientMutationId.removePrefix(DRAFT_SNOOZE_UNDO_PREFIX))
            if (_ui.value.notice?.undo?.clientMutationId == clientMutationId) {
                noticeJob?.cancel()
                _ui.value = _ui.value.copy(notice = null)
            }
            return
        }
        if (clientMutationId.startsWith(DEAL_PROGRESS_UNDO_PREFIX)) {
            clearNotice()
            dealProgressEdits.undo(clientMutationId)
            return
        }
        if (clientMutationId.startsWith(DEAL_CLOSE_UNDO_PREFIX)) {
            clearNotice()
            dealCloses.undo(clientMutationId)
            return
        }
        if (contactEditor.undoDelete(clientMutationId)) return
        val statusUndo = repository?.undoStatusUpdateApply(clientMutationId)
        if (statusUndo != null) {
            if (_ui.value.notice?.undo?.clientMutationId == clientMutationId) {
                noticeJob?.cancel()
                _ui.value = _ui.value.copy(notice = null)
            }
            statusPager = StatusPagerState(statusUndo.dealId, statusUndo.suggestionId, 1)
            notice("已復原")
            rebuild()
            return
        }
        val undone = repository?.undo(clientMutationId) == true ||
            repository?.undoFactAction(clientMutationId) == true
        if (!undone) {
            notice("沒有復原：可能超過 4${NO_BREAK_SPACE}秒，或後面已經改過")
            return
        }
        if (_ui.value.notice?.undo?.clientMutationId == clientMutationId) {
            noticeJob?.cancel()
            _ui.value = _ui.value.copy(notice = null)
        }
    }

    override fun refreshDraft(draftId: String) {
        val data = repository ?: return
        boundScope.launch { runCatching { data.refreshDraft(draftId) } }
    }

    override fun copyToClipboard(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("Missy", text))
    }

    override fun playAudio(path: String?, timecode: String, startMs: Long, endMs: Long) {
        stopPlayback()
        val start = startMs.coerceAtLeast(0)
        val duration = (endMs - start).coerceAtLeast(1)
        if (path == null) {
            _ui.value = _ui.value.copy(
                playback = PlaybackView(timecode, playing = false, positionMs = 0, durationMs = duration, error = "這個段落的原音不在這支手機"),
            )
            return
        }
        val media = MediaPlayer()
        val prepared = runCatching {
            media.setDataSource(path)
            media.prepare()
            media.seekTo(start.toInt())
            media.start()
        }.isSuccess
        if (!prepared) {
            runCatching { media.release() }
            _ui.value = _ui.value.copy(
                playback = PlaybackView(timecode, playing = false, positionMs = 0, durationMs = duration, error = "這段原音暫時打不開"),
            )
            return
        }
        player = media
        _ui.value = _ui.value.copy(playback = PlaybackView(timecode, playing = true, positionMs = 0, durationMs = duration))
        playbackJob = scope.launch {
            while (true) {
                delay(100)
                val current = player ?: break
                val position = (current.currentPosition - start).coerceIn(0, duration)
                val playing = runCatching { current.isPlaying }.getOrDefault(false)
                _ui.value = _ui.value.copy(
                    playback = PlaybackView(timecode, playing = playing && position < duration, positionMs = position, durationMs = duration),
                )
                if (!playing || position >= duration) {
                    if (position >= duration) runCatching { current.pause() }
                    _ui.value = _ui.value.copy(
                        playback = PlaybackView(timecode, playing = false, positionMs = position.coerceAtMost(duration), durationMs = duration),
                    )
                    break
                }
            }
        }
    }

    override fun stopAudio() {
        stopPlayback()
    }

    private fun stopPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        player?.release()
        player = null
        _ui.value = _ui.value.copy(playback = null)
    }

    override fun notice(message: String) {
        noticeJob?.cancel()
        _ui.value = _ui.value.copy(notice = NoticeView(message))
        noticeJob = scope.launch {
            delay(MissySnackbarTiming.durationMillis(undoable = false))
            if (_ui.value.notice?.undo == null) _ui.value = _ui.value.copy(notice = null)
        }
    }

    override fun unsupported(message: String) = notice(message)

    override fun clearNotice() {
        noticeJob?.cancel()
        _ui.value = _ui.value.copy(notice = null)
    }

    private fun noticeWithUndo(message: String, clientMutationId: String, reasons: List<String> = emptyList()) {
        noticeJob?.cancel()
        _ui.value = _ui.value.copy(notice = NoticeView(message, UndoView(clientMutationId, message), reasons))
        noticeJob = scope.launch {
            delay(MissySnackbarTiming.durationMillis(undoable = true))
            _ui.value = _ui.value.copy(notice = null)
        }
    }

    /** App 從前景退到背景（票 #364，重建畫面不算）：復原窗裡的動作現在送，那幾筆的「復原」一起收掉。 */
    fun leaveApp() {
        val sent = repository?.leaveApp() ?: return
        _ui.value.notice?.undo?.clientMutationId?.takeIf { it in sent }?.let(::clearUndoNotice)
    }

    // ------------------------------------------------------------ 票 #230 聯絡人（T1Presenter 只接線）

    private fun clearUndoNotice(clientMutationId: String) {
        if (_ui.value.notice?.undo?.clientMutationId == clientMutationId) {
            noticeJob?.cancel()
            _ui.value = _ui.value.copy(notice = null)
        }
    }

    override fun openAddContact(brandId: String) {
        repository?.let(::refreshBrandsInBackground)
        contactEditor.openAdd(brandId)
    }

    override fun openEditContact(contactId: String) {
        repository?.let(::refreshBrandsInBackground)
        contactEditor.openEdit(contactId)
    }

    override fun changeContactField(field: ContactField, value: String) = contactEditor.changeField(field, value)

    override fun toggleContactMore() = contactEditor.toggleMore()

    override fun toggleContactBrand(brandId: String) = contactEditor.toggleBrand(brandId)

    override fun stageContactNewBrand(rawName: String) = contactEditor.stageNewBrand(rawName)

    override fun requestContactEditorBack() = contactEditor.back()

    override fun dismissContactLeave() = contactEditor.dismissLeave()

    override fun discardContactLeave() = contactEditor.discardLeave()

    override fun saveContact() = contactEditor.save()

    override fun deleteContact() = contactEditor.delete()

    override fun showExistingContact() = contactEditor.showExisting()

    override fun dismissExistingContact() = contactEditor.dismissExisting()

    override fun openContactCardScan() = contactEditor.openScanSource()

    override fun dismissContactCardScanSource() = contactEditor.dismissScanSource()

    override fun requestContactCardCamera() {
        val phase = _ui.value.contactEditor?.scan?.phase
        if (phase == CardScanPhase.SOURCE || phase == CardScanPhase.PERMISSION_DENIED) requestCardCamera()
    }

    override fun requestContactCardPhoto() {
        val phase = _ui.value.contactEditor?.scan?.phase
        if (phase == CardScanPhase.SOURCE || phase == CardScanPhase.PERMISSION_DENIED || phase == CardScanPhase.UNREADABLE) {
            requestCardPhotoPicker()
        }
    }

    override fun openContactCardCameraSettings() = openCardCameraSettings()

    override fun useManualContactInput() = contactEditor.useManualInput()

    override fun retryContactCardRecognition() = contactEditor.retryRecognition()

    fun finishCardCameraPermission(granted: Boolean) {
        if (granted) requestCardCamera() else contactEditor.showCameraPermissionDenied()
    }

    fun finishCardCameraCapture(success: Boolean, photoPath: String?) =
        contactEditor.finishCameraCapture(success, photoPath)

    fun finishCardPhotoPick(uri: Uri?) = contactEditor.finishPhotoPick(uri)

    fun resumeCardCameraAfterSettings() {
        if (_ui.value.contactEditor?.scan?.phase == CardScanPhase.PERMISSION_DENIED) requestCardCamera()
    }

    /** 信稿收件人選單與存回：草稿未確認品牌時回 null，只留直接打字。 */
    private fun buildMailContacts(draftView: DraftView?): MailContactsView? {
        val deal = draftView?.deal ?: return null
        if (deal.status != DealAssignmentStateUi.CONFIRMED || deal.brandId.isBlank()) return null
        val letter = draftView.letters.firstOrNull { it.channel == LetterChannel.LETTER_CHANNEL_EMAIL } ?: return null
        val store = contactStore ?: repository ?: return null
        val brandId = deal.brandId
        val brandName = deal.brandDisplayName.ifBlank {
            repository?.knownBrands()?.firstOrNull { it.id == brandId }?.name.orEmpty()
        }
        val raw = runCatching { store.contactsForBrand(brandId) }.getOrDefault(emptyList())
            .filterNot { repository?.contactCloud?.deletes?.hides(it.id) == true }
        val pending = mailPendingEmail?.takeIf { it.draftId == draftView.draftId && it.letterId == letter.id }
        val pendingContact = pending?.contactId?.let { id -> raw.firstOrNull { it.id == id } }
        val errorText = pending?.text?.takeIf { it.isNotBlank() && !ContactRules.emailValid(it.trim()) }?.let { "Email 格式不對" }
        val rows = buildList {
            letter.to.forEachIndexed { index, recipient ->
                val editing = pending?.rowIndex == index
                val selectedName = if (editing) pendingContact?.name ?: pending?.contactName else null
                add(
                    MailRecipientRowView(
                        index = index,
                        name = selectedName?.takeIf { it.isNotBlank() } ?: recipient.name,
                        email = recipient.email,
                        editingEmail = editing,
                        emailDraft = if (editing) pending?.text.orEmpty() else "",
                        emailError = if (editing) errorText else null,
                        updateFailed = if (editing && mailFailedLetterId == letter.id) mailFailedMessage else null,
                        saving = editing && mailContactSaving,
                        cloudNotice = if (editing) pending?.cloudNotice else null,
                        pendingContactName = selectedName,
                    ),
                )
            }
            if (pending != null && pending.rowIndex >= letter.to.size) {
                // 一般「加收件人」選到沒有 Email 的聯絡人：先在尾端顯示這一列待補，按存回才寫進信稿。
                val name = pendingContact?.name ?: pending.contactName.orEmpty()
                add(
                    MailRecipientRowView(
                        index = pending.rowIndex,
                        name = name,
                        email = "",
                        editingEmail = true,
                        emailDraft = pending.text,
                        emailError = errorText,
                        updateFailed = if (mailFailedLetterId == letter.id) mailFailedMessage else null,
                        saving = mailContactSaving,
                        cloudNotice = pending.cloudNotice,
                        pendingContactName = name.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }
        val selectedIds = buildSet {
            raw.forEach { contact ->
                val email = ContactMatcher.normalizeEmail(contact.email) ?: return@forEach
                if (letter.to.any { ContactMatcher.normalizeEmail(it.email) == email }) add(contact.id)
            }
            pending?.contactId?.let { add(it) }
        }
        val pendingRow = rows.firstOrNull { it.editingEmail }
        return MailContactsView(
            letterId = letter.id,
            brandId = brandId,
            brandName = brandName,
            contacts = contactEditor.cardsForBrand(brandId, brandName),
            recipients = rows,
            pickerOpen = mailPickerOpen && mailPickerLetterId == letter.id,
            pickerRowIndex = if (mailPickerOpen && mailPickerLetterId == letter.id) mailPickerRowIndex else null,
            recipientContactId = pending?.contactId,
            recipientNoEmail = rows.any { it.noEmail },
            emailDraft = pending?.text.orEmpty(),
            updateFailed = if (mailFailedLetterId == letter.id) mailFailedMessage else null,
            pendingRecipientName = pendingRow?.pendingContactName ?: pendingRow?.name?.takeIf { pendingRow.editingEmail && pendingRow.noEmail },
            emailError = errorText,
            selectedContactIds = selectedIds,
            changedNotice = if (mailChangedLetterId == letter.id) mailChangedMessage else null,
        )
    }

    private fun clearMailTransient() {
        mailPickerOpen = false
        mailPickerLetterId = null
        mailPickerRowIndex = null
        mailPendingEmail = null
        mailFailedMessage = null
        mailFailedLetterId = null
        mailChangedMessage = null
        mailChangedLetterId = null
    }

    private fun currentLetter(draftView: DraftView, letterId: String): LetterView? =
        draftView.letters.firstOrNull { it.id == letterId && it.channel == LetterChannel.LETTER_CHANNEL_EMAIL }

    override fun openMailRecipientPicker(letterId: String) {
        val mail = buildMailContacts(_ui.value.draft) ?: return
        if (mail.letterId != letterId) return
        mailChangedMessage = null
        mailChangedLetterId = null
        mailPickerOpen = true
        mailPickerLetterId = letterId
        mailPickerRowIndex = null
        rebuild()
    }

    override fun openMailRowRecipientPicker(letterId: String, rowIndex: Int) {
        val draftView = _ui.value.draft ?: return
        val letter = currentLetter(draftView, letterId) ?: return
        val mail = buildMailContacts(draftView) ?: return
        if (mail.letterId != letterId) return
        val row = mail.recipients.firstOrNull { it.index == rowIndex } ?: return
        if (!row.noEmail) return
        val existing = mailPendingEmail?.takeIf {
            it.draftId == draftView.draftId && it.letterId == letterId && it.rowIndex == rowIndex
        }
        if (rowIndex >= letter.to.size && existing == null) return
        mailChangedMessage = null
        mailChangedLetterId = null
        if (existing == null) {
            mailPendingEmail = PendingRowEmail(
                draftView.draftId,
                letterId,
                rowIndex,
                baseRecipients = letter.to,
            )
            mailFailedLetterId = null
            mailFailedMessage = null
        }
        mailPickerOpen = true
        mailPickerLetterId = letterId
        mailPickerRowIndex = rowIndex
        rebuild()
    }

    override fun dismissMailRecipientPicker() {
        val had = mailPickerOpen || mailPendingEmail != null || mailFailedLetterId != null
        clearMailTransient()
        if (had) rebuild()
    }

    override fun setContactMailEmail(letterId: String, text: String) {
        val draftView = _ui.value.draft ?: return
        val pending = mailPendingEmail?.takeIf { it.draftId == draftView.draftId && it.letterId == letterId } ?: return
        val nextSaved = pending.savedEmail?.takeIf { pending.text == text }
        mailPendingEmail = pending.copy(text = text, savedEmail = nextSaved)
        if (mailFailedLetterId == letterId) {
            mailFailedLetterId = null
            mailFailedMessage = null
        }
        rebuild()
    }

    override fun pickMailRecipient(letterId: String, contactId: String) {
        val repo = repository ?: return
        val draftView = _ui.value.draft ?: return
        val letter = currentLetter(draftView, letterId) ?: return
        val mail = buildMailContacts(draftView) ?: return
        if (mail.letterId != letterId) return
        val store = contactStore ?: repository
        val contact = runCatching { store?.contact(contactId) }.getOrNull() ?: return
        val pickerRow = mailPickerRowIndex
        val previousPending = mailPendingEmail?.takeIf { it.draftId == draftView.draftId && it.letterId == letterId }
        mailPickerOpen = false
        mailPickerLetterId = null
        mailPickerRowIndex = null
        mailPendingEmail = null
        mailFailedLetterId = null
        mailFailedMessage = null
        mailChangedMessage = null
        mailChangedLetterId = null
        val existing = _ui.value.draft?.let { currentLetter(it, letterId)?.to } ?: letter.to
        if (pickerRow != null) {
            // 從缺 Email 的那一列進來：用選到的聯絡人補這一列（包含尾端待補列）。
            if (contact.email.orEmpty().isBlank()) {
                mailPendingEmail = PendingRowEmail(
                    draftView.draftId,
                    letterId,
                    pickerRow,
                    baseRecipients = previousPending?.takeIf { it.rowIndex == pickerRow }?.baseRecipients ?: existing,
                    contactId = contact.id,
                    contactName = contact.name,
                    contactBase = contact.cloudBase(),
                )
                rebuild()
                return
            }
            val next = if (pickerRow < existing.size) {
                fillMailRecipientRow(existing, pickerRow, contact.name, contact.email.orEmpty())
            } else {
                addMailRecipient(existing, contact.name, contact.email.orEmpty())
            }
            if (next == existing) {
                if (previousPending != null && previousPending.rowIndex == pickerRow) mailPendingEmail = previousPending
                rebuild()
                return
            }
            val id = repo.letterActionOnline(letterId, LetterActionKind.TO, recipients = next)
            if (id == null) {
                mailFailedLetterId = letterId
                mailFailedMessage = "信稿沒有更新，再試一次。"
                notice("信稿沒有更新，再試一次。")
                rebuild()
                return
            }
            noticeWithUndo("已改好收件人", id)
            rebuild()
            return
        }
        // 一般「加收件人」：加在名單尾端，不取代任何一列（同名空白列也不動）。
        if (contact.email.orEmpty().isBlank()) {
            mailPendingEmail = PendingRowEmail(
                draftView.draftId,
                letterId,
                existing.size,
                baseRecipients = existing,
                contactId = contact.id,
                contactName = contact.name,
                contactBase = contact.cloudBase(),
            )
            rebuild()
            return
        }
        val next = addMailRecipient(existing, contact.name, contact.email.orEmpty())
        if (next == existing) {
            rebuild()
            return
        }
        val id = repo.letterActionOnline(letterId, LetterActionKind.TO, recipients = next)
        if (id == null) {
            mailFailedLetterId = letterId
            mailFailedMessage = "信稿沒有更新，再試一次。"
            notice("信稿沒有更新，再試一次。")
            rebuild()
            return
        }
        noticeWithUndo("已改好收件人", id)
        rebuild()
    }

    override fun storeBackContactEmail(letterId: String) {
        val repo = repository ?: return
        val draftView = _ui.value.draft ?: return
        val letter = currentLetter(draftView, letterId) ?: return
        val pending = mailPendingEmail?.takeIf { it.draftId == draftView.draftId && it.letterId == letterId } ?: return
        val existing = _ui.value.draft?.let { currentLetter(it, letterId)?.to } ?: letter.to
        if (existing != pending.baseRecipients) {
            // 名單在待補期間被外部改了：丟掉待補與剛打的字，什麼都不寫，只顯示最新名單與提示。
            mailPendingEmail = null
            mailFailedLetterId = null
            mailFailedMessage = null
            mailChangedLetterId = letterId
            mailChangedMessage = "收件人有變動，請再選一次"
            rebuild()
            return
        }
        val email = pending.text.trim()
        if (!ContactRules.emailValid(email)) {
            rebuild()
            return
        }
        val store = contactStore ?: repository ?: return
        val isVirtualTail = pending.rowIndex >= existing.size
        var savedEmail = pending.savedEmail
        var sendName = pending.contactName
        val contactId = pending.contactId
        if (contactId != null) {
            if (savedEmail == null) {
                val contact = runCatching { store.contact(contactId) }.getOrNull()
                if (contact == null) {
                    mailFailedLetterId = letterId
                    mailFailedMessage = "沒有存好聯絡人"
                    rebuild()
                    return
                }
                val draft = ContactDraft(
                    name = contact.name,
                    brandIds = contact.brandIds,
                    phone = contact.phone,
                    companyPhone = contact.companyPhone,
                    phoneExtension = contact.phoneExtension,
                    lineName = contact.lineName,
                    email = email,
                    company = contact.company,
                    title = contact.title,
                    taxId = contact.taxId,
                    origin = contact.origin,
                )
                if (contact.savesThroughCloud()) {
                    storeContactEmailOnline(repo, pending.copy(text = email), draft, store::updateContact)
                    return
                }
                val update = runCatching { store.updateContact(contactId, draft) }.getOrNull()
                if (update !is ContactWriteResult.Saved) {
                    mailFailedLetterId = letterId
                    mailFailedMessage = "沒有存好聯絡人"
                    rebuild()
                    return
                }
                savedEmail = update.contact.email.orEmpty()
                sendName = update.contact.name
                mailPendingEmail = pending.copy(text = email, savedEmail = savedEmail, contactName = sendName)
            }
            val toSend = savedEmail ?: email
            val nameToSend = sendName.orEmpty()
            val recipients = if (!isVirtualTail) {
                fillMailRecipientRow(existing, pending.rowIndex, nameToSend, toSend)
            } else {
                addMailRecipient(existing, nameToSend, toSend)
            }
            if (recipients == existing) {
                // 名單已有同一個 Email（不分大小寫）：不再加、不動其他人，也不再送一次信稿。
                mailPendingEmail = null
                mailFailedLetterId = null
                mailFailedMessage = null
                rebuild()
                return
            }
            val id = repo.letterActionOnline(letterId, LetterActionKind.TO, recipients = recipients)
            if (id == null) {
                mailFailedLetterId = letterId
                mailFailedMessage = "聯絡人已存好，信稿沒有更新，可以再試一次"
                rebuild()
                return
            }
            mailPendingEmail = null
            mailFailedLetterId = null
            mailFailedMessage = null
            noticeWithUndo("已存回 $nameToSend，並更新信稿收件人", id)
            rebuild()
            return
        }
        // 只點開某一列補 Email、尚未從面板選聯絡人：只補這一列，不猜是哪位聯絡人。
        val rowName = if (!isVirtualTail) existing.getOrNull(pending.rowIndex)?.name.orEmpty() else pending.contactName.orEmpty()
        val recipients = if (!isVirtualTail) {
            fillMailRecipientRow(existing, pending.rowIndex, rowName, email)
        } else {
            addMailRecipient(existing, rowName, email)
        }
        if (recipients == existing) {
            mailPendingEmail = null
            mailFailedLetterId = null
            mailFailedMessage = null
            rebuild()
            return
        }
        val id = repo.letterActionOnline(letterId, LetterActionKind.TO, recipients = recipients)
        if (id == null) {
            mailFailedLetterId = letterId
            mailFailedMessage = "信稿沒有更新，再試一次。"
            rebuild()
            return
        }
        mailPendingEmail = null
        mailFailedLetterId = null
        mailFailedMessage = null
        noticeWithUndo("已更新收件人", id)
        rebuild()
    }

    /** 票 #292：會上雲的聯絡人等雲端回成功才寫手機，再接著走原本的信稿更新。 */
    private fun storeContactEmailOnline(
        data: MissyRepository,
        sending: PendingRowEmail,
        draft: ContactDraft,
        localWrite: (String, ContactDraft) -> ContactWriteResult,
    ) {
        val contactId = sending.contactId ?: return
        if (mailContactSaving) return
        mailContactSaving = true
        mailFailedLetterId = null
        mailFailedMessage = null
        rebuild()
        boundScope.launch {
            val result = try {
                runCatching { data.contactCloud.edits.save(contactId, sending.contactBase, draft, localWrite) }.getOrNull()
            } finally {
                // 換帳號收掉 scope 也要放開，下一次綁定才按得下去。
                mailContactSaving = false
            }
            if (repository !== data) return@launch
            // 等雲端時使用者可能已經換人或改了字：那就只留聯絡人的結果，不替他改信稿。
            val pending = mailPendingEmail?.takeIf {
                it.draftId == sending.draftId && it.letterId == sending.letterId && it.contactId == contactId && it.text.trim() == sending.text
            }
            if (pending == null) {
                rebuild()
                return@launch
            }
            val saved = (result as? ContactEditResult.Written)?.result as? ContactWriteResult.Saved
            if (saved != null) {
                mailPendingEmail = pending.copy(savedEmail = saved.contact.email.orEmpty(), contactName = saved.contact.name)
                storeBackContactEmail(sending.letterId)
            } else {
                if (result is ContactEditResult.Stale) {
                    mailPendingEmail = pending.copy(contactBase = result.cloud.cloudBase(), cloudNotice = cloudNoticeFor(data, result))
                }
                mailFailedLetterId = sending.letterId
                mailFailedMessage = contactEditFailure(result, "沒有存好聯絡人")
                rebuild()
            }
        }
    }

    // ------------------------------------------------------------ 映射

    private fun toRecording(ui: RecordingUi): RecordingView = RecordingView(
        recordingId = ui.recordingId,
        elapsedLabel = T1Format.timer(ui.elapsedMs),
        startedLabel = ui.startedAtMs.takeIf { it > 0 }?.let { T1Format.clock(it) + " 開始" }.orEmpty(),
        autoStopLabel = ui.autoStopAtMs.takeIf { it > 0 }?.let { T1Format.clock(it) + " 自動停止" }.orEmpty(),
        segmentsSaved = ui.segmentsSaved,
        levels = ui.levels,
        silencedLabel = ui.silencedSinceMs?.let {
            "麥克風可能被其他 App 用走了，已 ${T1Format.duration(System.currentTimeMillis() - it)} 沒收到聲音。"
        },
        error = ui.error,
    )

    private fun toProcessing(ui: ProcessingUi): ProcessingView {
        val failedSeg = ui.failedSegments.firstOrNull()
        val silent = ProcessingCoordinator.isSilentRecording(ui.phase, ui.detail, ui.draftId != null, ui.failedSegments.isNotEmpty())
        val headline: String
        val subline: String
        when {
            failedSeg != null -> {
                headline = "有一段轉不出來"
                subline = "點進來選重試或略過這段"
            }
            ui.phase == ProcessingCoordinator.PHASE_QUOTA -> {
                headline = "今天的整理次數用完了"
                subline = "逐字稿已存好在手機，明天 00:00 後會自動整理"
            }
            silent -> {
                headline = "這段錄音沒有聽到說話"
                subline = "麥克風有開著，但沒有收到能轉成文字的聲音。這場沒有摘要、信稿與待辦。"
            }
            ui.phase == ProcessingCoordinator.PHASE_FAILED -> {
                headline = "摘要還沒整理出來"
                subline = "逐字稿已存好在手機，可以再試一次"
            }
            ui.phase == ProcessingCoordinator.PHASE_READY -> {
                headline = "草稿好了"
                subline = "打開就能看這場的摘要、待辦與信稿"
            }
            ui.phase == ProcessingCoordinator.PHASE_DRAFTING -> {
                headline = if (ui.draftingSlow) "比平常久一點，還在整理" else "逐字稿好了，正在整理"
                subline = "可以先離開這頁，好了會通知你"
            }
            !sync.online -> {
                headline = "等網路中"
                subline = "錄好的聲音都安全存在手機，連上網路會自動接著轉"
            }
            ui.phase == ProcessingCoordinator.PHASE_JUDGING -> {
                headline = "正在判斷"
                subline = "可以先離開這頁，好了會通知你"
            }
            else -> {
                headline = "正在轉逐字稿"
                subline = "可以先離開這頁，好了會通知你"
            }
        }
        return ProcessingView(
            recordingId = ui.recordingId,
            phase = ui.phase,
            startedLabel = T1Format.started(ui.startedAtMs),
            headline = headline,
            subline = subline,
            segmentsTotal = ui.segmentsTotal,
            segmentsDone = ui.segmentsDone,
            segmentsSaved = ui.segmentsSaved,
            segmentStates = ui.segmentStates,
            failedSegments = ui.failedSegments,
            skippedSegments = ui.skippedSegments,
            missingRanges = ui.missingRanges.map { RangeView(it.startMs, it.endMs) },
            draftId = ui.draftId,
            quotaLabel = ui.quotaResetsAt,
            detail = ui.detail,
            durationLabel = ui.durationMs.takeIf { it > 0 }?.let { T1Format.duration(it) },
            transcriptUntilLabel = null,
            callLabel = toCallLabel(ui.callLabel),
            callDurationLabel = ui.durationMs.takeIf { it > 0 }?.let { if (silent) T1Format.duration(it) else T1Format.durationShort(it) },
            meetingTitle = ui.meetingTitle,
        )
    }

    private fun toCallLabel(label: com.toptomcruise.missy.v2.data.state.CallLabelUi?): CallLabelView? =
        label?.let {
            CallLabelView(
                directionLabel = it.direction?.let(com.toptomcruise.missy.v2.data.domain.CallLabels::directionLabel),
                title = com.toptomcruise.missy.v2.data.domain.CallLabels.title(it.displayName),
            )
        }

    /**
     * 行程改時間的快訊只在首頁看得到時跳（秒數沿用現有 MissySnackbar 元件）。
     * 同一版本不重複跳；在別頁收到更新只記下來，回去首頁不再補跳。
     */
    private fun announceNextEventUpdate(ui: HomeUi) {
        val present = ui.nextEvent as? NextEventUi.Present
        if (present == null || !present.updated) {
            if (present?.updated != true) announcedNextUpdate = null
            return
        }
        val signature = "${present.occurrenceKey}|${present.startMs}|${present.endMs}"
        if (announcedNextUpdate == signature) return
        announcedNextUpdate = signature
        if (_ui.value.screen == T1Screen.Home) {
            notice("行程改到 ${present.startClock}，下一場已更新")
        }
    }

    private fun toHome(ui: HomeUi): HomeView {
        val nextEvent = when (val next = ui.nextEvent) {
            NextEventUi.Absent -> HomeNextEvent.Absent
            NextEventUi.None -> HomeNextEvent.None
            NextEventUi.Loading -> HomeNextEvent.Loading
            is NextEventUi.Present -> HomeNextEvent.Present(
                occurrenceKey = next.occurrenceKey.storageString(),
                title = next.title,
                timeLabel = next.timeLabel,
                countdownLabel = next.countdownLabel,
                startClock = next.startClock,
                calendarName = next.calendarName,
                updated = next.updated, dealLabel = next.dealLabel,
            )
        }
        val nowMs = ui.nowMs
        val today = runCatching { LocalDate.parse(ui.todayIso) }.getOrNull()
        fun card(it: com.toptomcruise.missy.v2.data.state.DraftCardUi) = DraftCardView(
            draftId = it.draftId,
            recordingId = it.recordingId,
            brand = null,
            brandMonogram = "會",
            startedLabel = T1Format.started(it.startedAtMs, nowMs),
            startedToday = T1Format.isToday(it.startedAtMs, nowMs),
            conclusion = it.conclusion,
            pendingOpen = it.pendingOpen,
            pendingAnswered = it.pendingAnswered,
            todoOpen = it.todoOpen,
            letterCount = it.letterCount,
            handled = it.handled,
            snoozedUntilMs = it.snoozedUntilMs,
            snoozedUntilLabel = it.snoozedUntilMs?.let { wake -> T1Format.snoozeWake(wake, nowMs) },
            callLabel = toCallLabel(it.callLabel),
            meetingTitle = it.meetingTitle,
            personalCall = it.personalCall,
            callDraft = it.callDraft,
        )
        return HomeView(
            nextEvent = nextEvent,
            armedPrompt = ui.armedPrompt,
            loaded = true,
            online = ui.online,
            signedIn = ui.signedIn,
            expired = ui.expired,
            recording = ui.liveRecording?.let { toRecording(it) },
            interrupted = ui.interrupted?.let {
                InterruptedView(
                    recordingId = it.recordingId,
                    savedDurationLabel = T1Format.duration(it.savedDurationMs),
                    segmentsSaved = it.segmentsSaved,
                    interruptedLabel = "錄音在 ${T1Format.clock(it.interruptedAtMs)} 中斷",
                )
            },
            processings = ui.processings.map { toProcessing(it) },
            silentRecordings = ui.silentRecordings.map { toProcessing(it) },
            brief = ui.brief.toViews(repository, ::toSync), mailBrief = ui.brief.mailBrief(repository), opportunities = ui.opportunities,
            drafts = ui.drafts.map { card(it) },
            snoozedDrafts = ui.snoozedDrafts.map { card(it) },
            handledToday = ui.handledToday.map { card(it) },
            handledEarlier = ui.handledEarlier.map { card(it) },
            dueTodos = ui.dueTodos.map { it.toHomeDueView(today) },
            nextSnoozeLabel = T1Format.snoozeWake(
                com.toptomcruise.missy.v2.data.domain.HomeDraftRules.snoozeUntilMs(nowMs),
                nowMs,
            ),
            microphoneDenied = micDenied,
            skippedCount = ui.skippedCount,
        )
    }

    private fun latestHomeDraftId(): String? =
        home?.let { it.drafts.firstOrNull() ?: it.snoozedDrafts.firstOrNull() ?: it.handledToday.firstOrNull() ?: it.handledEarlier.firstOrNull() }
            ?.draftId

    private fun toDraft(ui: DraftUi): DraftView {
        val d = ui.draft
        val letters = ui.letters.map { toLetter(it, ui) }
        val pending = ui.pending.map { p ->
            val sentence = d.summary.pointsList.firstOrNull { it.pendingId == p.pendingId }?.text
                ?: d.evidenceList.firstOrNull { it.pendingId == p.pendingId }?.point
                ?: p.reason
            PendingView(
                id = p.pendingId,
                label = null,
                sentence = sentence,
                reason = p.reason,
                quote = p.nearestSourceRef.excerpt,
                timecode = p.nearestSourceRef.takeIf { it.startMs > 0 }?.let { T1Format.timecode(it.startMs) },
                status = p.status,
                localAnswer = ui.localAnswers[p.pendingId].orEmpty(),
                sourceRef = p.nearestSourceRef.takeIf { it.startMs > 0 },
                answeredWith = p.answeredWith,
            )
        }
        val facets = mutableListOf<FacetView>()
        for (facet in d.framework.facetsList) {
            val evidence = d.evidenceList.firstOrNull { it.facetKey == facet.key }
            facets += FacetView(
                key = facet.key,
                label = facet.label,
                point = evidence?.point.orEmpty(),
                timecodes = evidence?.sourceRefsList?.map { T1Format.timecode(it.startMs) }.orEmpty(),
                pendingId = evidence?.pendingId?.takeIf { it.isNotEmpty() },
                status = evidence?.status ?: FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED,
                sourceRefs = evidence?.sourceRefsList.orEmpty(),
            )
        }
        val started = ui.startedAtMs?.takeIf { it > 0 }
        // 同步草稿且本機沒有這一場（換手機）：不帶本機逐字稿，不推斷標籤或載入中。
        val remoteOnly = !ui.localSession
        val transcriptView = if (remoteOnly) null else transcript?.let { toTranscript(it, ui, d) }
        // 處理完即時推導，沿用 contract 對 DRAFT_STATE_HANDLED 的定義，不看雲端旗標。
        val openPending = pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN }
        val openTodos = ui.todos.count { it.state != TodoState.TODO_STATE_ADDED }
        // 與首頁收據共用同一個判定，且吃本機 read_at（不只看雲端 payload）。
        val handled = com.toptomcruise.missy.v2.data.domain.HomeDraftRules.handled(ui.read, openPending, openTodos)
        val terminologySuggestions = d.terminologySuggestionsList.mapNotNull { suggestion ->
            val term = suggestion.term.trim()
            val heardAs = suggestion.heardAs.trim()
            if (term.isEmpty() || heardAs.isEmpty() || term == heardAs || term in rememberedWords) null
            else TerminologySuggestionView(term, heardAs, suggestion.line)
        }
        return DraftView(
            draftId = d.draftId,
            recordingId = d.recordingId,
            title = "這場會議的草稿",
            brand = null,
            brandMonogram = "會",
            dateLabel = started?.let { T1Format.date(it) },
            durationLabel = d.transcript.durationMs.takeIf { it > 0 }?.let { T1Format.duration(it) },
            audioUntilLabel = transcriptView?.audioExpiresLabel,
            transcriptUntilLabel = transcriptView?.transcriptExpiresLabel,
            handled = handled,
            skipped = d.transcript.coverage == TranscriptCoverage.TRANSCRIPT_COVERAGE_PARTIAL,
            summary = SummaryView(
                conclusion = d.summary.conclusion,
                points = d.summary.pointsList.map {
                    SummaryPointView(
                        text = it.text,
                        pendingId = it.pendingId.takeIf { id -> id.isNotEmpty() },
                        timecode = it.sourceRef.takeIf { ref -> ref.startMs > 0 }?.let { ref -> T1Format.timecode(ref.startMs) },
                        sourceRef = it.sourceRef.takeIf { ref -> ref.startMs > 0 },
                    )
                },
                suggestion = null,
            ),
            framework = FrameworkView(d.framework.name, facets),
            pending = pending,
            todos = ui.todos.map { todo ->
                val view = toTodoView(todo, ui.todoActions[todo.todoId] ?: TodoActionAvailability.None)
                if (d.autoActionsEnabled && todo.state == TodoState.TODO_STATE_SUGGESTED &&
                    (todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED ||
                        todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNDONE) && todo.dealId.isBlank()
                ) view.copy(unresolvedAuto = true) else view
            },
            letters = letters,
            suggestions = ui.suggestions.filter { it.state.name == "SUGGESTION_STATE_PENDING" }.map {
                SuggestionView(
                    id = it.suggestionId,
                    letterId = it.letterId,
                    field = it.field,
                    paragraphIndex = it.paragraphIndex.toInt(),
                    originalText = it.originalText,
                    proposedText = it.proposedText,
                    ask = RewriteChoice.entries.firstOrNull { choice -> choice.wire == it.ask },
                    pending = true,
                )
            },
            transcript = transcriptView,
            rewriting = ui.rewriting,
            read = ui.read,
            confirmableStatements = ui.confirmableStatements,
            pendingSync = ui.pendingSync.mapValues { toSync(it.value) },
            pendingActions = ui.pendingActions,
            suggestionActions = ui.suggestionActions,
            todoSync = ui.todoSync.mapValues { toSync(it.value) },
            letterSync = ui.letterSync.mapValues { toSync(it.value) },
            letterActions = ui.letterActions,
            deal = ui.deal?.let { draftDealView(it, retries, ::toDealSummary, ::canRetryRejected) },
            autoActionsEnabled = d.autoActionsEnabled,
            autoBusy = draftAutoActions.busy,
            autoRename = draftAutoActions.rename,
            progress = ui.progress,
            autoActions = ui.autoActions,
            similarBrands = similarCandidateViews(openSimilarBrands(d)),
            similarDeals = similarCandidateViews(openSimilarDeals(d)),
            callLabel = toCallLabel(ui.callLabel),
            meetingTitle = ui.meetingTitle,
            remoteOnly = remoteOnly,
            personalCall = ui.personalCall,
            callDraft = ui.callDraft,
            savedContactCall = ui.savedContactCall,
            callMatch = ui.callMatch?.let(::toCallMatch),
            terminologySuggestions = terminologySuggestions,
        )
    }

    private fun toCallMatch(match: com.toptomcruise.missy.v2.data.state.CallMatchUi): CallMatchView = CallMatchView(
        source = match.source,
        lineName = match.lineName,
        contactName = match.contactName,
        contactTitle = match.contactTitle,
        remembered = match.remembered,
        awaitingRemember = match.awaitingRemember,
        showCandidates = match.showCandidates,
        matched = match.matched,
        suggestedBrandName = match.suggestedBrandName,
        candidateBrands = match.candidateBrands.map { CallBrandOptionView(it.brandId, it.displayName) },
        chosenBrandId = match.chosenBrandId,
        chosenBrandName = match.chosenBrandName,
        canChangeBrand = match.canChangeBrand,
        allBrands = match.allBrands.map { CallBrandOptionView(it.brandId, it.displayName) },
        brandSync = when {
            match.brandSending -> MutationSyncView(MutationSyncStateUi.WAITING, onlineAction = true)
            match.brandRetryId != null -> MutationSyncView(
                state = MutationSyncStateUi.REJECTED,
                clientMutationId = match.brandRetryId,
                rejection = match.brandRejection?.let(::toRejection),
                retrying = match.brandRetryId in retries,
                onlineAction = true,
                retryEnabled = canRetryRejected(match.brandRetryId),
            )
            else -> null
        },
        brandError = match.brandError,
        pendingBrandId = match.pendingBrandId,
        pendingBrandName = match.pendingBrandName,
        prefillState = match.prefillState,
        brandAutoPrefilled = match.brandAutoPrefilled,
        suggestedOptions = match.suggestedOptions,
        disambiguationContacts = match.disambiguationContacts.map { CallContactOptionView(it.contactId, it.name, it.title) },
    )

    private fun toDealSummary(summary: DealSummaryUi): DealSummaryView =
        dealSummaryView(summary, summary.facts.map(::toDealFact), ::toSync)

    private fun toDealFact(fact: DealFactUi): DealFactView = dealFactView(fact, zone, ::toSync)

    private fun toBrandPage(page: BrandPageUi): BrandPageView = BrandPageView(
        brandId = page.brandId,
        brandDisplayName = page.brandDisplayName,
        data = page.data,
        note = page.brandNote,
        deals = page.deals.map(::toDealSummary),
        contacts = contactEditor.cardsForBrand(page.brandId, page.brandDisplayName),
    )

    private fun toSync(ui: MutationSyncUi): MutationSyncView {
        val retrying = ui.clientMutationId != null && ui.clientMutationId in retries
        // 按鈕能不能按只問資料層那一個函式：亮著 ⇔ 現在按下去會收下。
        val retryEnabled = ui.clientMutationId?.let(::canRetryRejected) ?: false
        return when (ui.state) {
            MutationSyncState.SYNCED -> MutationSyncView.Synced
            MutationSyncState.WAITING -> MutationSyncView(
                MutationSyncStateUi.WAITING,
                replyText = ui.replyText,
                onlineAction = ui.onlineAction,
                textEdit = ui.textEdit,
            )
            MutationSyncState.REJECTED -> MutationSyncView(
                state = MutationSyncStateUi.REJECTED,
                clientMutationId = ui.clientMutationId,
                rejection = ui.rejection?.let(::toRejection),
                replyText = ui.replyText,
                retrying = retrying,
                onlineAction = ui.onlineAction,
                retryEnabled = retryEnabled,
                pendingAttachmentNames = ui.pendingAttachmentNames,
                textEdit = ui.textEdit,
            )
        }
    }

    private fun canRetryRejected(clientMutationId: String): Boolean =
        repository?.canRetryRejected(clientMutationId) == true

    private fun toTranscript(ui: TranscriptUi, draftUi: DraftUi?): TranscriptView = toTranscript(ui, draftUi, draftUi?.draft)

    private fun toTranscript(
        ui: TranscriptUi,
        draftUi: DraftUi?,
        d: com.toptomcruise.missy.v2.Draft?,
    ): TranscriptView = TranscriptView(
        recordingId = ui.recordingId,
        lines = ui.lines.map { line ->
            TranscriptLineView(
                ordinal = line.ordinal,
                speakerLabel = line.speakerLabel,
                speakerName = line.speakerName,
                startMs = line.startMs,
                timecode = T1Format.timecode(line.startMs),
                text = line.text,
                humanEdited = line.humanEdited,
                sourceRef = line.sourceRef,
            )
        },
        missingRanges = ui.missingRanges.map { RangeView(it.startMs, it.endMs) },
        audioExpiresLabel = ui.audioExpiresAtMs.takeIf { it > 0 }?.let { T1Format.date(it) },
        transcriptExpiresLabel = ui.transcriptExpiresAtMs.takeIf { it > 0 }?.let { T1Format.date(it) },
        audioRemoved = ui.audioRemoved,
        audioExpiresAtMs = ui.audioExpiresAtMs,
        transcriptExpiresAtMs = ui.transcriptExpiresAtMs,
        terms = ui.terms.map {
            TermView(
                original = it.original,
                replacement = it.replacement,
                rememberedLabel = "",
            )
        },
        callLabel = toCallLabel(ui.callLabel),
        meetingTitle = ui.meetingTitle,
    )

    /**
     * 單件待辦頁的顯示規則：期限只認資料層給的日期；被拒絕的完成不能顯示成已完成，
     * 讓使用者看得到「沒有送出」與重送。
     */
    private fun toDue(ui: DueUi): DueView {
        val today = runCatching { LocalDate.parse(ui.todayIso) }.getOrNull()
        val dueDate = ui.dueDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val rejected = ui.sync.state == MutationSyncState.REJECTED
        val done = ui.state == TodoState.TODO_STATE_DONE && !rejected
        val removed = ui.state == TodoState.TODO_STATE_DISMISSED && !rejected
        // 已加入的稍後後仍能做事（提醒照響）：只有在這一頁剛按下稍後才收成那張卡，重新打開就是一般待辦。
        val snoozed = !rejected &&
            (ui.state == TodoState.TODO_STATE_SNOOZED || (ui.snoozing && ui.todoId == snoozedOnDuePage))
        val dueChip = when {
            dueDate == null -> "期限待確認"
            today == null -> T1Format.date(dueDate)
            dueDate == today -> "今天到期"
            dueDate == today.minusDays(1) -> "昨天到期"
            else -> T1Format.date(dueDate)
        }
        val dueDateLabel = when {
            dueDate == null || today == null -> null
            dueDate == today || dueDate == today.minusDays(1) -> T1Format.date(dueDate)
            else -> null
        }
        val dayRelation = if (dueDate != null && today != null && dueDate == today) "今天" else null
        val todayLabel = metaLine(listOf(today?.let(T1Format::date), dayRelation))
        return DueView(
            todoId = ui.todoId,
            draftId = ui.draftId,
            text = ui.text,
            dueChip = dueChip,
            dueDateLabel = dueDateLabel,
            todayLabel = todayLabel,
            dueDateIso = ui.dueDate,
            todayIso = ui.todayIso,
            remindAgain = ui.remindAgain,
            timecode = ui.startMs?.let(T1Format::timecode),
            quote = ui.quote,
            sourceRef = ui.sourceRef,
            state = ui.state,
            done = done,
            removed = removed,
            snoozed = snoozed,
            snoozedUntilMs = ui.snoozedUntilMs,
            sync = toSync(ui.sync),
            nextTodoId = ui.othersDueToday.firstOrNull(),
            othersCount = ui.othersDueToday.size,
            revision = ui.revision,
            actions = ui.actions,
        )
    }

    private fun toLetter(letter: com.toptomcruise.missy.v2.Letter, ui: DraftUi): LetterView = LetterView(
        id = letter.letterId,
        channel = letter.channel,
        to = letter.toList,
        cc = letter.ccList,
        bcc = letter.bccList,
        subject = letter.subject,
        paragraphs = letter.paragraphsList.mapNotNull { paragraph ->
            val pendingId = paragraph.pendingId.takeIf { it.isNotEmpty() }
            if (paragraph.text.isBlank() && pendingId == null) {
                null
            } else {
                ParagraphView(paragraph.text, pendingId)
            }
        },
        attachments = letter.attachmentsList.filter { it.state.name != "ATTACHMENT_STATE_REMOVED_BY_HUMAN" }
            .map { AttachmentView(it.attachmentId, it.fileName, T1Format.size(it.sizeBytes)) },
        revision = letter.revision,
        editedByHuman = ui.humanFields[letter.letterId].orEmpty().isNotEmpty(),
        actions = ui.letterActions[letter.letterId] ?: LetterActionAvailability.None,
    )

}
