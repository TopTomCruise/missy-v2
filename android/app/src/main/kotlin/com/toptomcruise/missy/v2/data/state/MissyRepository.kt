package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.brand.brandListRows
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import android.content.Context
import android.os.StatFs
import android.util.Log
import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterAttachment
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.MutationRef
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.Recipient
import com.toptomcruise.missy.v2.RenameBrand
import com.toptomcruise.missy.v2.SourceAvailability
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.SuggestionDecisionKind
import com.toptomcruise.missy.v2.TermEditKind
import com.toptomcruise.missy.v2.TimeRange
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.account.SyncWake
import com.toptomcruise.missy.v2.data.armed.ArmedAlarms
import com.toptomcruise.missy.v2.data.armed.ArmedBlocker
import com.toptomcruise.missy.v2.data.armed.ArmedCalendar
import com.toptomcruise.missy.v2.data.armed.CloudArmedEventJudge
import com.toptomcruise.missy.v2.data.armed.ArmedPageUi
import com.toptomcruise.missy.v2.data.armed.ArmedPermissions
import com.toptomcruise.missy.v2.data.armed.ArmedRecordingCoordinator
import com.toptomcruise.missy.v2.data.armed.ArmedService
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.brand.BrandListEntry
import com.toptomcruise.missy.v2.data.brand.BrandListRead
import com.toptomcruise.missy.v2.data.brand.BrandRenameResult
import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.calendar.CalendarContractReader
import com.toptomcruise.missy.v2.data.calendar.CalendarCoordinator
import com.toptomcruise.missy.v2.data.calendar.CalendarSnapshot
import com.toptomcruise.missy.v2.data.calendar.CalendarSource
import com.toptomcruise.missy.v2.data.calendar.NextEventFormat
import com.toptomcruise.missy.v2.data.calendar.NextEventRules
import com.toptomcruise.missy.v2.data.calendar.occurrenceKey
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.CallMatchRules
import com.toptomcruise.missy.v2.data.contact.CallPrefillRules
import com.toptomcruise.missy.v2.data.contact.CallPrefillState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord
import com.toptomcruise.missy.v2.data.contact.ContactStore
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.terms.TermLearning
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.KnownBrand
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.db.Draft as DraftRow
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.db.finalizeOrphanSilentRecordings
import com.toptomcruise.missy.v2.data.db.forgetMail
import com.toptomcruise.missy.v2.data.db.allPendingFlow
import com.toptomcruise.missy.v2.data.deal.CrossBrandAssignment
import com.toptomcruise.missy.v2.data.deal.CrossBrandRetry
import com.toptomcruise.missy.v2.data.deal.DealAssignmentAvailability
import com.toptomcruise.missy.v2.data.deal.DealAssignmentRetry
import com.toptomcruise.missy.v2.data.deal.DealAssignKind
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.deal.CrossBrandPhase
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.deal.BrandNameResult
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.NewBrandStart
import com.toptomcruise.missy.v2.data.deal.FactActionAvailability
import com.toptomcruise.missy.v2.data.deal.dealNewNameKey
import com.toptomcruise.missy.v2.data.domain.CallDirection
import com.toptomcruise.missy.v2.data.domain.CallLabels
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.HomeDraft
import com.toptomcruise.missy.v2.data.domain.HomeDraftRules
import com.toptomcruise.missy.v2.data.domain.MeetingLabels
import com.toptomcruise.missy.v2.data.domain.SegmentPlan
import com.toptomcruise.missy.v2.data.draft.latestSuggestions
import com.toptomcruise.missy.v2.data.handoff.CallHandoffResult
import com.toptomcruise.missy.v2.data.handoff.CallHandoffStore
import com.toptomcruise.missy.v2.data.handoff.Handoff
import com.toptomcruise.missy.v2.data.handoff.StoredHandoffOwnership
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.judgement.CallJudgementRecord
import com.toptomcruise.missy.v2.data.domain.SourcePanel
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.draft.InAppFlush
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.NameFollowUp
import com.toptomcruise.missy.v2.data.draft.LetterActionAvailability
import com.toptomcruise.missy.v2.data.draft.LetterActionKind
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase
import com.toptomcruise.missy.v2.data.draft.PendingAnswerAvailability
import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.draft.SuggestionDecisionAvailability
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.chat.ChatCloud
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.platform.ArmedNotifier
import com.toptomcruise.missy.v2.data.platform.DeviceSurfaces
import com.toptomcruise.missy.v2.data.platform.NetworkMonitor
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.recording.RecordingRecovery
import com.toptomcruise.missy.v2.data.recording.PENDING_RECORDING_START_KEY
import com.toptomcruise.missy.v2.data.recording.PendingRecordingStart
import com.toptomcruise.missy.v2.data.recording.PendingRecordingStarts
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.recording.RecordingService
import com.toptomcruise.missy.v2.data.reminder.ReminderAlarms
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.SegmentActionOutcome
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import com.toptomcruise.missy.v2.readAtOrNull
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.timeRange
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** local_setting key 前綴：待辦卡首次輕推已播過。 */
// v2：輕推改成露出整個動作名稱，看過舊版的手機用新的樣子再播一次。
internal const val TODO_NUDGE_SETTING_PREFIX = "todo_nudge_seen_v2:"
internal fun todoNudgeSettingKey(key: String): String = "$TODO_NUDGE_SETTING_PREFIX$key"

/** 票 #233：手動標成私人的 4 秒復原 token 前綴（只在記憶體，重開就沒有）。 */
internal const val PRIVATE_CALL_UNDO_PREFIX = "private-call:"

/**
 * 畫面唯一的資料入口：每個示意稿狀態讀一個 Flow，動作只呼叫這裡的函式。
 * 這裡不直接碰 OkHttp 或 SQL；所有寫入都經過 Vault／DraftEditor（單一資料來源）。
 */
class MissyRepository(
    internal val vault: Vault,
    internal val editor: DraftEditor,
    private val processor: ProcessingCoordinator,
    internal val clock: Clock,
    internal val appContext: Context,
    internal val connectivity: NetworkMonitor,
    /** 這一組自己的帳號：錄音場次記在它名下，不是「目前 session 的 workspace」。 */
    val workspaceId: String,
    private val deviceId: () -> String,
    private val auth: AuthRepository,
    private val recovery: RecordingRecovery,
    internal val scope: CoroutineScope,
    /** 期限日與「今天」都用這個時區算；正式路徑是手機時區。 */
    internal val zone: () -> java.time.ZoneId = { java.time.ZoneId.systemDefault() },
    /** 通知列的唯一入口；沒接（測試、或還沒綁帳號）就只有資料層的完成。 */
    private val surfaces: DeviceSurfaces? = null,
    /** 通知權限沒開時，改期限照樣能改，但不要說「那天早上再提醒你一次」。 */
    private val notificationsAllowed: () -> Boolean = {
        appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    },
    /** 歸案佇列與案子快取；舊測試沒接時只有畫面資料，不會送網路。 */
    internal val deals: DealCoordinator? = null,
    dealNoticesFlow: SharedFlow<String>? = null,
    /** 票 #60：Gmail 連接端點；舊測試沒接時只有未連接狀態，不會送網路。 */
    gmailApi: com.toptomcruise.missy.v2.data.net.CloudApi? = null,
    /** 票 #246：品牌目錄端點（GET/POST /v1/brands）；舊測試沒接時只讀本機快取與推導清單。 */
    internal val cloudApi: CloudApi? = gmailApi,
    /** 票 #415：標成私人後，排背景工作去刪雲端那一份。 */
    internal val schedulePrivateDeletion: (delayMs: Long) -> Unit = {},
    /** 票 #185：手機行事曆來源（只讀）與系統權限檢查；正式路徑用 CalendarContract 與 READ_CALENDAR。 */
    internal val calendarSource: CalendarSource = CalendarContractReader(appContext.contentResolver),
    internal val calendarPermission: () -> Boolean = {
        appContext.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    },
    /** A4：可用空間換算；正式路徑讀 app 沙盒所在的檔案系統，測試可注入固定值。 */
    private val storageAvailableBytes: () -> Long = {
        runCatching { StatFs(appContext.filesDir.path).availableBytes }.getOrDefault(0)
    },
    /** 背景 Pull 額外要讓開的已上雲聯絡人（測試用）；等復原／送出中的刪除由 [ContactCloud] 自己讓開。 */
    private val contactHeldByRefresh: () -> Set<String> = { emptySet() },
) : ContactStore {
    /** 票 #578：改掉聽錯的字就自動記住。 */
    val termLearning = TermLearning(vault, cloudApi, scope, connectivity::isOnlineNow, MAX_TERMS)
    init { runCatching { vault.finalizeOrphanSilentRecordings() } }
    private val gmail = gmailApi?.let { GmailConnectionCoordinator(it) }
    internal var onMeetingMappingChanged: (() -> Unit)? = null
    internal val brandCatalog = BrandCatalog(vault, cloudApi)
    val timeline = TimelineWrites(vault, cloudApi, brandCatalog, workspaceId, connectivity::isOnlineNow)
    val chat = ChatCloud(vault, workspaceId, cloudApi, brandCatalog, com.toptomcruise.missy.v2.data.chat.ChatFiles(appContext.filesDir, appContext.cacheDir, workspaceId, { com.toptomcruise.missy.v2.data.upload.CleanupScheduler.sweepLater(appContext, it) }) { clock.nowMs() }); val companyInfoCache = com.toptomcruise.missy.v2.data.companyinfo.CompanyInfoCache(vault, workspaceId); val profile = com.toptomcruise.missy.v2.data.profile.ProfileCloud(vault, workspaceId, cloudApi, appContext.filesDir); val watches = com.toptomcruise.missy.v2.data.watch.WatchCoordinator(vault, cloudApi ?: object : com.toptomcruise.missy.v2.data.net.WatchApi {}, clock, { "cm_watch_" + java.util.UUID.randomUUID().toString().replace("-", "") }, zone, com.toptomcruise.missy.v2.data.platform.ReminderNotifier(appContext), notificationsAllowed = { notificationsAllowed() }, busy = { nowMs -> com.toptomcruise.missy.v2.data.reminder.Busy(RecorderState.capturing, meetingEndsAt(nowMs)) })
    /** 票 #415：私人通話在雲端那一份的刪除。 */
    val privateDeletionSync = PrivateDeletionSync(vault, cloudApi, workspaceId, connectivity) {
        auth.state.value.signedIn && auth.state.value.workspaceId == workspaceId
    }
    /** 票 #291／#292 聯絡人上雲：Pull、新增、修改、刪除。 */
    val contactCloud = ContactCloud(
        vault = vault,
        api = cloudApi,
        workspaceId = workspaceId,
        clock = clock,
        scope = scope,
        isOnline = { connectivity.isOnlineNow() },
        stillOwnsAccount = { auth.state.value.signedIn && auth.state.value.workspaceId == workspaceId },
        heldByRefresh = contactHeldByRefresh,
    )

    /** 聯絡人清單被 Pull 更新過就通知畫面重畫；換帳號跟著 Repository 消失。 */
    val contactsRevision: StateFlow<Long> = contactCloud.sync.revision
    val brandImport = com.toptomcruise.missy.v2.data.brandimport.BrandImportRun(vault, cloudApi, brandCatalog, timeline, contactCloud, deals, { java.time.LocalDate.now(zone()) }, connectivity::isOnlineNow)

    /** 品牌目錄快取換過（登入補拉或建立新品牌）就通知畫面重畫；換帳號跟著 Repository 消失。 */
    val brandCatalogRevision: StateFlow<Long> = brandCatalog.revision

    private val _brandListRead by lazy {
        MutableStateFlow(
            BrandListRead(
                brandsReady = vault.setting(KEY_BRANDS_READ) == "1",
                dealsReady = vault.setting(KEY_DEALS_READ) == "1",
            ),
        )
    }
    val brandListRead: StateFlow<BrandListRead> get() = _brandListRead

    // ------------------------------------------------------------ 票 #185 讀手機行事曆（權限、選取、本機快照）

    internal val calendarCoordinator = CalendarCoordinator(
        vault = vault,
        source = calendarSource,
        clock = clock,
        zone = zone,
        scope = scope,
        hasPermission = calendarPermission,
    )

    /** 讀取的行事曆：設定列的摘要、勾選清單與讀取失敗狀態都只看這一份。 */
    val calendar: StateFlow<CalendarSettingsUi> = calendarCoordinator.state

    private val armedNotifier = ArmedNotifier(appContext).let { raw ->
        object : com.toptomcruise.missy.v2.data.armed.ArmedNotifier {
            private fun route(block: () -> Unit) { if (surfaces != null) surfaces.onlyFor(workspaceId, block) else block() }
            override fun skipped(occurrenceKey: String, title: String, startClock: String) = route { raw.skipped(occurrenceKey, title, startClock) }
            override fun unrecorded(occurrenceKey: String, title: String, startClock: String, reason: com.toptomcruise.missy.v2.data.armed.ArmedUnrecordedReason) = route { raw.unrecorded(occurrenceKey, title, startClock, reason) }
        }
    }
    private val armedRecording = ArmedRecordingCoordinator(vault, clock, zone, calendar = object : ArmedCalendar {
        override fun allowed() = calendarCoordinator.state.value.allowed
        override fun selectedCount() = calendarCoordinator.state.value.selectedCount
        override fun events() = calendarCoordinator.snapshot()?.events.orEmpty()
        override fun calendarName(calendarId: String) = calendarCoordinator.state.value.calendars.firstOrNull { it.id == calendarId }?.displayName ?: "行事曆"
        override suspend fun rereadNow() = calendarCoordinator.rereadNow()
    }, permissions = object : ArmedPermissions {
        override fun microphone() = hasMicrophonePermission(); override fun notifications() = notificationsAllowed()
    }, alarms = object : ArmedAlarms {
        override fun scheduleAt(epochMs: Long) { if (surfaces != null) surfaces.scheduleArmed(workspaceId, epochMs) else ReminderAlarms(appContext).scheduleArmedAt(epochMs) }
        override fun cancel() { if (surfaces != null) surfaces.cancelArmed(workspaceId) else ReminderAlarms(appContext).cancelArmed() }
    }, notifier = armedNotifier, service = object : ArmedService {
        override fun armStandby() = RecordingService.arm(appContext)
        override fun leaveStandby() = RecordingService.leaveStandby(appContext)
        override fun capturing() = RecorderState.capturingFor(workspaceId) || RecordingRuntime.live.value?.workspaceId == workspaceId
        override fun standbyActive() = RecorderState.standbyFor(workspaceId)
        override fun startRecorder(meetingKey: String, autoStopAtMs: Long): Boolean {
            if (surfaces != null && !surfaces.isCurrent(workspaceId)) return false
            val recordingId = "rec_" + java.util.UUID.randomUUID().toString().replace("-", "")
            RecordingRuntime.clearErrorFor(workspaceId); return RecordingService.startArmed(appContext, recordingId, workspaceId, meetingKey, autoStopAtMs, confirmedDealForOccurrence(meetingKey)?.brandId.orEmpty())
        }
    }, judge = gmailApi?.let(::CloudArmedEventJudge))
    val armedRevision: StateFlow<Long> = armedRecording.revision
    private var armedJudgementJob: Job? = null
    fun armedPage(nowMs: Long = clock.nowMs()): ArmedPageUi = armedRecording.page(nowMs)
    fun armedBlocker(): ArmedBlocker? = armedRecording.blockerNow()
    fun armedActiveForService(nowMs: Long = clock.nowMs()) = armedRecording.active(nowMs)
    fun refreshArmed() = armedRecording.refresh()
    fun enableArmed(nowMs: Long = clock.nowMs()): Boolean {
        armedJudgementJob?.cancel(); armedJudgementJob = null
        val ok = armedRecording.enable(nowMs)
        if (ok && armedRecording.judgingNow()) {
            armedJudgementJob = scope.launch {
                try { armedRecording.runJudgement() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {}
            }
        }
        return ok
    }
    fun disableArmed(nowMs: Long = clock.nowMs()) { armedJudgementJob?.cancel(); armedJudgementJob = null; armedRecording.disable(nowMs) }
    fun toggleArmedEvent(occurrenceKey: String, checked: Boolean, nowMs: Long = clock.nowMs()) = armedRecording.toggle(occurrenceKey, checked, nowMs)
    suspend fun onArmedAlarm(nowMs: Long = clock.nowMs()) = armedRecording.onAlarm(nowMs)
    suspend fun restoreArmed(nowMs: Long = clock.nowMs(), startStandby: Boolean = true) = armedRecording.restore(nowMs, startStandby)
    suspend fun restoreArmedOnReschedule() = armedRecording.restore(clock.nowMs(), startStandby = false)
    suspend fun onArmedForeground() { val now = clock.nowMs(); if (armedRecording.needsRestore(now)) armedRecording.restore(now, startStandby = true) }
    fun onArmedServiceStartFailed() = armedRecording.onServiceStartFailed(clock.nowMs())
    fun armedAutoGate(meetingKey: String, nowMs: Long = clock.nowMs()): Boolean =
        hasMicrophonePermission() && notificationsAllowed() && calendarPermission() && (surfaces == null || surfaces.isCurrent(workspaceId)) && armedRecording.canAutoStart(meetingKey, nowMs)
    fun onArmedAutoRejected(meetingKey: String, nowMs: Long = clock.nowMs()) = armedRecording.onAutoRejected(meetingKey, nowMs)
    fun disarmArmedForAccountChange() { armedJudgementJob?.cancel(); armedJudgementJob = null; armedRecording.clearForAccountChange() }

    /** 上次成功讀到的本機行程快照；未授權或撤銷後一律 null，不顯示舊行程。 */
    fun calendarSnapshot(): CalendarSnapshot? = calendarCoordinator.snapshot()

    /** 系統權限回來或撤銷時重新檢查（MainActivity.onResume、授權結果）。 */
    fun refreshCalendarPermission() = calendarCoordinator.refreshPermission()

    /** 重讀手機行事曆（重新整理、勾選改變後）；同時重複呼叫只會讀一次。 */
    fun refreshCalendar() = calendarCoordinator.requestRefresh()

    /** 勾選／取消勾選一本行事曆；立刻更新本機快照並重讀勾選的行事曆。 */
    fun setCalendarSelected(calendarId: String, selected: Boolean) =
        calendarCoordinator.setSelected(calendarId, selected)

    /** Gmail 連接狀態（只在記憶體，雲端是唯一真相）。 */
    val gmailConnection: StateFlow<GmailConnectionUi> =
        gmail?.connection ?: MutableStateFlow(GmailConnectionUi()).asStateFlow()

    /** 查雲端 Gmail 狀態；背景查詢失敗不影響畫面，保留目前狀態。 */
    suspend fun refreshGmailConnection(): Boolean = (gmail?.refresh() ?: false).also { if (it) forgetMailIfDisconnected() }

    /** 拿使用者同意的一次性授權碼去連接；可重試失敗時授權碼留記憶體供同 id 重送。 */
    suspend fun connectGmail(serverAuthCode: String): GmailConnectResult =
        gmail?.connect(serverAuthCode) ?: GmailConnectResult.Failed(GmailConnectFailure.OTHER, retryable = false)

    /** 同一個 client_mutation_id 與授權碼重送；沒有等重試的連接回 null。 */
    suspend fun retryGmailConnect(): GmailConnectResult? = gmail?.retry()

    fun hasGmailRetry(): Boolean = gmail?.hasRetry() == true

    /** 放棄等重試的連接：丟掉記憶體裡的授權碼與 client_mutation_id。 */
    fun discardGmailConnect() {
        gmail?.discardPending()
    }

    /** 中斷 Gmail 連接（只打雲端 DELETE，不撤銷 Google 登入授權）。 */
    suspend fun disconnectGmail(): GmailDisconnectResult =
        (gmail?.disconnect() ?: GmailDisconnectResult.Failed(GmailConnectFailure.OTHER, retryable = false))
            .also { if (it == GmailDisconnectResult.Disconnected) forgetMailIfDisconnected() }

    /** 雲端確認「未連接」才清（票 #433）：這支按中斷，或別支按了、這支查到。授權過期不算中斷。 */
    private suspend fun forgetMailIfDisconnected() =
        withContext(Dispatchers.IO) { if (gmail?.connection?.value?.state == GmailConnectionStateUi.NOT_CONNECTED) vault.forgetMail() }
    /** 這個帳號的歸案快訊（例如衝突時以雲端為準的通知）；換帳號就隨 presenter 的綁定取消。 */
    val dealNotices: SharedFlow<String> = dealNoticesFlow ?: MutableSharedFlow()
    internal val online = connectivity.online.stateIn(scope, SharingStarted.WhileSubscribed(5_000), connectivity.isOnlineNow())

    /** 首頁資料的額外失效訊號：稍後／拿回來、或稍後到點時不必重開 App。 */
    internal val homeRevision = MutableStateFlow(0L)
    /** 跨品牌選案也只在記憶體：開始、送出、成功或被拒都要讓草稿頁重畫。 */
    private val crossBrandRevision = deals?.crossRevision ?: MutableStateFlow(0L)
    /** 歸案（確認、改選、開新案）也只在記憶體：開始、送出、成功或被拒都要讓草稿頁重畫。 */
    private val assignmentRevision = deals?.assignmentRevision ?: MutableStateFlow(0L)
    /** 票 #232：本機通話配對、記住狀態變了要讓草稿畫面重畫。 */
    private val callMatchRevision = MutableStateFlow(0L)
    private fun bumpCallMatch() { callMatchRevision.bumpRevision() }
    internal fun notifyCallPrefillChanged() { bumpCallMatch(); contactCloud.sync.changed() }
    /** 事實動作（改成已確認、稍後）只在記憶體：開始、送出、成功或被拒都要讓品牌頁重畫。 */
    internal val factRevision = deals?.factRevision ?: MutableStateFlow(0L)
    /** 更新狀況（建議清單、送出中、套用）只在記憶體：變了就要讓案子頁重畫。 */
    internal val updateRevision = deals?.updateRevision ?: MutableStateFlow(0L)
    private val briefRevision = deals?.brief?.revision ?: MutableStateFlow(0L)
    private val snoozeJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()

    // ------------------------------------------------------------ 票 #233 通話判斷與手動標成私人

    internal val privateUndoJobs = mutableMapOf<String, Job>()
    internal val privateUndoLock = Any()
    internal var privateUndoCounter = 0L

    fun callJudgement(recordingId: String): CallJudgementRecord? = vault.callJudgement(recordingId)

    /**
     * 標成私人：走 Vault 唯一完整刪除路徑並寫「已刪除」記號，4 秒內可用回傳 token 復原。
     * 到期由計時器立即釋放完整快照並再清一次殘留，不等下一次操作。
     */
    fun markPrivateCall(draftId: String, alwaysSkip: Boolean = false): String? {
        val now = clock.nowMs()
        vault.expirePrivateDeletions(now)
        val token = synchronized(privateUndoLock) { "${PRIVATE_CALL_UNDO_PREFIX}${++privateUndoCounter}" }
        val expiresAt = now + com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming.UNDOABLE_MILLIS
        if (!vault.beginPrivateDeletion(draftId, token, now, expiresAt, alwaysSkip)) return null
        scheduleDeletionWindow(token)
        return token
    }

    fun restorePrivateCall(token: String): Boolean {
        synchronized(privateUndoLock) { privateUndoJobs.remove(token) }?.cancel()
        val restored = vault.restorePrivateDeletion(token, clock.nowMs())
        homeRevision.bumpRevision()
        return restored
    }

    // ------------------------------------------------------------ 票 #339 略過清單

    /** 略過清單與「以後都略過」；跟首頁一樣跟著資料、連線與保留期限重算。 */
    fun skippedCallsFlow(): Flow<SkippedCallsUi> = snapshots(
        vault.callSkips.skippedFlow(),
        vault.callSkips.rulesFlow(),
        vault.allSegmentsFlow(),
        homeRevision,
        clockTick,
        online,
        label = "skipped",
        entityId = "skipped",
    ) { skippedCalls(vault, clock.nowMs(), zone(), online.value) }.flowOn(Dispatchers.IO)

    /**
     * 「這是業務通話」：排上開始整理，這一通不再判斷。沒網路時意圖留在本機、卡片不消失，
     * 背景工作等連上網才跑。回傳 false 是錄音已到期。
     */
    fun rescueCall(recordingId: String): Boolean {
        if (!vault.requestCallRescue(recordingId, clock.nowMs())) return false
        ProcessingScheduler.enqueue(appContext, workspaceId, recordingId)
        homeRevision.bumpRevision()
        return true
    }

    fun removeSkipRule(ruleId: String) {
        vault.callSkips.removeRule(ruleId)
        homeRevision.bumpRevision()
    }

    /** 「這是私人通話？」提示要的資料；草稿不在就回 null。 */
    fun privateCallPrompt(draftId: String): PrivateCallPromptUi? = privateCallPrompt(vault, draftId)

    /** B1／B2：收音中的計時、波形、被靜音時間、已存段數。 */
    /** A3：權限被拒時畫面顯示原因；與 [recording] 分開，因為沒有收音時也要看得到。 */
    val recordingError: StateFlow<String?> = RecordingRuntime.errorFor(workspaceId)

    val recording: StateFlow<RecordingUi?> = combine(RecordingRuntime.live, recordingError) { live, error ->
        live?.takeIf { it.workspaceId == workspaceId }?.toUi(error)
    }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** A1／A4／B4／C8／D1：首頁看到的下一場、中斷場次、整理進度與草稿合併卡。 */
    fun home(): Flow<HomeUi> = flow {
        // App 啟動（或回到首頁）時先補登記被殺前已寫到磁碟、但沒進資料庫的分段，
        // 這樣 B4 的「已存好 N 分」與接著錄的段號都看得到它們。
        // 啟動修復若暫時讀取失敗，維持「不能開新場」並在下一個失效訊號重試，
        // 不讓整個首頁訂閱就此結束。
        var prepared = false
        suspend fun prepareOnce() {
            if (prepared) return
            recovery.recoverInterrupted()
            clearExpiredSnoozes()
            scheduleSnoozeWakes()
            prepared = true
        }
        emitAll(
            snapshots(
                vault.allSessionsFlow(),
                vault.allDraftsFlow(),
                vault.allProcessingFlow(),
                vault.allSegmentsFlow(),
                vault.allTodosFlow(),
                vault.legacyWritesFlow(),
                editor.onlineRevision,
                homeRevision,
                briefRevision, deals?.opportunities?.revision ?: MutableStateFlow(0L),
                vault.dealRowsFlow(), // 票 #431：商機結案、有新紀錄或成交日，「今天先追」要跟著收
                vault.dealSnapshotsFlow(),
                vault.brandCacheFlow(),
                vault.callSkips.skippedFlow(),
                calendarCoordinator.changes,
                armedRecording.revision,
                clockTick,
                online,
                auth.state,
                label = "home",
                entityId = "home",
            ) {
                prepareOnce()
                snapshotHome()
            },
        )
    }.flowOn(Dispatchers.IO)

    /**
     * 畫面資料流的失效訊號；成功才更新畫面，暫時讀不到就保留上一份快照，
     * 等同一份訂閱的下一個訊號再試。
     */
    internal fun <T> snapshots(
        vararg signals: Flow<*>,
        label: String,
        entityId: String,
        snapshot: suspend () -> T,
    ): Flow<T> = flow {
        invalidate(*signals).collect {
            val value = try {
                snapshot()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                logRefreshFailure(label, entityId, failure)
                return@collect
            }
            emit(value)
        }
    }.distinctUntilChanged()

    /**
     * 待辦稍後只存到期時間，沒有 worker；首頁與詳情共用同一個慢速心跳，
     * 到點時兩邊用同一個時鐘來源各自重算。
     */
    internal val clockTick = MutableStateFlow(clock.nowMs()).also { tick ->
        scope.launch(Dispatchers.Default) {
            while (true) {
                delay(HOME_TICK_MILLIS)
                tick.value = clock.nowMs()
            }
        }
    }

    /** C1～C8：每段狀態、已存段數、缺段、草稿 id、額度重置時間。 */
    fun processing(recordingId: String): Flow<ProcessingUi> = snapshots(
        vault.sessionFlow(recordingId),
        vault.segmentsFlow(recordingId),
        vault.processingFlow(recordingId), clockTick,
        label = "processing",
        entityId = recordingId,
    ) { snapshotProcessing(recordingId) }

    /** D1／D2／D13／D5／D7：草稿本身；畫面依 items 分頁。 */
    fun draft(draftId: String): Flow<DraftUi?> = snapshots(
        vault.draftFlow(draftId),
        vault.lettersFlow(draftId),
        vault.todosFlow(draftId),
        vault.pendingFlow(draftId),
        vault.suggestionsFlow(draftId),
        vault.legacyWritesFlow(),
        vault.dealRowsFlow(),
        vault.dealSnapshotsFlow(),
        vault.settingsFlow(),
        brandCatalogRevision,
        editor.onlineRevision,
        crossBrandRevision,
        assignmentRevision,
        callMatchRevision,
        clockTick,
        online,
        editor.rewrites.inFlight,
        label = "draft",
        entityId = draftId,
    ) { snapshotDraft(draftId)?.withDealProgress(vault, clock.nowMs()) }.refreshingProgress(scope, online, deals).onStart {
        // 上次回執成功但補拉失敗（斷線）：下次開這份草稿時再補一次，不擋畫面先顯示本機資料。
        scope.launch(Dispatchers.IO) {
            runCatching { editor.refreshIfNeeded(draftId) }
            runCatching { ensureCallMatch(draftId) }
            val brandId = runCatching { vault.draft(draftId).brandId }.getOrNull().orEmpty()
            if (brandId.isNotBlank()) runCatching { deals?.refreshBrand(brandId) }
        }
    }

    /** 品牌頁：同一個品牌底下每個案子各自的短名稱、最新事實與待辦。 */
    fun brand(brandId: String): Flow<BrandPageUi?> = snapshots(
        vault.dealRowsFlow(),
        vault.allDraftsFlow(),
        vault.allTodosFlow(),
        vault.dealSnapshotsFlow(),
        vault.allPendingFlow(),
        vault.settingsFlow(),
        brandCatalogRevision,
        factRevision,
        updateRevision,
        deals?.snapshotReads ?: flowOf(Unit),
        editor.onlineRevision,
        clockTick,
        online,
        label = "brand",
        entityId = brandId,
    ) {
        var page: BrandPageUi
        var rev: Long
        do {
            rev = updateRevision.value
            page = DealProjection.brandPage(
                vault,
                brandId,
                clock.nowMs(),
                zone(),
                displayFact = { fact -> deals?.displayFact(fact) ?: fact },
                factActions = { factId ->
                    deals?.factAvailability(factId, connectivity.isOnlineNow(), clock.nowMs())
                        ?: FactActionAvailability.None
                },
                factSync = ::factSync,
                // 案子頁待辦跟首頁、草稿頁同一份資料與同一套連網動作：4 秒窗與送出中都看編輯器那一份。
                displayTodo = editor::displayTodo,
                todoActions = ::todoActions,
                todoSync = { todoId -> todoSync(todoId).takeIf { it != MutationSyncUi.Synced } },
                updateOverlay = { dealId -> deals?.dealUpdateOverlay(dealId) },
                statusUpdateRevision = rev,
                dataState = { dealId -> deals?.dataState(brandId, dealId) ?: DealDataState.READY },
                listState = { deals?.brandDataState(brandId) ?: DealDataState.READY },
            )
        } while (updateRevision.value != rev)
        page
    }.onStart {
        // 在第一份快照之前就記成讀取中；讀取本身排在背景。
        val done = deals?.markReading(brandId)
        scope.launch(Dispatchers.IO) {
            try {
                runCatching { deals?.refreshBrand(brandId) }
            } finally {
                done?.invoke()
            }
        }
        // 票 #396：備註放在品牌目錄裡；別台改過，進這一頁就要看得到。
        scope.launch(Dispatchers.IO) { runCatching { refreshBrandCatalog() } }
    }.flowOn(Dispatchers.IO)

    /** 這個帳號本機快取裡有案子的品牌（票 #342 的案子清單）。 */
    fun brandsWithDeals(): List<com.toptomcruise.missy.v2.data.state.BrandDealGroupUi> =
        DealProjection.brandGroups(vault, "").filter { it.deals.isNotEmpty() }

    // ---------------------------------------------------------------- 更新狀況（票 #224）

    fun dealUpdateSuggestions(dealId: String): List<com.toptomcruise.missy.v2.DealUpdateSuggestion> =
        deals?.dealUpdateSuggestions(dealId).orEmpty()

    fun visibleDealUpdateSuggestions(dealId: String): List<com.toptomcruise.missy.v2.DealUpdateSuggestion> =
        deals?.visibleDealUpdateSuggestions(dealId).orEmpty()

    suspend fun refreshDealUpdates(dealId: String): Boolean = deals?.refreshDealUpdates(dealId) == true

    suspend fun submitDealUpdate(
        dealId: String,
        text: String,
        requestId: String,
    ): com.toptomcruise.missy.v2.data.deal.DealUpdateSubmitResult =
        deals?.submitDealUpdate(dealId, text, requestId)
            ?: com.toptomcruise.missy.v2.data.deal.DealUpdateSubmitResult.Failed(
                com.toptomcruise.missy.v2.data.deal.DealUpdateFailure.OTHER,
            )

    fun startStatusUpdateApply(suggestionId: String, progressIndexes: List<Int> = emptyList()): String? =
        deals?.startOnlineStatusApply(suggestionId, connectivity.isOnlineNow(), progressIndexes)

    fun undoStatusUpdateApply(clientMutationId: String): com.toptomcruise.missy.v2.data.deal.StatusApplyUndo? =
        deals?.undoOnlineStatusApply(clientMutationId)

    fun hasStatusUpdateApply(clientMutationId: String): Boolean = deals?.hasStatusApply(clientMutationId) == true

    fun discardStatusUpdateApply(clientMutationId: String): Boolean =
        deals?.discardOnlineStatusApply(clientMutationId) == true

    suspend fun retryStatusUpdateApplyNow(clientMutationId: String): com.toptomcruise.missy.v2.data.deal.StatusApplyRetry =
        deals?.retryOnlineStatusApply(clientMutationId)
            ?: com.toptomcruise.missy.v2.data.deal.StatusApplyRetry.GONE

    fun statusUpdateApplySync(suggestionId: String): MutationSyncUi? = deals?.statusApplySync(suggestionId)

    fun hasActiveStatusUpdateApply(dealId: String): Boolean = deals?.hasActiveStatusApply(dealId) == true

    fun finishStatusStamp(todoId: String): Boolean = deals?.finishStatusStamp(todoId) == true

    fun statusUpdateSkipped(dealId: String): List<com.toptomcruise.missy.v2.data.deal.DealUpdateSkippedItem> =
        deals?.statusUpdateSkipped(dealId).orEmpty()

    /** 更新狀況調整信稿時，畫面用本地信稿顯示原本的主旨／內文（票 #287）。 */
    fun letterForDealUpdate(letterId: String): com.toptomcruise.missy.v2.Letter? = vault.letter(letterId)

    /** 待查的問題文字（更新狀況建議回答待查顯示用）；不在本機就回 null。 */
    fun pendingQuestion(pendingId: String): String? =
        vault.pendingCard(pendingId)?.question?.reason?.takeIf { it.isNotBlank() }

    /** 更新紀錄認是哪一件待辦（票 #396）：不分做完、稍後，本機沒有就看商機快照。 */
    fun recordedTodoText(dealId: String, todoId: String): String? =
        (vault.todo(todoId) ?: vault.dealSnapshot(dealId)?.todosList?.firstOrNull { it.todoId == todoId })
            ?.text?.takeIf { it.isNotBlank() }

    suspend fun flushStatusUpdateApplies(): Long? = deals?.flushOnlineStatusApplies()?.earliestDueInMs

    // ---------------------------------------------------------------- 案情事實（票 #58）

    /**
     * 一筆事實連網送出的三態；跟待辦共用 `OnlineActionSyncRow`。
     * 4 秒復原窗內畫面已照使用者的動作顯示（不另外寫「送出中」），送出中與被拒才要有同步列。
     */
    private fun factSync(factId: String): MutationSyncUi? {
        val action = deals?.onlineFactAction(factId) ?: return null
        return when (action.phase) {
            OnlineActionPhase.WAITING_UNDO -> null
            OnlineActionPhase.SENDING, OnlineActionPhase.WAITING_RETRY ->
                MutationSyncUi(MutationSyncState.WAITING, onlineAction = true)
            OnlineActionPhase.FAILED -> MutationSyncUi(
                state = MutationSyncState.REJECTED,
                clientMutationId = action.clientMutationId,
                rejection = action.rejection,
                onlineAction = true,
            )
        }
    }

    /** 這張希望卡現在能不能按；畫面與資料層共用同一個答案。 */
    fun factActions(factId: String, nowMs: Long = clock.nowMs()): com.toptomcruise.missy.v2.data.deal.FactActionAvailability =
        deals?.factAvailability(factId, connectivity.isOnlineNow(), nowMs)
            ?: com.toptomcruise.missy.v2.data.deal.FactActionAvailability.None

    /** 按「改成已確認」或「稍後」：先只在記憶體顯示，4 秒後才送；收不收由 [factActions] 決定。 */
    fun startFactAction(
        factId: String,
        kind: com.toptomcruise.missy.v2.data.deal.FactActionKind,
        laterUntilMs: Long? = null,
    ): String? = deals?.startOnlineFactAction(
        factId = factId,
        kind = kind,
        laterUntilMs = laterUntilMs,
        onlineNow = connectivity.isOnlineNow(),
    )

    /** 4 秒內按復原：整件事沒發生過，什麼都不送。 */
    fun undoFactAction(clientMutationId: String): Boolean = deals?.undoOnlineFactAction(clientMutationId) == true

    fun hasOnlineFactAction(clientMutationId: String): Boolean =
        deals?.onlineFactActionById(clientMutationId) != null

    /** 這一筆事實還有沒結果的動作（含失敗等重試）。 */
    fun hasPendingFactAction(factId: String): Boolean = deals?.onlineFactAction(factId) != null

    /** 放棄等重試的動作：本機資料沒被改過，直接回原狀。 */
    fun discardFactAction(clientMutationId: String): Boolean = deals?.discardOnlineFactAction(clientMutationId) == true

    /** 重試一筆被拒的動作：同一個 client_mutation_id，雲端只生效一次。 */
    suspend fun retryFactAction(clientMutationId: String): com.toptomcruise.missy.v2.data.deal.FactRetry {
        val coordinator = deals ?: return com.toptomcruise.missy.v2.data.deal.FactRetry.GONE
        val dealId = coordinator.onlineFactActionById(clientMutationId)?.dealId.orEmpty()
        val result = coordinator.retryOnlineFactAction(clientMutationId)
        // 重試到此為止（被拒或已生效）就以雲端為準補拉一次；等重試的不動，畫面留著重試。
        if (result != com.toptomcruise.missy.v2.data.deal.FactRetry.STILL_FAILED && dealId.isNotBlank()) {
            runCatching { vault.deal(dealId)?.brandId?.let { coordinator.refreshBrand(it) } }
        }
        return result
    }

    /** 背景工作叫醒：送完這一輪到期的事實動作，回傳下一次幾毫秒後要再醒。 */
    suspend fun flushOnlineFactActions(): Long? {
        val coordinator = deals ?: return null
        val result = coordinator.flushOnlineFactActions()
        for (dealId in result.refreshDealIds) {
            // 被拒是那一筆事實的案子：以雲端為準補拉整個品牌（案子與快照一起換）。
            val brandId = runCatching { vault.deal(dealId)?.brandId }.getOrNull().orEmpty()
            if (brandId.isNotBlank()) runCatching { coordinator.refreshBrand(brandId) }
        }
        return result.earliestDueInMs
    }

    /**
     * 票 #111：確認、改選、開新案都走連網送出。沒網路、還有舊列要送、或這一份草稿已有一筆在路上就回 null；
     * 不寫佇列、不動本機草稿，4 秒內復原也什麼都不送。
     */
    fun confirmDraftDealOnline(draftId: String): String? = deals?.startOnlineAssignment(
        draftId = draftId,
        kind = DealAssignKind.CONFIRM,
        onlineNow = connectivity.isOnlineNow(),
    )

    fun assignDraftToDealOnline(draftId: String, dealId: String): String? = deals?.startOnlineAssignment(
        draftId = draftId,
        kind = DealAssignKind.PICK,
        dealId = dealId,
        onlineNow = connectivity.isOnlineNow(),
    )

    fun createDealForDraftOnline(draftId: String, shortName: String): String? = deals?.startOnlineAssignment(
        draftId = draftId,
        kind = DealAssignKind.NEW,
        shortName = shortName,
        onlineNow = connectivity.isOnlineNow(),
    )

    /** 這張歸案卡現在能按哪些動作；畫面所有入口與上面三個 start 都只問這一個答案。 */
    fun dealActions(draftId: String): DealAssignmentAvailability =
        deals?.assignmentAvailability(draftId, onlineNow = connectivity.isOnlineNow()) ?: DealAssignmentAvailability.None

    /** 開新案打到一半的名字（存在本機）；deals 沒接時也讀得到同一個 key。 */
    fun newDealName(draftId: String): String = deals?.newDealName(draftId) ?: vault.setting(dealNewNameKey(draftId)).orEmpty()

    fun rememberNewDealName(draftId: String, name: String) {
        if (deals != null) {
            deals.rememberNewDealName(draftId, name)
        } else if (name.isBlank()) {
            vault.clearSetting(dealNewNameKey(draftId))
        } else {
            vault.setSetting(dealNewNameKey(draftId), name)
        }
    }

    /** 歸案被拒或斷線：同一個 client_mutation_id 再送一次（雲端有冪等）。 */
    suspend fun retryDealAssignmentNow(clientMutationId: String): DealAssignmentRetry {
        val data = deals ?: return DealAssignmentRetry.GONE
        if (!connectivity.isOnlineNow()) return DealAssignmentRetry.STILL_FAILED
        val action = data.onlineAssignmentById(clientMutationId) ?: return DealAssignmentRetry.GONE
        // 送出前先留補拉記號；成功或被拒都補一次，失敗等重試的這一筆由下面那一條的補拉保住原狀。
        editor.markRefreshNeeded(action.draftId)
        val result = try {
            data.retryOnlineAssignment(clientMutationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            DealAssignmentRetry.STILL_FAILED
        }
        if (result != DealAssignmentRetry.STILL_FAILED) runCatching { editor.refreshPendingDrafts() }
        return result
    }

    /** 放棄一筆被拒的歸案：不再送，畫面回到原本的案子。 */
    fun dismissDealAssignment(clientMutationId: String): Boolean =
        deals?.dismissOnlineAssignment(clientMutationId) != null

    /**
     * 把 4 秒窗已經過了（或復原的反向指令）的歸案送出去；回傳還要等多久。
     * 送出成功或被拒都立刻補拉一次：卡片最後以雲端內容為準。
     */
    suspend fun flushOnlineAssignments(): Long? {
        val data = deals ?: return null
        // 送出前先留補拉記號：送出中被關掉時，重開會以雲端為準，不會只做一半。
        data.dueAssignmentDraftIds().forEach(editor::markRefreshNeeded)
        val result = data.flushOnlineAssignments()
        if (result.refreshDraftIds.isNotEmpty()) {
            result.refreshDraftIds.forEach(editor::markRefreshNeeded)
            runCatching { editor.refreshPendingDrafts() }
        }
        return result.earliestDueInMs
    }

    /**
     * 選了別的品牌的案子：品牌、案子、這一場的待辦與事實一起搬過去。
     * 新動作預設連網才能改（不進離線佇列）：沒網路就回 null，畫面自己說現在連不上。
     */
    /** 用打的字建立新品牌並歸到它；不合格、沒網路、連按與重送都由資料層回同一個答案。 */
    fun createBrandForDraft(draftId: String, rawName: String): NewBrandStart {
        if (!connectivity.isOnlineNow()) return NewBrandStart.Unavailable(NewBrandStart.NO_NETWORK)
        val result = deals?.startNewBrand(draftId, rawName) ?: return NewBrandStart.Failed("現在不能新增品牌")
        if (result is NewBrandStart.Started) {
            val match = vault.draftRow(draftId)?.let { vault.localCallMatch(it.recording_id) }
            if (match != null && match.chosenBrandId != null && match.brandOverrideFrom == null) {
                rememberPendingBrandEdit(result.clientMutationId, match)
                vault.updateLocalCallMatch(match.copy(brandOverrideFrom = match.chosenBrandId))
                bumpCallMatch()
            }
        }
        return result
    }

    fun newBrandDraftName(draftId: String): String = deals?.newBrandDraftName(draftId).orEmpty()

    fun newBrandDraftError(draftId: String): String? = deals?.newBrandDraftError(draftId)

    fun clearNewBrandDraftState() = deals?.clearFailedNewBrands()

    fun assignDraftToDealAcrossBrands(draftId: String, brandId: String, dealId: String): String? {
        if (!connectivity.isOnlineNow()) return null
        val match = vault.draftRow(draftId)?.let { vault.localCallMatch(it.recording_id) }
        val id = deals?.startCrossBrand(draftId, brandId, dealId, allowSameBrand = match != null) ?: return null
        if (match != null && match.chosenBrandId != null && match.chosenBrandId != brandId) {
            rememberPendingBrandEdit(id, match)
            vault.updateLocalCallMatch(match.copy(brandOverrideFrom = match.chosenBrandId)); bumpCallMatch()
        }
        return id
    }

    /**
     * 跨品牌選案失敗（斷線或被拒）：同一個 client_mutation_id、同一個 base 再送一次。
     * 回傳這一次的結果（送成功、還是不通、雲端不收、已被較新的改動取代、已經沒有這一筆），
     * 畫面照它說白話；沒有例外要猜。
     */
    suspend fun retryCrossBrandNow(clientMutationId: String): CrossBrandRetry {
        val result = deals?.retryCrossBrand(clientMutationId) ?: CrossBrandRetry.GONE
        if (result != CrossBrandRetry.STILL_FAILED) {
            runCatching { editor.refreshPendingDrafts() }
            reconcileAllCallMatches()
        }
        return result
    }

    private fun clearCallMatchChoiceFor(action: CrossBrandAssignment) {
        val row = vault.draftRow(action.draftId) ?: return
        val match = vault.localCallMatch(row.recording_id) ?: return
        val snapshot = takePendingBrandEdit(action.clientMutationId)
        if (snapshot != null) {
            vault.updateLocalCallMatch(match.withBrandChoiceOf(snapshot))
            bumpCallMatch()
        } else if (match.chosenBrandId == action.targetBrandId) {
            vault.updateLocalCallMatch(match.copy(chosenBrandId = match.brandOverrideFrom, brandOverrideFrom = null))
            bumpCallMatch()
        } else if (match.brandOverrideFrom != null && match.brandOverrideFrom == match.chosenBrandId) {
            vault.updateLocalCallMatch(match.copy(brandOverrideFrom = null))
            bumpCallMatch()
        }
    }

    /** 這一筆歸案要搬去的品牌與案子：重試成功的快訊照這一筆寫（票 #115）。 */
    fun crossBrandTargetLabel(clientMutationId: String): String =
        deals?.crossBrandActionById(clientMutationId)
            ?.let { destinationLabel(it.targetBrandDisplayName, it.targetDealShortName) }.orEmpty()

    fun dealAssignmentTargetLabel(clientMutationId: String): String =
        deals?.onlineAssignmentById(clientMutationId)?.let { action ->
            destinationLabel(runCatching { vault.draft(action.draftId).brandDisplayName }.getOrDefault(""), action.targetShortName)
        }.orEmpty()

    private fun destinationLabel(brand: String, deal: String): String =
        listOf(brand, deal).filter { it.isNotBlank() }.joinToString("・")

    fun dismissCrossBrand(clientMutationId: String): Boolean {
        val action = deals?.crossBrandActionById(clientMutationId)
        if (deals?.dismissCrossBrand(clientMutationId) != true) return false
        if (action != null) clearCallMatchChoiceFor(action)
        return true
    }

    /**
     * 把 4 秒窗已經過了（或復原的反向指令）的跨品牌選案送出去；回傳還要等多久。
     * 送出成功或被拒都立刻重畫：畫面最後以雲端內容（或原狀＋重試）為準。
     */
    suspend fun flushCrossBrandAssignments(): Long? {
        val result = deals?.flushCrossBrandAssignments()
        runCatching { editor.refreshPendingDrafts() }
        reconcileAllCallMatches()
        return result
    }

    // ---------------------------------------------------------------- 票 #232 通話品牌配對（只存手機）

    fun localCallMatch(recordingId: String): LocalCallMatchRecord? = vault.localCallMatch(recordingId)

    /** 草稿已在本機：先依 #541 套用自動預填（單一交易、冪等），再把單一品牌配對或已選好的品牌收斂成一次 AssignDraftBrand；已在路上不重送。 */
    fun ensureCallMatch(draftId: String) {
        reconcileCallMatch(draftId)
        val row = vault.draftRow(draftId) ?: return
        val draft = vault.draft(draftId) ?: return
        val match = applyCallPrefillAtomically(row.recording_id, draft, isPersonalCall(row.recording_id))
            ?: vault.localCallMatch(row.recording_id) ?: return
        // 票 #541：自動預填的品牌停在「Missy 填的」，不送 AssignDraftBrand 蓋掉雲端 SUGGESTED／#508 自動歸屬。
        if (match.brandAutoPrefilled) return
        val chosen = match.chosenBrandId ?: return
        if (draft.brandId == chosen && draft.brandAssignmentStatus == com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED) return
        val coordinator = deals ?: return
        if (coordinator.crossBrandAction(draftId) != null || coordinator.onlineAssignment(draftId) != null) return
        coordinator.startCrossBrand(draftId, chosen, "", allowSameBrand = true, learnTerms = false)
    }

    private fun confirmedBrandOf(draft: com.toptomcruise.missy.v2.Draft): String? = draft.brandId.takeIf {
        draft.brandAssignmentStatus == com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED && it.isNotBlank()
    }

    private fun reconcileCallMatch(draftId: String) {
        val row = vault.draftRow(draftId) ?: return
        val match = vault.localCallMatch(row.recording_id) ?: return
        val draft = vault.draft(draftId) ?: return
        if (shouldSkipCallReconcile(match, draft)) return
        val brandId = confirmedBrandOf(draft) ?: return
        if (brandId == match.chosenBrandId) return
        reconcileCallMatchWithBrand(match, brandId)
        bumpCallMatch()
    }

    private fun reconcileAllCallMatches() {
        val drafts = vault.allDrafts().mapNotNull { runCatching { vault.draft(it.draft_id) }.getOrNull() }
        var changed = false
        for (match in vault.allLocalCallMatches()) {
            val draft = drafts.firstOrNull { it.recordingId == match.recordingId } ?: continue
            if (shouldSkipCallReconcile(match, draft)) continue
            val brandId = confirmedBrandOf(draft) ?: continue
            if (brandId != match.chosenBrandId) {
                reconcileCallMatchWithBrand(match, brandId)
                changed = true
            }
            if (match.suggestedName != null && match.prefillState == CallPrefillState.NONE) {
                applyCallPrefillAtomically(match.recordingId, draft, isPersonalCall(match.recordingId))
            }
        }
        if (changed) bumpCallMatch()
    }

    /** 選了品牌：走既有 AssignDraftBrand EXISTING_BRAND 的連網規則；override 只改這一通的品牌。 */
    fun pickCallBrand(draftId: String, brandId: String, override: Boolean = false): String? {
        val row = vault.draftRow(draftId) ?: return null
        val match = vault.localCallMatch(row.recording_id) ?: return null
        if (brandId.isBlank() || !connectivity.isOnlineNow()) return null
        if (override && brandId == match.chosenBrandId) return null
        val id = deals?.startCrossBrand(draftId, brandId, "", allowSameBrand = true) ?: return null
        if (override) {
            rememberPendingBrandEdit(id, match)
            vault.updateLocalCallMatch(
                match.copy(
                    brandOverrideFrom = if (match.chosenBrandId != null && match.chosenBrandId != brandId) match.chosenBrandId else match.brandOverrideFrom,
                    brandAutoPrefilled = false,
                    prefillState = if (match.prefillState == CallPrefillState.AUTO_CREATED) CallPrefillState.USER_OVERRIDDEN else match.prefillState,
                ),
            )
            bumpCallMatch()
        }
        return id
    }

    /** 找不到時的內容建議：確認目前的品牌與案子（EXISTING_BRAND），保留案子。 */
    fun confirmSuggestedCallBrand(draftId: String): String? {
        val row = vault.draftRow(draftId) ?: return null
        if (vault.localCallMatch(row.recording_id) == null) return null
        val draft = vault.draft(draftId) ?: return null
        if (draft.brandId.isBlank() || !connectivity.isOnlineNow()) return null
        val dealId = if (draft.assignmentStatus == com.toptomcruise.missy.v2.DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED) draft.dealId else ""
        return deals?.startCrossBrand(
            draftId, draft.brandId, dealId, allowSameBrand = true,
            allowUncachedDeal = dealId.isNotBlank(), dealShortName = draft.dealShortName,
        )
    }

    fun declineRememberCall(draftId: String): Boolean {
        val match = vault.draftRow(draftId)?.let { vault.localCallMatch(it.recording_id) } ?: return false
        if (match.rememberPrompted || match.candidateBrandIds.isNotEmpty()) return false
        vault.updateLocalCallMatch(
            match.copy(rememberPrompted = true, phoneNorm = null, lineNameNorm = null, prefillState = CallPrefillState.USER_DECLINED,
                suggestedName = null, suggestedOptions = emptyList(), candidateContactIds = emptyList()),
        )
        bumpCallMatch()
        return true
    }

    /** 記住走既有 ContactStore 儲存路徑、姓名可空；已記住或已拒絕都不重複建立。 */
    fun rememberCallContact(draftId: String): Contact? {
        val match = vault.draftRow(draftId)?.let { vault.localCallMatch(it.recording_id) } ?: return null
        if (match.rememberPrompted) return match.rememberedContactId?.let(vault::contact)
        val brandId = match.chosenBrandId ?: return null
        if (match.phoneNorm == null && match.lineNameNorm == null) return null
        val origin = if (match.source == CallSource.PHONE_CALL) ContactOrigin.PHONE_REMEMBER else ContactOrigin.LINE_REMEMBER
        val draft = ContactDraft(name = "", brandIds = listOf(brandId), phone = match.phoneNorm, lineName = match.lineNameNorm, origin = origin)
        val contact = when (val result = vault.createContact(draft)) {
            is ContactWriteResult.Saved -> result.contact
            is ContactWriteResult.Existing -> result.contact
            else -> return null
        }
        vault.updateLocalCallMatch(match.copy(rememberPrompted = true, rememberedContactId = contact.id, phoneNorm = null, lineNameNorm = null))
        bumpCallMatch()
        return contact
    }

    /** 補姓名／改名字只更新已記住建立的那一位，其他欄位、品牌與來源保留；有了姓名就照聯絡人上雲的規則走。 */
    suspend fun saveCallContactName(draftId: String, rawName: String): ContactEditResult {
        val match = vault.draftRow(draftId)?.let { vault.localCallMatch(it.recording_id) }
        val contact = match?.rememberedContactId?.let(vault::contact)
        val name = rawName.trim()
        if (contact == null || name.isEmpty()) return ContactEditResult.Failed("")
        val updated = ContactDraft(name, contact.brandIds, contact.phone, contact.companyPhone, contact.phoneExtension,
            contact.lineName, contact.email, contact.company, contact.title, contact.taxId, contact.origin)
        val uploadAutoContact = match.prefillState == CallPrefillState.AUTO_CREATED || match.prefillState == CallPrefillState.USER_CONFIRMED
        val result = saveContactEdit(contact.id, null, updated, vault::updateContact, uploadIfLocal = uploadAutoContact, draftId = draftId)
        if (result is ContactEditResult.Written && result.result is ContactWriteResult.Saved) {
            if (match.prefillState == CallPrefillState.AUTO_CREATED) {
                vault.updateLocalCallMatch(match.copy(prefillState = CallPrefillState.USER_OVERRIDDEN))
            }
            bumpCallMatch()
        }
        return result
    }

    /** 歸案清單要能挑別的品牌的案子：補拉這個帳號所有品牌的案子（失敗就用本機快取）。 */
    suspend fun refreshAllDeals(): Boolean {
        if (deals?.refreshAllDeals() != true) return false
        vault.setSetting(KEY_DEALS_READ, "1")
        _brandListRead.update { it.copy(dealsReady = true) }
        return true
    }

    fun snoozeDeal(draftId: String) {
        if (deals != null) {
            deals.snooze(draftId)
        } else {
            vault.setSetting("deal_snooze:$draftId", com.toptomcruise.missy.v2.data.domain.HomeDraftRules.snoozeUntilMs(clock.nowMs(), zone()).toString())
        }
    }

    fun restoreDeal(draftId: String) {
        if (deals != null) deals.unsnooze(draftId) else vault.clearSetting("deal_snooze:$draftId")
    }

    /** 通知／收據要開詳情前先確認整份可讀；只讀不寫，讀不到就不導覽、不標已讀。 */
    fun canOpenDraft(draftId: String): Boolean = try {
        snapshotDraft(draftId) != null
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logRefreshFailure("draft", draftId, failure)
        false
    }

    fun latestDraftId(): String? = vault.latestDraft()?.draft_id

    /**
     * 點期限提醒進來的那一件：跟著這一列、所有待辦（還有幾件今天到期）與佇列走。
     * 讀不到（那一件已經不在、或本機資料壞掉）就回 null，畫面留在首頁。
     */
    fun due(todoId: String): Flow<DueUi?> = snapshots(
        vault.todoFlow(todoId),
        vault.allTodosFlow(),
        vault.legacyWritesFlow(),
        editor.onlineRevision,
        clockTick,
        online,
        label = "due",
        entityId = todoId,
    ) { snapshotDue(todoId) }.flowOn(Dispatchers.IO)

    /** 開頁前先確認讀得到；讀得到才換畫面，不先跳過去再顯示空白。 */
    fun dueTarget(todoId: String): DueUi? = try {
        snapshotDue(todoId)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        logRefreshFailure("due", todoId, failure)
        null
    }

    private fun snapshotDue(todoId: String): DueUi? {
        // 先讀佇列再讀卡片：回覆的刪除與新期限的寫入在同一個交易，
        // 佇列裡已經沒有回覆時，接著讀到的卡片一定已經是新的，不會拿舊期限標「已改好」。
        val rows = vault.legacyWritesForSyncEntity(todoId)
        val source = vault.todo(todoId) ?: return null
        // 4 秒復原窗與送出中都以使用者的動作為準；被拒時回到原本狀態、只留重試圖示。
        val todo = editor.displayTodo(source)
        val draftId = vault.todoDraftId(todoId) ?: return null
        // 草稿列不在（換帳號留下的舊通知、或雲端收掉了）：這一頁沒有東西可顯示。
        if (draftId.isNotBlank() && vault.draftRow(draftId) == null) return null
        val now = clock.nowMs()
        val today = java.time.Instant.ofEpochMilli(now).atZone(zone()).toLocalDate()
        val dueDate = DueReminder.dueDateOf(todo, zone())
        val sync = todoSync(todoId, rows)
        return DueUi(
            todoId = todo.todoId,
            draftId = draftId,
            text = todo.text,
            dueDate = dueDate?.toString(),
            todayIso = today.toString(),
            state = todo.state,
            startMs = todo.sourceRef.takeIf { it.startMs > 0 }?.startMs,
            quote = todo.sourceRef.excerpt,
            sourceRef = todo.sourceRef.takeIf { it.startMs > 0 },
            sync = sync,
            actions = editor.todoActionAvailability(
                todoId = todoId,
                onlineNow = online.value,
                stopped = sync.stopped,
            ),
            // 跟首頁清單同一個來源；單件頁再去掉自己、只算今天。
            othersDueToday = dueTodos(today, now)
                .filter { it.dueDate == today.toString() && it.todoId != todoId }
                .map { it.todoId },
            // 會不會再響只問提醒規則與已記錄的提醒；權限沒開時不會有聲音，也不寫「再提醒你一次」。
            remindAgain = dueDate != null && notificationsAllowed() &&
                DueReminder.willRemindAgain(todo, vault.dueReminders(), now, zone()),
            revision = todo.revision,
            snoozedUntilMs = if (todo.hasSnoozedUntil()) todo.snoozedUntil.toEpochMs() else null,
            snoozing = TodoSnooze.isSnoozing(todo, now),
        )
    }

    /** 完成這一張待辦，並收掉通知列上這一件那一則。 */
    fun completeTodo(todoId: String): String? {
        val id = todoActionOnline(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE) ?: return null
        cancelPostedReminder(todoId)
        return id
    }

    private fun cancelPostedReminder(todoId: String) {
        val date = vault.todo(todoId)?.let { DueReminder.dueDateOf(it, zone()) } ?: return
        surfaces?.cancelReminder(workspaceId, todoId, date.toString())
    }

    /** D11／E1～E4：正式逐字稿、講者改名、到期日、記住的詞。 */
    fun transcript(recordingId: String): Flow<TranscriptUi> = snapshots(
        vault.sessionFlow(recordingId),
        vault.transcriptLinesFlow(recordingId),
        vault.transcriptMetaFlow(recordingId),
        vault.speakerNamesFlow(recordingId),
        vault.termsFlow(),
        label = "transcript",
        entityId = recordingId,
    ) { snapshotTranscript(recordingId) }

    /** D9：待同步筆數；D8 用 online 判斷。 */
    fun sync(): Flow<SyncUi> = invalidate(vault.legacyWritesFlow(), online).map {
        SyncUi(online.value, vault.legacyWrites().size)
    }.distinctUntilChanged()

    // ---------------------------------------------------------------- 錄音動作（A1～B4）

    /** 真正開新場之前再查一次：有任何尚未結束的場次就先不要開新的。 */
    fun unfinishedRecordingId(): String? {
        recovery.recoverInterrupted()
        return vault.interruptedSession()?.recording_id
    }

    /** 查不到時一律當作「現在不能開新場」，不讓未知狀態放行第二場。 */
    fun canStartNewRecording(): Boolean = runCatching {
        unfinishedRecordingId() == null
    }.getOrDefault(false)

    /**
     * 票 #186 退修：待開始的錄音請求存在本帳號 Vault 的 local_setting，跟其他本機偏好同一套機制；
     * 只放帳號、行程編號與請求編號，不存標題。壞掉就清掉回 null，不開始也不閃退。
     */
    internal fun pendingRecordingStart(): PendingRecordingStart? {
        val raw = runCatching { vault.setting(PENDING_RECORDING_START_KEY) }.getOrNull() ?: return null
        val parsed = PendingRecordingStarts.decode(raw)
        if (parsed == null) runCatching { vault.clearSetting(PENDING_RECORDING_START_KEY) }
        return parsed
    }

    internal fun savePendingRecordingStart(request: PendingRecordingStart) {
        vault.setSetting(PENDING_RECORDING_START_KEY, PendingRecordingStarts.encode(request))
    }

    internal fun clearPendingRecordingStart() {
        runCatching { vault.clearSetting(PENDING_RECORDING_START_KEY) }
    }

    fun startRecording(meetingId: String = "", brandId: String = ""): String {
        val resolvedBrand = brandId.ifBlank { if (meetingId.isNotBlank()) confirmedDealForOccurrence(meetingId)?.brandId.orEmpty() else "" }
        val recordingId = "rec_" + java.util.UUID.randomUUID().toString().replace("-", "")
        // 新的一次開始先把上一次留下的錯誤收掉，畫面才不會帶著舊訊息進新場。
        RecordingRuntime.clearErrorFor(workspaceId)
        RecordingService.start(appContext, recordingId, workspaceId, meetingId, resolvedBrand, 0)
        return recordingId
    }

    /**
     * 助手交接進來的通話（票 #181）：逐段複製、驗 WAV 標頭、登記一場已經結束的錄音，
     * 收下就排進既有分段上傳（跟會議錄音同一條路）。同一份重送只會認回同一場。
     * [open] 由收到廣播的那一側提供（真的路徑是 ContentResolver），所以資料層不必碰 Android URI。
     */
    fun acceptCallHandoff(handoff: Handoff, open: (String) -> java.io.InputStream?): CallHandoffResult =
        acceptCallHandoff(handoff, open, verifiedCallerName = null, verifiedPhoneNumber = null, verifiedLineName = null)

    /**
     * 票 #182：[verifiedCallerName] 只由簽章收件邊界從助手 PR #170 的已核實欄位取來；
     * 第一次成功收下才寫進本帳號的同筆 call_label，已收據的補送不更新也不覆蓋。
     * 票 #233：[verifiedPhoneNumber] 是 PR #171 的已核實號碼，收件時比對本機聯絡人；票 #339 起另存本帳號的通話識別（略過清單用），不上傳。
     */
    fun acceptCallHandoff(
        handoff: Handoff,
        open: (String) -> java.io.InputStream?,
        verifiedCallerName: String?,
        verifiedPhoneNumber: String? = null,
        verifiedLineName: String? = null,
        appCallerName: String? = null,
    ): CallHandoffResult {
        val result = handoffStore().accept(handoff, open, verifiedCallerName, verifiedPhoneNumber, verifiedLineName, appCallerName)
        if (result is CallHandoffResult.Stored && !result.duplicate) {
            ProcessingScheduler.enqueue(appContext, workspaceId, result.recordingId)
        }
        return result
    }

    /** 第二十五段那一種入口：解析層已判定超限，這裡只負責留下永久收據給助手看。 */
    fun rejectCallHandoff(handoffId: String): CallHandoffResult = handoffStore().rejectOversized(handoffId)

    /** 票 #183：本帳號最近一次成功收下的交接時間（毫秒）；只有 STORED 收據算數。 */
    fun latestStoredHandoffAtMs(): Long? = vault.latestStoredHandoffAtMs()

    private fun handoffStore() = CallHandoffStore(
        vault = vault,
        filesDir = appContext.filesDir,
        clock = clock,
        workspaceId = workspaceId,
        deviceId = deviceId(),
        // consent_version 欄位保留；沒有顯示過說明，新收下的通話固定寫 0。
        consentVersion = 0,
        // 裝置層的歸屬：換帳號後重送，乙的金庫看不到甲的收據，仍要知道這一份不是它的。
        ownership = StoredHandoffOwnership(
            appContext.getSharedPreferences("missy_handoff_owners", android.content.Context.MODE_PRIVATE),
        ),
    )

    fun stopRecording() = RecordingService.stop(appContext)

    fun extendRecording() = RecordingService.extend(appContext)

    fun clearRecordingError() = RecordingRuntime.clearErrorFor(workspaceId)

    fun hasMicrophonePermission(): Boolean =
        appContext.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** A4：用目前可寫空間換算還能錄幾分鐘（16 kHz／16-bit／單聲道約 1.92 MB/分）。 */
    fun availableRecordingMinutes(): Int = (storageAvailableBytes() / BYTES_PER_MINUTE).toInt()

    /** B4：中斷後選「接著錄」；同一場沿用 recordingId，段落接在後面。 */
    fun resumeRecording(recordingId: String) {
        // 先把被殺前寫到磁碟的分段補登記，再讓 Service 從已登記的最大段號之後開始。
        recovery.recover(recordingId)
        val session = vault.session(recordingId) ?: return
        RecordingService.start(appContext, recordingId, session.workspace_id, session.meeting_id, session.brand_id, session.consent_version.toInt())
    }

    /**
     * 叫醒時：把沒傳完的場次排回背景佇列。已傳的段不會重傳，已有草稿的也不會再產生一份；
     * 還沒結束的場次不排（使用者要先選接著錄或用這段整理）。
     * [reason] 決定排著的那一個保留還是重排：App 重開保留（不每開一次疊一個），切回與換帳號重排。
     */
    fun resumePendingProcessing(reason: SyncWake) {
        for (session in vault.allSessions()) {
            if (session.ended_at == null) continue
            // 票 #339：略過中的不排；按了「這是業務通話」的照排。
            if (vault.callSkips.isHeld(session.recording_id)) continue
            // 票 #547／#484：刪除記號（含 4 秒復原窗）裡的場次不得排進上傳。
            if (vault.isRecordingDraftDeleted(session.recording_id)) continue
            val phase = vault.processing(session.recording_id)?.phase
            val unfinished = vault.segments(session.recording_id).any { it.state == ProcessingCoordinator.PHASE_LOCAL } ||
                phase == ProcessingCoordinator.PHASE_JUDGING ||
                phase == ProcessingCoordinator.PHASE_UPLOADING ||
                phase == ProcessingCoordinator.PHASE_DRAFTING
            if (!unfinished) continue
            if (reason.keepQueued) {
                ProcessingScheduler.enqueueIfPending(appContext, workspaceId, session.recording_id)
            } else {
                ProcessingScheduler.enqueue(appContext, workspaceId, session.recording_id)
            }
        }
    }

    /** B4：中斷後選「用這段整理」：把未結束場次收尾，排上傳。 */
    fun finishInterrupted(recordingId: String) {
        recovery.recover(recordingId)
        val session = vault.session(recordingId) ?: return
        val segments = vault.segments(recordingId)
        val duration = segments.maxOfOrNull { it.end_ms } ?: 0
        vault.finishSession(recordingId, endedAt = clock.nowMs(), durationMs = duration, segmentCount = segments.size, interruptedAt = null)
        ProcessingScheduler.enqueue(appContext, workspaceId, recordingId)
    }

    // ---------------------------------------------------------------- 處理動作（C3）

    suspend fun retrySegment(recordingId: String, index: Int): SegmentActionOutcome =
        processor.retrySegment(recordingId, index).also {
            if (it == SegmentActionOutcome.Accepted) ProcessingScheduler.enqueue(appContext, workspaceId, recordingId)
        }

    suspend fun skipSegment(recordingId: String, index: Int): SegmentActionOutcome =
        processor.skipSegment(recordingId, index).also {
            if (it == SegmentActionOutcome.Accepted) ProcessingScheduler.enqueue(appContext, workspaceId, recordingId)
        }

    fun retryProcessing(recordingId: String) = ProcessingScheduler.enqueue(appContext, workspaceId, recordingId.also(processor::retryDraft))

    // ---------------------------------------------------------------- 待查、待辦、信稿（D3/D5/D7）

    /**
     * 這一題現在能按哪一種答案。畫面所有入口與 [pendingAnswerOnline] 都只問這一個答案，
     * 包括輸入框裡打的字：空白不能送，跟資料層收不收同一個判斷。
     */
    fun pendingActions(pendingId: String): PendingAnswerAvailability =
        editor.pendingAnswerAvailability(pendingId, onlineNow = connectivity.isOnlineNow())

    /**
     * 票 #109：四種待查回答都走連網送出。沒網路、或這一題還有動作在路上就回 null；
     * 不寫佇列、不動本機卡片，4 秒內復原也什麼都不送。
     */
    fun pendingAnswerOnline(pendingId: String, kind: PendingAnswerKind, text: String = ""): String? =
        editor.startOnlinePendingAnswer(
            pendingId = pendingId,
            kind = kind,
            text = text,
            onlineNow = connectivity.isOnlineNow(),
        )

    fun confirmPendingOnline(pendingId: String): String? =
        editor.startOnlinePendingAnswer(
            pendingId = pendingId,
            kind = PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
            onlineNow = connectivity.isOnlineNow(),
        )

    /** 這一段建議現在能按哪兩個決定；畫面所有入口與 [suggestionDecisionOnline] 都只問這一個答案。 */
    fun suggestionActions(suggestionId: String): SuggestionDecisionAvailability =
        editor.suggestionDecisionAvailability(suggestionId, onlineNow = connectivity.isOnlineNow())

    /**
     * 票 #109：採用與保留原文都走連網送出（一個實體是那一封信）。
     * 沒網路、或這封信還有決定在路上就回 null；不寫佇列、也不先改信稿與建議狀態。
     */
    fun suggestionDecisionOnline(suggestionId: String, kind: SuggestionDecisionKind): String? =
        editor.startOnlineSuggestionDecision(suggestionId, kind, onlineNow = connectivity.isOnlineNow())

    /**
     * 這張待辦現在能做哪些動作。畫面所有入口與 [todoActionOnline] 都只問這一個答案，
     * 不再各自用 online／queuedBusy／stopped 拼一套，才不會出現亮著卻沒有反應的按鈕。
     */
    fun todoActions(todoId: String): TodoActionAvailability =
        editor.todoActionAvailability(
            todoId = todoId,
            onlineNow = connectivity.isOnlineNow(),
            stopped = todoStopped(todoId),
        )

    /**
     * 票 #87／#108：加入、完成、稍後、移除與改期限回覆都走連網送出。
     * 沒有網路、或這張卡還有動作在路上就回 null；不寫佇列、不動本機卡片，4 秒內復原也什麼都不送。
     */
    fun todoActionOnline(
        todoId: String,
        kind: TodoActionKind,
        snoozeUntilMs: Long? = null,
        replyText: String = "",
        removalReason: com.toptomcruise.missy.v2.SuppressionReason? = null,
        text: String = "",
        baseRevision: Long? = null,
    ): String? {
        val id = editor.startOnlineTodoAction(
            todoId = todoId,
            kind = kind,
            snoozeUntilMs = snoozeUntilMs,
            replyText = replyText,
            removalReason = removalReason,
            onlineNow = connectivity.isOnlineNow(),
            stopped = todoStopped(todoId),
            text = text,
            baseRevision = baseRevision,
        ) ?: return null
        // 稍後後仍是已加入，排程器不會收通知：按下去就收掉已經響過的那一則。響過的紀錄留著，復原不重貼。
        if (kind == TodoActionKind.TODO_ACTION_KIND_SNOOZE) cancelPostedReminder(todoId)
        return id
    }

    /** 待辦改到一半的字、原文與打開時版號：斷網或 App 被殺，重開後還在。 */
    fun todoDraftText(todoId: String): String? = editor.todoDraftText(todoId)

    fun todoDraftBaseRevision(todoId: String): Long? = editor.todoDraftBaseRevision(todoId)

    fun todoDraftOriginalText(todoId: String): String? = editor.todoDraftOriginalText(todoId)

    fun setTodoDraftText(todoId: String, text: String, baseRevision: Long, originalText: String) =
        editor.setTodoDraftText(todoId, text, baseRevision, originalText)

    fun rebaseTodoEdit(todoId: String, baseRevision: Long, originalText: String): Pair<Long, String> =
        editor.rebaseTodoEdit(todoId, baseRevision, originalText)

    /** 版本衝突停住的卡要先處理那一筆；其他被拒（例如看不懂期限）不擋新的動作。 */
    private fun todoStopped(todoId: String): Boolean =
        MutationSync.of(vault.legacyWritesForSyncEntity(todoId)).stopped

    /** 這張卡有完成／稍後／移除在等復原、送出中或等重試：不能再排第二個動作。 */
    fun hasPendingOnlineTodo(todoId: String): Boolean = editor.hasOnlineTodoAction(todoId)

    /** 這一筆連網動作還在（等復原、送出中或等重試）。 */
    fun hasOnlineTodoAction(clientMutationId: String): Boolean = editor.onlineTodoActionById(clientMutationId) != null

    /** 4 秒復原窗內點刪卡原因：附在同一筆還沒送出的刪除上，跟著它一起送。 */
    fun setTodoRemovalReason(
        clientMutationId: String,
        reason: com.toptomcruise.missy.v2.SuppressionReason,
    ): Boolean = editor.setOnlineTodoRemovalReason(clientMutationId, reason)

    /**
     * 這一筆現在按「再送一次」會不會收下（票 #109 退修第 1 輪第 6 項）。
     * 連網送出的動作（待辦、待查、建議、跨品牌選案）沒有佇列列：斷網時直接回 Failed，畫面就不能亮著。
     * 舊佇列的列只是重排：斷網也收，連線後由 Worker 送。
     */
    fun canRetryRejected(clientMutationId: String): Boolean {
        if (editor.isOnlineAction(clientMutationId)) return connectivity.isOnlineNow()
        if (deals?.isCrossBrandRetry(clientMutationId) == true) return connectivity.isOnlineNow()
        if (deals?.isAssignmentRetry(clientMutationId) == true) return connectivity.isOnlineNow()
        if (deals?.onlineFactActionById(clientMutationId)?.phase == OnlineActionPhase.FAILED) {
            return connectivity.isOnlineNow()
        }
        return vault.legacyWrite(clientMutationId)?.status == LegacyWriteStatus.REJECTED
    }

    /** 重試並等結果（背景工作、測試與畫面共用）。被拒的那一筆失敗後再補拉一次雲端內容。 */
    suspend fun retryOnlineTodoNow(clientMutationId: String): Boolean {
        if (!connectivity.isOnlineNow()) return false
        val action = editor.onlineTodoActionById(clientMutationId) ?: return false
        val sent = try {
            editor.retryOnlineTodoAction(clientMutationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!sent) {
            // 重試後仍是同一個拒絕時那一筆已經收掉：記號還在就補拉一次（雲端有回應遺失的可能）。
            // 快照帶來的別場待辦本機沒有那份草稿：不標補拉，也不去抓別場草稿。
            val latest = editor.onlineTodoActionById(clientMutationId)
            val draftId = latest?.draftId ?: action.draftId
            if ((latest == null || latest.needsRefresh) && vault.draftRow(draftId) != null) {
                editor.markRefreshNeeded(draftId)
                runCatching { editor.refreshPendingDrafts() }
            }
        }
        return sent
    }

    /**
     * 把 4 秒窗已經過了的連網動作送出去，回傳還要等多久（null＝沒有等復原的）。
     * 送出成功或被拒都立刻補拉一次：卡片最後以雲端內容為準。
     */
    private val flushing = Mutex()

    /** 票 #431／#444：「今天先追」與「近期有機會」。 */
    suspend fun flushBriefActions(): Long? = deals?.brief?.flush(); suspend fun flushImportOpportunityActions(): Long? = deals?.opportunities?.flush()

    /**
     * 送出復原窗已過的所有連網動作，回傳下一筆還要幾毫秒（null＝沒有在等的）。
     * App 內計時與背景工作共用這一個；一次只有一邊在送，後到的等它送完才回報（背景工作因此撐住程序）。
     * 新的連網動作要在這裡加一行（`OnlineActionFailureRuleTest` 守著）。
     */
    suspend fun flushOnlineActions(): Long? = flushing.withLock {
        listOfNotNull(
            flushOnlineTodoActions(),
            flushOnlineDecisions(),
            flushOnlineLetterActions(),
            flushCrossBrandAssignments(),
            flushOnlineAssignments(),
            flushOnlineFactActions(),
            flushStatusUpdateApplies(),
            flushBriefActions(), flushImportOpportunityActions(),
        ).minOrNull()
    }

    /**
     * App 從前景退到背景（票 #364）：還在 4 秒復原窗的動作不等了，現在送一次。
     * 回傳那幾筆的 id（畫面把它們的「復原」收掉）。不加背景排程、不寫佇列；
     * 送不出去照各自的規則回原狀、留重試。只在 App 內試送這條路上做，同一筆由引擎保證只送一次。
     */
    fun leaveApp(): Set<String> {
        val deletes = contactCloud.deletes.expireUndoWindows()
        val online = editor.expireUndoWindows() + deals?.expireUndoWindows().orEmpty()
        val signedInHere = { auth.state.value.signedIn && auth.state.value.workspaceId == workspaceId }
        // 兩條分開：刪聯絡人不必排在其他動作與它們的補拉後面。
        if (deletes.isNotEmpty()) {
            scope.launch(Dispatchers.IO) { if (signedInHere()) sendOnLeave { flushContactDeletes() } }
        }
        if (online.isNotEmpty() || editor.hasQueuedLetterEdits) {
            scope.launch(Dispatchers.IO) {
                if (!signedInHere()) return@launch
                sendOnLeave {
                    // 排在上一筆後面的改字要等上一筆送完才排得上，排上當下就到期：再送一輪。
                    var rounds = 0
                    while (flushOnlineActions() == 0L && rounds++ < MAX_LEAVE_ROUNDS) Unit
                }
            }
        }
        return (deletes + online).toSet()
    }

    private suspend fun sendOnLeave(send: suspend () -> Unit) {
        try {
            send()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // 登入失效之類：那一筆已由各自的送出路徑停在失敗，這裡不重打。
        }
    }

    suspend fun flushOnlineTodoActions(): Long? {
        val result = editor.flushOnlineTodoActions()
        if (result.applied.any { it.reopen || vault.todo(it.todoId)?.hasAsk() == true }) refreshTodoAsks() // 票 #543：結果文字跟雲端拿
        // 成功：卡片最後以雲端內容為準（含同一刻別台也改的欄位）。
        // 被拒（版本衝突、找不到、其他非網路原因）：回原狀態後也補一次。
        // 斷線或 5xx 不補：畫面要停在原狀態與重試圖示，不能拿回應遺失的那一筆冒充完成。
        if (result.refreshDraftIds.isNotEmpty()) {
            result.refreshDraftIds.forEach(editor::markRefreshNeeded)
            runCatching { editor.refreshPendingDrafts() }
        }
        return result.earliestDueInMs
    }

    /**
     * 票 #109：待查回答與建議決定的 4 秒窗過了就送；成功或被拒都立刻補拉一次。
     * 回傳還要等多久（null＝沒有等復原的）。
     */
    suspend fun flushOnlineDecisions(): Long? {
        val result = editor.flushOnlineDecisions()
        if (result.refreshDraftIds.isNotEmpty()) {
            result.refreshDraftIds.forEach(editor::markRefreshNeeded)
            runCatching { editor.refreshPendingDrafts() }
        }
        return result.earliestDueInMs
    }

    /**
     * 這封信現在能不能改：畫面所有入口與 [letterActionOnline] 都只問這一個答案，
     * 才不會出現「亮著但按了沒反應」。
     */
    fun letterActions(letterId: String): LetterActionAvailability =
        editor.letterActionAvailability(letterId, connectivity.isOnlineNow())

    /**
     * 票 #110：改字與附件都走連網送出。沒有網路、或這封信還有動作在路上就回 null；
     * 不寫佇列、不動本機信稿，4 秒內復原也什麼都不送。
     */
    fun letterActionOnline(
        letterId: String,
        kind: LetterActionKind,
        text: String = "",
        recipients: List<Recipient> = emptyList(),
        paragraphIndex: Int = 0,
        attachmentId: String = "",
        fileName: String = "",
        sizeBytes: Long = 0,
    ): String? = editor.startOnlineLetterAction(
        letterId = letterId,
        kind = kind,
        text = text,
        recipients = recipients,
        paragraphIndex = paragraphIndex,
        attachmentId = attachmentId,
        fileName = fileName,
        sizeBytes = sizeBytes,
        onlineNow = connectivity.isOnlineNow(),
    )

    /** 這封信上一筆還沒送完：這次改字排在它後面（票 #356）。沒網路或根本沒有上一筆回 false。 */
    fun queueLetterEdit(letterId: String, kind: LetterActionKind, text: String, recipients: List<Recipient>): Boolean =
        editor.queueLetterEdit(letterId, kind, text, recipients, connectivity.isOnlineNow())

    /** 這一筆信稿動作還在（等復原、送出中或等重試）。 */
    fun hasOnlineLetterAction(clientMutationId: String): Boolean = editor.onlineLetterActionById(clientMutationId) != null

    /** 重試並等結果（畫面與背景工作共用）；失敗後依那一筆的記號補拉雲端內容。 */
    suspend fun retryOnlineLetterNow(clientMutationId: String): Boolean {
        if (!connectivity.isOnlineNow()) return false
        val action = editor.onlineLetterActionById(clientMutationId) ?: return false
        val sent = try {
            editor.retryOnlineLetterAction(clientMutationId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        if (!sent) {
            // 重試後仍是同一個拒絕時那一筆已經收掉：記號還在就補拉一次。
            val latest = editor.onlineLetterActionById(clientMutationId)
            if (latest == null || latest.needsRefresh) {
                editor.markRefreshNeeded(latest?.draftId ?: action.draftId)
                runCatching { editor.refreshPendingDrafts() }
            }
        }
        return sent
    }

    /**
     * 把 4 秒窗已經過了的信稿動作送出去，回傳還要等多久（null＝沒有等復原的）。
     * 送出成功或被拒都立刻補拉一次：信稿最後以雲端內容為準（別台改的別欄一起留下）。
     */
    suspend fun flushOnlineLetterActions(): Long? {
        val result = editor.flushOnlineLetterActions()
        if (result.refreshDraftIds.isNotEmpty()) {
            result.refreshDraftIds.forEach(editor::markRefreshNeeded)
            runCatching { editor.refreshPendingDrafts() }
        }
        // 補拉完才接著送排隊的改字，版號才是新的。
        return editor.startQueuedLetterEdits(connectivity.isOnlineNow())
    }

    /** 打字留本機：改到一半斷網或 App 被殺，重開後打的字還在。 */
    fun letterDraftText(letterId: String, field: LetterField): String? = editor.letterDraftText(letterId, field)

    fun setLetterDraftText(letterId: String, field: LetterField, text: String) = editor.setLetterDraftText(letterId, field, text)

    /** 這一版本機稿按過復原：編輯框當它不存在。 */
    fun letterDraftUndone(letterId: String, field: LetterField): Boolean = editor.letterDraftUndone(letterId, field)

    fun clearLetterDraftText(letterId: String, field: LetterField) = editor.clearLetterDraftText(letterId, field)

    fun discardLetterDraftText(letterId: String, field: LetterField) = editor.discardUnchangedLetterDraft(letterId, field)

    /** 路上的改寫請求。 */
    val rewrites get() = editor.rewrites

    /** 「請 Missy 改」：雲端回建議後存在本機，畫面照存下的建議顯示。 */
    suspend fun rewrite(letterId: String, field: LetterField, paragraphIndex: Int, ask: String): Suggestion? {
        val suggestion = editor.rewrite(letterId, field, paragraphIndex, ask) ?: return null
        // 雲端改的是比手機新的那一版（別處改過、還沒拉到）：補拉一次，不然怎麼重新改寫都對不上。
        if ((vault.letter(letterId)?.revision ?: 0) < suggestion.baseRevision) {
            vault.letterDraftId(letterId)?.let { draftId ->
                editor.markRefreshNeeded(draftId)
                runCatching { editor.refreshPendingDrafts() }
            }
        }
        return suggestion
    }

    /** 4 秒內按復原：整筆不送；超過就回 false，畫面只要重畫即可。 */
    fun undo(clientMutationId: String): Boolean {
        // 跨品牌選案只存在記憶體：4 秒內收掉，或送出後送反向指令。
        val cross = deals?.crossBrandActionById(clientMutationId)
        if (deals?.undoCrossBrand(clientMutationId) == true) {
            if (cross != null && deals.crossBrandAction(cross.draftId) == null) clearCallMatchChoiceFor(cross)
            return true
        }
        if (deals?.brief?.undo(clientMutationId) == true || deals?.opportunities?.undo(clientMutationId) == true) return true
        // 歸案的確認／改選／開新案：4 秒內收掉，還沒送出的東西什麼都不送。
        if (deals?.undoOnlineAssignment(clientMutationId) == true) return true
        // 復原後補拉記號可能還在（剛才的補拉被這一筆擋下）：收回來就立刻補一次。
        editor.onlineTodoActionById(clientMutationId)?.let { action ->
            if (editor.undoOnlineTodoAction(clientMutationId)) {
                pullIfMarked(action.draftId)
                return true
            }
        }
        editor.onlinePendingAnswer(clientMutationId)?.let { action ->
            if (editor.undoOnlinePendingAnswer(clientMutationId)) {
                pullIfMarked(action.draftId)
                return true
            }
        }
        editor.onlineSuggestionDecision(clientMutationId)?.let { action ->
            if (editor.undoOnlineSuggestionDecision(clientMutationId)) {
                pullIfMarked(action.draftId)
                return true
            }
        }
        editor.onlineLetterActionById(clientMutationId)?.let { action ->
            if (editor.undoOnlineLetterAction(clientMutationId)) {
                pullIfMarked(action.draftId)
                return true
            }
        }
        // 升級前留在佇列的舊列已經沒有「4 秒內復原」這條路（復原窗只給連網動作）；
        // 那一筆還在佇列就代表它會照原順序送出去。
        return false
    }

    /**
     * B：被拒絕的變更先補拉已確認內容，再換新 id 重送。
     * Retried 代表舊 id 已作廢（`DraftEditor.retry` 一定換新 id），帶著新 id 與它送出的 base；
     * NotRejected 代表按下去時那一筆已經不是被拒絕、id 沒有換；
     * Failed 代表補拉或重排失敗，維持停住。
     */
    suspend fun retryRejected(clientMutationId: String): RetryOutcome = withContext(Dispatchers.IO) {
        // 連網送出的動作沒有佇列列：直接重試那一筆（回覆的 4xx／衝突由資料層換新 id 與 base）。
        val online = editor.onlineTodoActionById(clientMutationId)
        if (online != null) {
            if (!connectivity.isOnlineNow()) return@withContext RetryOutcome.Failed
            retryOnlineTodoNow(clientMutationId)
            val after = editor.onlineTodoAction(online.todoId)
            return@withContext if (after == null || after.clientMutationId != clientMutationId) {
                RetryOutcome.Retried(clientMutationId, null)
            } else {
                // 還是同一個拒絕（例如又碰撞一次）：留在原地讓使用者再按一次或放棄。
                RetryOutcome.NotRejected
            }
        }
        // 待查回答：同一個 client_mutation_id 再送一次（回應遺失也不會生效兩次）。
        editor.onlinePendingAnswer(clientMutationId)?.let { pending ->
            if (!connectivity.isOnlineNow()) return@withContext RetryOutcome.Failed
            editor.retryOnlinePendingAnswer(clientMutationId)
            val after = editor.onlinePendingAnswerFor(pending.pendingId)
            return@withContext if (after == null || after.clientMutationId != clientMutationId) {
                RetryOutcome.Retried(clientMutationId, null)
            } else {
                RetryOutcome.NotRejected
            }
        }
        // 建議決定：雲端已經有冪等，同一個 id 重送只會拿回同一張回執。
        editor.onlineSuggestionDecision(clientMutationId)?.let { decision ->
            if (!connectivity.isOnlineNow()) return@withContext RetryOutcome.Failed
            editor.retryOnlineSuggestionDecision(clientMutationId)
            val after = editor.onlineSuggestionDecisionFor(decision.letterId)
            return@withContext if (after == null || after.clientMutationId != clientMutationId) {
                RetryOutcome.Retried(clientMutationId, null)
            } else {
                RetryOutcome.NotRejected
            }
        }
        val letterSending = editor.onlineLetterActionById(clientMutationId)
        if (letterSending != null) {
            if (!connectivity.isOnlineNow()) return@withContext RetryOutcome.Failed
            retryOnlineLetterNow(clientMutationId)
            val after = editor.onlineLetterAction(letterSending.letterId)
            return@withContext if (after == null || after.clientMutationId != clientMutationId) {
                RetryOutcome.Retried(clientMutationId, null)
            } else {
                // 還是同一個拒絕（例如又碰撞一次）：留在原地讓使用者再按一次或放棄。
                RetryOutcome.NotRejected
            }
        }
        val before = vault.legacyWrite(clientMutationId) ?: return@withContext RetryOutcome.NotRejected
        if (before.status != LegacyWriteStatus.REJECTED) return@withContext RetryOutcome.NotRejected
        val queued = editor.retryWithBase(clientMutationId)
        if (queued != null) return@withContext RetryOutcome.Retried(queued.clientMutationId, queued.baseRevision)
        val after = vault.legacyWrite(clientMutationId)
        if (after == null || after.status != LegacyWriteStatus.REJECTED) RetryOutcome.NotRejected else RetryOutcome.Failed
    }

    /** B：放弃被拒絕的變更，回到雲端版本；回 false 代表那一筆已不在佇列。 */
    fun discardRejected(clientMutationId: String): Boolean {
        // 連網送出的動作不在佇列：丢掉那一筆（回覆連同它的原文紀錄），再補一次雲端內容。
        val online = editor.discardOnlineTodoAction(clientMutationId)
        if (online != null) {
            if (online.kind == TodoActionKind.TODO_ACTION_KIND_REPLY) replies.update { it - online.todoId }
            // 卡片剛才套著那一筆的目標狀態（加入），或改內容可能是回應遺失才被拒：丟掉它就要把雲端內容再拉回來一次。
            // 快照帶來的別場待辦本機沒有那份草稿：只要丟掉記憶體那一筆，畫面就回到快照原狀。
            if ((online.targetState != null ||
                    online.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT) &&
                vault.draftRow(online.draftId) != null
            ) {
                editor.markRefreshNeeded(online.draftId)
                pullIfMarked(online.draftId)
            }
            return true
        }
        // 被拒的待查回答／建議決定也不在佇列：丟掉那一筆，再把雲端最新內容拉回來。
        editor.discardOnlinePendingAnswer(clientMutationId)?.let { pending ->
            editor.markRefreshNeeded(pending.draftId)
            pullIfMarked(pending.draftId)
            return true
        }
        editor.discardOnlineSuggestionDecision(clientMutationId)?.let { decision ->
            editor.markRefreshNeeded(decision.draftId)
            pullIfMarked(decision.draftId)
            return true
        }
        // 信稿的連網動作也不在佇列：丟掉那一筆；本機稿只清屬於那一筆的版本，
        // 之後在同一欄打的新字要留著（不然「放棄修改」會把新的輸入一起吃掉）。
        val letterGone = editor.discardOnlineLetterAction(clientMutationId)
        if (letterGone != null) {
            if (letterGone.needsRefresh) editor.markRefreshNeeded(letterGone.draftId)
            pullIfMarked(letterGone.draftId)
            return true
        }
        // 放棄會把這張卡還沒送出的列全部丟掉，所以整件待辦的紀錄一起收起來。
        val entity = vault.legacyWrite(clientMutationId)?.let { vault.syncEntityId(it) }
        val draftId = editor.discard(clientMutationId) ?: return false
        if (entity != null) replies.update { it - entity }
        // 回到 preimage 後立刻補拉雲端版本；失敗留記號，下次開草稿再補。
        pullIfMarked(draftId)
        return true
    }

    /**
     * 這一筆改動實際用的 base：送出前佇列最舊那筆的 preimage 版號，也就是已確認內容的版本。
     * 改期限要知道「雲端回的版號是不是正好是這一次送的下一版」，才不會把別台的版本說成 Missy 讀成。
     */
    /** 這一筆還在佇列上（等待中或被拒絕）；沒有了代表已經有結果，或已被放棄。 */
    fun isMutationQueued(clientMutationId: String): Boolean = vault.legacyWrite(clientMutationId) != null

    /**
     * 改期限區現在該顯示什麼：先看佇列那一筆回覆；佇列沒有了，就只認「雲端真的收下了那一筆」與卡片版號。
     * 全程只讀資料層（佇列、preimage 版號、回執、卡片版號），畫面快照不參與。
     */
    fun dueReplyState(todoId: String): DueReplyState {
        // 連網送出的回覆只存在記憶體：等復原、送出中都是等待，被拒就是被拒；
        // 這一筆沒有了（送完或被放棄）才回頭看佇列舊列與回執。
        val online = editor.onlineTodoAction(todoId)
        if (online != null && online.kind == TodoActionKind.TODO_ACTION_KIND_REPLY) {
            return if (online.phase == OnlineTodoPhase.FAILED) {
                DueReplyState.Rejected(
                    online.replyText,
                    online.rejection ?: MutationRejection.OTHER,
                    online.clientMutationId,
                )
            } else {
                DueReplyState.Waiting(online.replyText)
            }
        }
        val reply = vault.legacyWritesForSyncEntity(todoId)
            .lastOrNull { it.route == MutationRoute.TODO_ACTION && it.todoActionKind() == TodoActionKind.TODO_ACTION_KIND_REPLY }
        if (reply != null) {
            val text = reply.replyText() ?: return DueReplyState.None
            return if (reply.status == LegacyWriteStatus.REJECTED) {
                DueReplyState.Rejected(text, MutationRejection.of(reply.lastError), reply.clientMutationId)
            } else {
                DueReplyState.Waiting(text)
            }
        }
        // 佇列上沒有這一筆了：只認資料層記下的那一筆回執與卡片版號。
        val record = replies.value[todoId] ?: return DueReplyState.None
        val revision = todoRevision(todoId) ?: return DueReplyState.None
        // 回執跟刪列在同一個交易、而且在刪列之前寫：列沒了卻沒有回執，代表這一筆不是被雲端收下的
        // （被後面的修改取代、或使用者復原掉）。這時候不能再標成等待——那會讓畫面永遠卡住。
        val applied = record.appliedRevision ?: return DueReplyState.None
        return when {
            // 回執同一版：雲端收下了但內容沒換，不能說讀懂了，回一般顯示。
            !record.advanced -> DueReplyState.Settled(record.text, confirmed = false)
            // 卡片版號正好是回執那一版：這一筆真的讓卡片前進一版，就是已改好。
            revision == applied -> DueReplyState.Settled(record.text, confirmed = true)
            // 卡片已經越過回執那一版（別台或補拉先改了）：這不是這次改期限改成的。
            revision > applied -> DueReplyState.Settled(record.text, confirmed = false)
            // 套用那一筆的交易還沒寫完（讀到半套）：再等等。
            else -> DueReplyState.Waiting(record.text)
        }
    }

    /**
     * 這一頁送出（或看到）的那一筆改期限回覆。以待辦 id 為鍵：A 的重試收尾碰不到 B 的紀錄。
     * 只在記憶體；App 重啟後由收下的回執重建（回執本身帶原文），任何變更都推一次 [dueReplies]。
     */
    data class ReplyRecord(
        val todoId: String,
        val text: String,
        val clientMutationId: String,
        val appliedRevision: Long? = null,
        val advanced: Boolean = false,
    )

    private val replies = MutableStateFlow<Map<String, ReplyRecord>>(emptyMap())

    /** 改期限回覆的紀錄（可觀察）：畫面訂閱它，收到就重算一次，不必等下一張快照。 */
    val dueReplies: StateFlow<Map<String, ReplyRecord>> = replies.asStateFlow()

    init {
        editor.onNamesPending = NameFollowUp(scope, editor) { auth.state.value.signedIn && auth.state.value.workspaceId == workspaceId }::watch // 票 #575
        // 4 秒到時 App 內直接試送（票 #98、#106）：系統排程要有網路才醒。
        val inApp = InAppFlush(
            scope,
            { auth.state.value.signedIn && auth.state.value.workspaceId == workspaceId },
            ::flushOnlineActions,
        )
        editor.onScheduled = inApp::schedule
        deals?.onScheduled = inApp::schedule
        wireTermLearning()
        calendarCoordinator.onCalendarApplied = { armedRecording.reschedule(clock.nowMs()) }; calendarCoordinator.onCalendarChanged = { prev, curr -> scope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { watches.onCalendarChanged(prev, curr) } } }
        // 重試換了新 id 就在排進佇列時記下（送出之前）：之後的回執一定對得到這一筆。
        editor.onReplyQueued = { entityId, clientMutationId, text ->
            rememberReply(ReplyRecord(entityId, text, clientMutationId))
        }
        // 回執在刪列的同一個交易內回報：這裡只寫記憶體並通知，不碰網路，
        // 所以補拉失敗或 Worker 被取消都不會讓畫面卡在等待。
        editor.onReplyApplied = { applied ->
            replies.update { current ->
                val record = current[applied.entityId]
                // 有紀錄但在等別一筆：這是被取代的舊回執，不能蓋掉。
                if (record != null && record.clientMutationId != applied.clientMutationId) {
                    current
                } else {
                    // 沒有紀錄（App 重開後佇列才送完）也照回執記下，畫面才看得到已改好。
                    current + (
                        applied.entityId to ReplyRecord(
                            todoId = applied.entityId,
                            text = record?.text ?: applied.text,
                            clientMutationId = applied.clientMutationId,
                            appliedRevision = applied.revision,
                            advanced = applied.advanced,
                        )
                        )
                }
            }
        }
    }

    private fun rememberReply(record: ReplyRecord) {
        replies.update { current -> if (current[record.todoId] == record) current else current + (record.todoId to record) }
    }

    private fun LegacyWrite.replyText(): String? = runCatching {
        TodoAction.newBuilder().also { ProtoJson.parseInto(bodyJson, it) }.build()
    }.getOrNull()?.takeIf { it.kind == TodoActionKind.TODO_ACTION_KIND_REPLY }?.replyText

    /** 這張待辦還有等著送出或被拒絕的修改：同一張卡一次只讓一筆改動上路。 */
    fun hasUnsyncedTodoMutation(todoId: String): Boolean = vault.legacyWritesForSyncEntity(todoId).isNotEmpty()

    /** 這張待辦已有非 REPLY（稍後／移除／完成等狀態動作）還沒送出：不能再插一筆 REPLY 排在它後面。 */
    fun hasUnsyncedNonReplyTodoMutation(todoId: String): Boolean =
        vault.legacyWritesForSyncEntity(todoId).any { row ->
            row.route == MutationRoute.TODO_ACTION && row.todoActionKind() != TodoActionKind.TODO_ACTION_KIND_REPLY
        }

    /** 這張待辦現在的本機版號：回覆離開佇列後，用同一次讀到的最新版判斷是不是自己那一版。 */
    fun todoRevision(todoId: String): Long? = vault.todo(todoId)?.revision

    /** 記號還在、這份草稿沒有等待中的列：立刻補拉一次（復原、放棄共用）。 */
    private fun pullIfMarked(draftId: String) {
        scope.launch(Dispatchers.IO) { runCatching { editor.refreshIfMarkedAndIdle(draftId) } }
    }

    suspend fun refreshDraft(draftId: String) = editor.refresh(draftId)

    fun markDraftRead(draftId: String) {
        val readAt = java.time.Instant.ofEpochMilli(clock.nowMs()).toString()
        vault.markDraftRead(draftId, readAt)
    }

    // ---------------------------------------------------------------- 逐字稿與記住的詞（D11）

    fun editTranscriptLine(recordingId: String, ordinal: Int, text: String) =
        vault.editTranscriptLine(recordingId, ordinal, text)

    fun renameSpeaker(recordingId: String, speakerLabel: String, displayName: String) =
        vault.renameSpeaker(recordingId, speakerLabel, displayName)

    /**
     * 記住的詞上限沿用 v0：1,000 個，滿了就先不記住、只改這次（回 null）。
     * 回傳的動作把這個聽錯字還原成按下前的寫法，原本沒有就刪掉。
     */
    fun rememberTerm(original: String, replacement: String): (() -> Unit)? {
        if (original.isBlank() || replacement.isBlank()) return null
        val key = original.trim()
        val terms = vault.rememberedTerms()
        if (terms.size >= MAX_TERMS) return null
        val before = terms.firstOrNull { it.original == key }?.replacement
        termLearning.release(key)
        vault.rememberTerm(key, replacement)
        return { if (before == null) vault.forgetTerm(key) else vault.rememberTerm(key, before) }
    }

    fun forgetTerm(original: String) {
        termLearning.release(original)
        vault.forgetTerm(original)
    }

    fun rememberedWords(): Flow<Set<String>> =
        vault.termsFlow().map { rows -> rows.mapTo(HashSet()) { it.replacement.trim() } }

    // ---------------------------------------------------------------- 來源面板（E1～E4）

    fun sourcePanel(ref: LocalSourceRef): SourcePanelUi {
        val session = vault.session(ref.recordingId)
        val segment = vault.segments(ref.recordingId).firstOrNull { it.local_digest == ref.localDigest }
        val audioExists = segment != null && segment.audio_removed == 0L && File(segment.file_path).isFile
        val transcriptLines = vault.transcriptLines(ref.recordingId)
        val transcriptExists = transcriptLines.isNotEmpty()
        val resolved = SourcePanel.resolve(
            ref = ref,
            currentDeviceId = deviceId(),
            audioExists = audioExists,
            transcriptExists = transcriptExists,
            audioExpiresAtMs = session?.audio_expires_at,
            transcriptExpiresAtMs = session?.transcript_expires_at,
            nowMs = clock.nowMs(),
        )
        val localLine = transcriptLines.firstOrNull { ref.startMs >= it.start_ms && ref.startMs < it.end_ms }
        return SourcePanelUi(
            availability = resolved.availability,
            // 原話以手機上的逐字稿為準；雲端摘錄只在本地找不到對應句子時墊著用。
            excerpt = localLine?.text?.takeIf { it.isNotBlank() } ?: resolved.excerpt,
            expiresAtMs = resolved.expiresAtMs,
            audioPath = if (resolved.availability == SourceAvailability.SOURCE_AVAILABILITY_LOCAL_AUDIO) segment?.file_path else null,
            segmentStartMs = segment?.start_ms ?: 0,
            segmentEndMs = segment?.end_ms ?: 0,
        )
    }

    // ---------------------------------------------------------------- 下一場卡（A1）

    /**
     * 首頁「下一場」只從手機行事曆快照與目前的時鐘／時區算（票 #186）：
     * - 未允許、沒勾任何行事曆、沒有快照→ Absent（C3），不說今天沒有。
     * - 重讀失敗沿用上次成功快照；挑不到可顯示的下一場時也是 Absent，不把失敗寫成 C2。
     * - 已允許且有勾選、快照可用但今天沒有下一場→ None（C2）。
     */
    private fun nextEventUi(nowMs: Long): NextEventUi {
        val state = calendarCoordinator.homeState()
        val settings = state.settings
        if (!settings.allowed || settings.selectedCount == 0) return NextEventUi.Absent
        val snapshot = state.snapshot ?: return NextEventUi.Absent
        val nowZone = zone()
        val event = NextEventRules.select(snapshot.events, nowMs, nowZone)
            ?: return when {
                // 冷啟讀回舊快照、還沒真的讀完：先骨架，不能先寫「今天沒有下一場了」。
                !state.ready -> NextEventUi.Loading
                settings.readFailed -> NextEventUi.Absent
                else -> NextEventUi.None
            }
        val calendarName = settings.calendars.firstOrNull { it.id == event.calendarId }?.displayName ?: "行事曆"
        return NextEventUi.Present(
            occurrenceKey = event.occurrenceKey(),
            title = event.title,
            startMs = event.startMs,
            endMs = event.endMs,
            timeLabel = NextEventFormat.timeLabel(event.startMs, event.endMs, nowZone),
            countdownLabel = NextEventFormat.countdown(event.startMs, nowMs),
            startClock = NextEventFormat.startClock(event.startMs, nowZone),
            calendarName = calendarName,
            updated = state.updatedNext == event.occurrenceKey(), dealLabel = confirmedDealForEvent(event)?.let { com.toptomcruise.missy.v2.designsystem.metaLine(listOf(it.brandName, it.dealName)).ifBlank { null } },
        )
    }

    // ---------------------------------------------------------------- 快照

    private fun RecordingRuntime.Live.toUi(error: String?) = RecordingUi(
        recordingId = recordingId,
        startedAtMs = startedAtMs,
        elapsedMs = elapsedMs,
        segmentsSaved = segmentsSaved,
        silencedSinceMs = silencedSinceMs,
        levels = levels,
        autoStopAtMs = autoStopAtMs,
        error = error,
    )

    private fun snapshotHome(): HomeUi {
        val nowMs = clock.nowMs()
        vault.expirePrivateDeletions(nowMs)
        val sessions = vault.allSessions()
        // 錄音槽先從場次獨立算，不經過任何草稿 payload。
        val live = RecordingRuntime.live.value?.takeIf { it.workspaceId == workspaceId }
        val capturing = RecorderState.capturingFor(workspaceId)
        val openSession = sessions.firstOrNull { it.ended_at == null }
        val interrupted = openSession
            ?.takeIf { !capturing && live == null }
            ?.let {
                InterruptedUi(
                    recordingId = it.recording_id,
                    savedDurationMs = vault.segments(it.recording_id).maxOfOrNull { segment -> segment.end_ms } ?: 0,
                    segmentsSaved = vault.segments(it.recording_id).size,
                    interruptedAtMs = it.interrupted_at ?: it.started_at,
                )
            }

        val drafts = vault.allDrafts()
        val settings = vault.settings()
        val sessionByRecording = sessions.associateBy { it.recording_id }
        val draftByRecording = drafts.groupBy { it.recording_id }.mapValues { it.value.first() }
        // 一份草稿的壞資料（待辦、信稿、待查）只讓那一份消失，不終止整條首頁資料流；
        // 原始 row 不動，修好或重新同步後下一次快照就會回來。
        val cards = drafts.mapNotNull { row ->
            runCatching { card(row, sessionByRecording[row.recording_id]?.started_at, settings, nowMs) }.getOrNull()
        }
        val byId = cards.associateBy { it.draftId }
        val buckets = HomeDraftRules.buckets(
            cards.map { draft ->
                HomeDraft(
                    draftId = draft.draftId,
                    recordingId = draft.recordingId,
                    startedAtMs = draft.startedAtMs,
                    conclusion = draft.conclusion,
                    pendingOpen = draft.pendingOpen,
                    todoOpen = draft.todoOpen,
                    letterCount = draft.letterCount,
                    read = draft.read,
                    snoozedUntilMs = draft.snoozedUntilMs,
                )
            },
            nowMs,
        )
        // 一場只要草稿落地，首頁就交棒給草稿卡或收據；不要讓 READY 還停在處理卡。
        // 其他還在轉、失敗、等額度、等網路的場次各自留在首頁，彼此不互相蓋掉。
        // 票 #233：手動標成私人的通話已刪掉草稿與逐字稿，錄音仍在手機，首頁不再長出處理卡。
        // 票 #339：略過清單裡的通話（含等著救回的）也不長處理卡。
        val manualPrivate = vault.allCallJudgements()
            .filter { it.manualPrivateAtMs != null }
            .map { it.recordingId }
            .toSet()
        val hidden = manualPrivate + vault.callSkips.allSkipped().map { it.recordingId } + vault.deletedRecordingIds()
        val allProcessings = sessions
            .filter { it.ended_at != null && draftByRecording[it.recording_id] == null && it.recording_id !in hidden }
            .map { snapshotProcessing(it.recording_id) }
        val silentRecordings = allProcessings.filter {
            ProcessingCoordinator.isSilentRecording(it.phase, it.detail, it.draftId != null, it.failedSegments.isNotEmpty())
        }
        val processings = allProcessings - silentRecordings.toSet()
        val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone()).toLocalDate()
        val armedPage = armedRecording.page(nowMs)
        val brief = homeBrief(scope, online.value)
        return HomeUi(
            nextEvent = nextEventUi(nowMs),
            armed = armedPage,
            armedPrompt = !armedPage.enabled && live == null && armedRecording.hasUnstartedToday(nowMs),
            liveRecording = live?.toUi(recordingError.value),
            interrupted = interrupted,
            processings = processings,
            silentRecordings = silentRecordings,
            skippedCount = skippedCalls(vault, nowMs, zone(), online.value).rescuableCount,
            drafts = buckets.active.mapNotNull { byId[it.draftId] },
            snoozedDrafts = buckets.snoozed.mapNotNull { byId[it.draftId] },
            handledToday = buckets.handledToday.mapNotNull { byId[it.draftId] },
            handledEarlier = buckets.handledEarlier.mapNotNull { byId[it.draftId] },
            brief = brief, opportunities = homeOpportunities(scope, online.value, brief.cards.map { it.brandId }.toSet()),
            dueTodos = dueTodos(today, nowMs).filterNot { it.todoId in brief.hiddenTodoIds },
            todayIso = today.toString(),
            nowMs = nowMs,
            online = online.value,
            // 這一組代表的帳號還登入著嗎；換成別的帳號後這個畫面就不會被讀到。
            signedIn = auth.state.value.signedIn && auth.state.value.workspaceId == workspaceId,
            // 過期只是多一個記號：signedIn 不變，資料與背景工作都還在。
            expired = auth.state.value.expired && auth.state.value.workspaceId == workspaceId,
        )
    }

    /**
     * 首頁「今天到期」與單件頁「還有 N 件今天到期」唯一的一份清單：今天或更早、要列出的到期待辦。
     * - 本機已加入、喚回時間已到；或本機已完成但那一筆完成被拒絕停住（要留在首頁才有地方重送或放棄）。
     * - 草稿列已經不在的不列（跟單件頁 dueTarget 打不開同一個條件）；本來就沒有草稿的照列。
     * - 期限只認 [DueReminder.dueDateOf]（只有 due_at 的也一樣），跟提醒、單件頁同一套。
     * - 換帳號不會混到別人：只讀這一組自己的 Vault。
     * 逾期最久的在前，今天的在最後。畫面只照這一份排。
     */
    private fun dueTodos(today: java.time.LocalDate, nowMs: Long): List<HomeDueUi> {
        val draftIds = vault.allDrafts().map { it.draft_id }.toSet()
        val branding = HomeDueBrandingIndex(vault)
        // 佇列一次分組，不替每一件待辦各查一次。
        val byEntity = vault.legacyWrites().groupBy { vault.syncEntityId(it) }
        return vault.allTodos()
            .mapNotNull { todo ->
                if (todo.draftId.isNotBlank() && todo.draftId !in draftIds) return@mapNotNull null
                // 4 秒復原窗與送出中算使用者的動作；狀態動作（完成／稍後／移除／加入）先當卡片已收起，
                // 只改文字沒有換狀態，列要照常留著並顯示新文字。
                val shown = editor.displayTodo(todo)
                if (shown.state != todo.state && editor.onlineTodoAction(todo.todoId)?.phase != OnlineTodoPhase.FAILED) {
                    return@mapNotNull null
                }
                val rows = byEntity[todo.todoId].orEmpty()
                val rejected = MutationSync.of(rows).state == MutationSyncState.REJECTED
                // 稍後／移除原本是已加入的今天到期，被拒絕時要回到清單才有入口重試或放棄；
                // 草稿頁從未加入（preimage 不是 ADDED）的不在此列。
                fun rejectedFromAdded(matches: LegacyWrite.() -> Boolean) =
                    rejected && rows.any {
                        it.status == LegacyWriteStatus.REJECTED && it.matches() &&
                            it.preimageTodoState() == TodoState.TODO_STATE_ADDED
                    }
                val listed = when (shown.state) {
                    // 稍後中先不列；到點後下一次快照就回來（首頁 30 秒心跳）。
                    TodoState.TODO_STATE_ADDED ->
                        !TodoSnooze.isSnoozing(shown, nowMs) || rejectedFromAdded { isSnooze() }
                    // 完成在 4 秒窗內（還在佇列等送）先不列；被拒絕停住才留著並標「沒有送出」。
                    TodoState.TODO_STATE_DONE ->
                        rejected && rows.any { it.isComplete() && it.status == LegacyWriteStatus.REJECTED }
                    TodoState.TODO_STATE_DISMISSED -> rejectedFromAdded { isRemove() }
                    TodoState.TODO_STATE_SNOOZED -> rejectedFromAdded { isSnooze() }
                    else -> false
                }
                if (!listed) return@mapNotNull null
                val date = DueReminder.dueDateOf(shown, zone()) ?: return@mapNotNull null
                if (date.isAfter(today)) return@mapNotNull null
                val (brandName, dealName) = branding.of(shown)
                val sync = todoSync(todo.todoId, rows)
                val notSent = shown.state != TodoState.TODO_STATE_ADDED || TodoSnooze.isSnoozing(shown, nowMs)
                val actions = editor.todoActionAvailability(todo.todoId, online.value, sync.stopped)
                HomeDueUi(shown.todoId, shown.draftId, shown.text, brandName, dealName, date.toString(), today.toString(), notSent, actions)
            }
            // ISO 當地日期字串可以直接比大小；遞增就是逾期最久的最前、今天在最後。
            .sortedWith(compareBy<HomeDueUi> { it.dueDate }.thenBy { it.todoId })
    }

    private fun card(row: DraftRow, startedAtMs: Long?, settings: Map<String, String>, nowMs: Long): DraftCardUi? {
        val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: return null
        // 首頁的待查張數跟草稿頁同一份畫面：按下回答就立刻少一題（資料庫沒被改過）。
        val pending = vault.pendingCards(row.draft_id).map(editor::displayPending)
        val pendingOpen = pending.count { it.status == PendingStatus.PENDING_STATUS_OPEN }
        // 首頁張數與草稿頁用同一個判斷：稍後到期就回來，沒到期的不算。
        // 停住的待辦也要算一張（含本機已移除／已加入），否則首頁會把它歸成已處理、沒有入口重試。
        val todos = vault.todos(row.draft_id).map(editor::displayTodo)
        val stoppedTodoIds = vault.legacyWrites()
            .filter { it.status == LegacyWriteStatus.REJECTED && it.route == MutationRoute.TODO_ACTION }
            .map { it.entityId }
            .toSet() +
            todos.filter { editor.onlineTodoAction(it.todoId)?.phase == OnlineTodoPhase.FAILED }.map { it.todoId }.toSet()
        val todoOpen = TodoSnooze.openCount(todos, nowMs, stoppedTodoIds)
        val read = row.read_at != null || draft.hasReadAt()
        val snoozeAt = HomeDraftRules.wakeAtMs(settings, row.draft_id)
        val emailLetterCount = HomeDraftRules.emailLetterCount(vault.letters(row.draft_id))
        val handled = HomeDraftRules.handled(
            HomeDraft(
                draftId = row.draft_id,
                recordingId = draft.recordingId,
                startedAtMs = startedAtMs ?: 0,
                conclusion = draft.summary.conclusion,
                pendingOpen = pendingOpen,
                todoOpen = todoOpen,
                letterCount = emailLetterCount,
                read = read,
                snoozedUntilMs = snoozeAt,
            ),
        )
        return DraftCardUi(
            draftId = draft.draftId,
            recordingId = draft.recordingId,
            startedAtMs = startedAtMs ?: 0,
            conclusion = draft.summary.conclusion,
            pendingOpen = pendingOpen,
            pendingAnswered = pending.count { it.status != PendingStatus.PENDING_STATUS_OPEN },
            todoOpen = todoOpen,
            letterCount = emailLetterCount,
            read = read,
            snoozedUntilMs = snoozeAt,
            handled = handled,
            callLabel = callLabelOf(draft.recordingId),
            meetingTitle = meetingTitleOf(draft.recordingId),
            personalCall = callJudgementOf(draft.recordingId)?.result == CallJudgementOutcome.PERSONAL,
            callDraft = isCallDraft(draft.recordingId),
        )
    }

    // ---------------------------------------------------------------- 首頁稍後（只存手機）

    /** 整張草稿的稍後只寫 `draft_snooze:<id>` 本機設定，不進 draft 表、不送雲端。 */
    fun snoozeDraft(draftId: String) {
        if (vault.draftRow(draftId) == null) return
        val wakeAt = HomeDraftRules.snoozeUntilMs(clock.nowMs())
        vault.setSetting(HomeDraftRules.snoozeKey(draftId), wakeAt.toString())
        scheduleSnoozeWake(draftId, wakeAt)
        homeRevision.bumpRevision()
    }

    fun restoreDraft(draftId: String) {
        vault.clearSetting(HomeDraftRules.snoozeKey(draftId))
        snoozeJobs.remove(draftId)?.cancel()
        homeRevision.bumpRevision()
    }

    /** 待辦卡首次輕推：存在既有的 local_setting（不新增資料表、不進同步）。 */
    fun todoNudgeSeen(key: String): Boolean = vault.setting(todoNudgeSettingKey(key)) == "1"

    fun markTodoNudgeSeen(key: String) {
        vault.setSetting(todoNudgeSettingKey(key), "1")
    }

    fun refreshHome() {
        homeRevision.bumpRevision()
        clockTick.value = clock.nowMs()
    }

    private fun clearExpiredSnoozes() {
        val nowMs = clock.nowMs()
        vault.settings().forEach { (key, value) ->
            if (!key.startsWith(SNOOZE_PREFIX)) return@forEach
            val wakeAt = value.toLongOrNull() ?: return@forEach
            if (wakeAt <= nowMs) vault.clearSetting(key)
        }
    }

    private fun scheduleSnoozeWakes() {
        vault.settings().forEach { (key, value) ->
            if (!key.startsWith(SNOOZE_PREFIX)) return@forEach
            val draftId = key.removePrefix(SNOOZE_PREFIX)
            val wakeAt = value.toLongOrNull() ?: return@forEach
            scheduleSnoozeWake(draftId, wakeAt)
        }
    }

    private fun scheduleSnoozeWake(draftId: String, wakeAtMs: Long) {
        snoozeJobs.remove(draftId)?.cancel()
        val remaining = wakeAtMs - clock.nowMs()
        if (remaining <= 0) return
        snoozeJobs[draftId] = scope.launch(Dispatchers.IO) {
            delay(remaining)
            val key = HomeDraftRules.snoozeKey(draftId)
            if (vault.setting(key)?.toLongOrNull() == wakeAtMs) {
                vault.clearSetting(key)
                homeRevision.bumpRevision()
            }
            snoozeJobs.remove(draftId)
        }
    }

    private fun snapshotProcessing(recordingId: String): ProcessingUi {
        val session = vault.session(recordingId)
        val segments = vault.segments(recordingId)
        val processing = vault.processing(recordingId)
        val draftId = vault.draftForRecording(recordingId)?.draft_id
        return ProcessingUi(
            recordingId = recordingId,
            phase = processing?.phase ?: when {
                segments.isEmpty() -> ""
                // 票 #339：助手交來、還沒判斷的通話，背景工作開始前就先寫正在判斷。
                vault.isHandoffRecording(recordingId) && vault.callJudgement(recordingId) == null &&
                    segments.all { it.state == ProcessingCoordinator.PHASE_LOCAL } -> ProcessingCoordinator.PHASE_JUDGING
                else -> ProcessingCoordinator.PHASE_UPLOADING
            },
            startedAtMs = session?.started_at ?: 0,
            segmentsTotal = segments.size,
            segmentsSaved = segments.size,
            segmentsDone = segments.count { it.state == ProcessingCoordinator.PHASE_TRANSCRIBED },
            segmentStates = segments.map { it.state },
            failedSegments = segments.filter { it.state == ProcessingCoordinator.PHASE_FAILED }.map { it.idx.toInt() },
            skippedSegments = segments.filter { it.state == ProcessingCoordinator.PHASE_SKIPPED }.map { it.idx.toInt() },
            missingRanges = missingRanges(processing?.detail, segments),
            draftId = draftId,
            quotaResetsAt = processing?.takeIf { it.phase == ProcessingCoordinator.PHASE_QUOTA }?.detail?.ifEmpty { null },
            detail = processing?.detail.orEmpty(),
            draftingSlow = processor.draftingSlow(recordingId),
            callLabel = callLabelOf(recordingId),
            meetingTitle = meetingTitleOf(recordingId),
            durationMs = session?.duration_ms ?: 0,
        )
    }

    /** 本機通話標籤只從這個帳號的 Vault 讀；沒有資料或看不懂的方向都當作沒有，不猜。 */
    private fun callLabelOf(recordingId: String): CallLabelUi? {
        val row = runCatching { vault.callLabel(recordingId) }.getOrNull() ?: return null
        val direction = CallDirection.entries.firstOrNull { it.name == row.direction }
        if (direction == null && row.direction != CallLabels.NO_DIRECTION) return null
        return CallLabelUi(direction, row.counterpart_name)
    }

    private fun callJudgementOf(recordingId: String): CallJudgementRecord? =
        runCatching { vault.callJudgement(recordingId) }.getOrNull()

    /** 電話標籤、判斷結果或助手交接收據任一存在，就是通話草稿（LINE 等非電話來源也有收據）。 */
    private fun isCallDraft(recordingId: String): Boolean =
        runCatching {
            vault.callLabel(recordingId) != null ||
                vault.callJudgement(recordingId) != null ||
                vault.isHandoffRecording(recordingId)
        }.getOrDefault(false)

    /** 本機行程標題只從這個帳號的 Vault 讀；空白或讀不到都當作沒有，不猜。 */
    private fun meetingTitleOf(recordingId: String): String? {
        val row = runCatching { vault.meetingLabel(recordingId) }.getOrNull() ?: return null
        return MeetingLabels.cleanTitle(row.title)
    }

    private fun missingRanges(detail: String?, segments: List<com.toptomcruise.missy.v2.data.db.Recording_segment>): List<TimeRange> {
        val meta = segments.firstOrNull()?.recording_id?.let { vault.missingRanges(it) }.orEmpty()
        if (meta.isEmpty()) return emptyList()
        return meta.split(",").mapNotNull { part ->
            val pieces = part.split(":")
            if (pieces.size != 2) return@mapNotNull null
            val start = pieces[0].toLongOrNull() ?: return@mapNotNull null
            val end = pieces[1].toLongOrNull() ?: return@mapNotNull null
            timeRange {
                startMs = start
                endMs = end
            }
        }
    }

    private fun snapshotDraft(draftId: String): DraftUi? {
        val row = vault.draftRow(draftId) ?: return null
        val draft = runCatching { parseDraft(row.payload_json) }.getOrNull() ?: return null
        // 待查、信稿與建議都先疊上記憶體裡連網送出的那一筆：按下立刻變，資料庫從頭到尾沒被改過。
        val pendingCards = vault.pendingCards(draftId).map(editor::displayPending)
        val pending = pendingCards.map { it.question }
        val letters = vault.letters(draftId).map(editor::displayLetter)
        val suggestions = vault.latestSuggestions(draftId).map(editor::displaySuggestion)
        val mutations = vault.legacyWrites()
        val queued = mutations.map { vault.syncEntityId(it) }.toSet()
        fun syncOf(entityId: String): MutationSyncUi = MutationSync.of(vault.legacyWritesForSyncEntity(entityId))
        // 稍後到點就回到還沒決定（讀取時用注入的時鐘判定，不加 worker、不加鬧鐘）。
        // 連網送出的那三種動作只在記憶體：卡片顯示使用者的動作，被拒就先回到原本狀態。
        val onlineTodos = vault.todos(draftId).map(editor::displayTodo)
        val visibleTodos = TodoSnooze.forList(
            onlineTodos,
            // 停住的（被拒、等重試）也要算，卡才有入口。
            mutations.filter { it.status == LegacyWriteStatus.REJECTED }.map { it.entityId }.toSet() +
                onlineTodos.filter { editor.onlineTodoAction(it.todoId)?.phase == OnlineTodoPhase.FAILED }.map { it.todoId },
            clock.nowMs(),
        )
        // 停住的待辦即使本機狀態已移除／稍後，也要留在列表資料裡，否則沒有入口可以重試或放棄。
        val todos = visibleTodos
        val todoSyncs = todos.associate { it.todoId to todoSync(it.todoId) }
        // 連網送出的信稿動作只在記憶體：畫面顯示使用者的那一欄，被拒先回到雲端內容。
        val shownLetters = letters.map(editor::displayLetter)
        val session = vault.session(draft.recordingId)
        return DraftUi(
            draft = draft,
            read = row.read_at != null || draft.hasReadAt(),
            pending = pending,
            localAnswers = pendingCards.associate { it.pendingId to it.answer },
            todos = todos,
            letters = shownLetters,
            suggestions = suggestions,
            rewriting = editor.rewrites.inFlight.value,
            humanFields = letters.associate { it.letterId to vault.humanFields(it.letterId) },
            pendingEntities = queued,
            confirmableStatements = com.toptomcruise.missy.v2.data.domain.ConfirmableStatement.of(draft),
            pendingSync = pending.associate { it.pendingId to pendingSync(it.pendingId) },
            pendingActions = pending.associate { card ->
                card.pendingId to editor.pendingAnswerAvailability(card.pendingId, onlineNow = online.value)
            },
            todoSync = todoSyncs,
            todoActions = todos.associate { todo ->
                todo.todoId to editor.todoActionAvailability(
                    todoId = todo.todoId,
                    onlineNow = online.value,
                    stopped = todoSyncs.getValue(todo.todoId).stopped,
                )
            },
            letterSync = shownLetters.associate { it.letterId to letterSync(it.letterId) },
            letterActions = shownLetters.associate {
                it.letterId to editor.letterActionAvailability(it.letterId, online.value)
            },
            suggestionActions = suggestions.associate { suggestion ->
                suggestion.suggestionId to editor.suggestionDecisionAvailability(suggestion.suggestionId, onlineNow = online.value)
            },
            deal = DealProjection.draftDealUi(
                vault = vault,
                draftId = draftId,
                nowMs = clock.nowMs(),
                zone = zone(),
                crossBrand = deals?.crossBrandAction(draftId),
                assignment = deals?.onlineAssignment(draftId),
                assignmentActions = deals?.assignmentAvailability(draftId, onlineNow = online.value)
                    ?: DealAssignmentAvailability.None,
                newBrandName = deals?.newBrandDraftName(draftId).orEmpty(),
                newBrandError = deals?.newBrandDraftError(draftId),
            ),
            callLabel = callLabelOf(draft.recordingId),
            meetingTitle = meetingTitleOf(draft.recordingId),
            // 換手機判斷只看事實：草稿已同步到本機，但本機 Vault 沒有這一場的 recording_session。
            localSession = session != null,
            startedAtMs = session?.started_at,
            personalCall = callJudgementOf(draft.recordingId)?.result == CallJudgementOutcome.PERSONAL,
            callDraft = isCallDraft(draft.recordingId),
            savedContactCall = isCallDraft(draft.recordingId) &&
                vault.isSavedContact(vault.callIdentityFromLocalRows(draft.recordingId)),
            callMatch = callMatchUi(draft.recordingId, draftId),
        )
    }

    private fun callMatchUi(recordingId: String, draftId: String): CallMatchUi? =
        buildCallMatchUi(recordingId, draftId, deals?.crossBrandAction(draftId), knownBrands().map { CallBrandUi(it.id, it.name) })

    /**
     * 一張待辦的同步狀態：連網送出中／被拒的優先於佇列；
     * 4 秒復原窗內不畫成「送出中」（畫面已經是新狀態，復原由快訊提供）。
     * 回覆不同：按下就開始等（期限還沒改），且被拒時要留原文、再送一次與放棄，
     * 所以回覆不畫成只有一顆重試圖示的連網狀態列。
     */
    internal fun todoSync(todoId: String, rows: List<LegacyWrite> = vault.legacyWritesForSyncEntity(todoId)): MutationSyncUi {
        val online = editor.onlineTodoAction(todoId)
        if (online != null) {
            val reply = online.kind == TodoActionKind.TODO_ACTION_KIND_REPLY
            val updateText = online.kind == TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT
            val text = online.replyText.takeIf { reply && it.isNotBlank() }
            when (online.phase) {
                // 回覆按下就進等待（期限還沒換）；改內容按下立刻換新字，復原由快訊提供。
                OnlineTodoPhase.WAITING_UNDO -> return when {
                    // 回覆：期限還沒換，卡上說正在送出。
                    reply -> MutationSyncUi(MutationSyncState.WAITING, replyText = text, onlineAction = false)
                    // 加入：卡片已經是「已加入」，跟舊佇列版一樣在卡上說正在送出。
                    online.kind == TodoActionKind.TODO_ACTION_KIND_ADD ->
                        MutationSyncUi(MutationSyncState.WAITING, onlineAction = false)
                    // 改內容：卡片已是新字、4 秒內可復原，不先寫送出中。
                    updateText -> MutationSyncUi.Synced
                    // 完成、稍後、移除：畫面已經是目標狀態，不必再寫一次。
                    else -> MutationSyncUi.Synced
                }
                // 雲端說「還在處理」（票 #164）：跟送出中一樣寫等待，不畫成被拒。
                OnlineTodoPhase.WAITING_RETRY -> return MutationSyncUi(
                    MutationSyncState.WAITING,
                    replyText = text,
                    onlineAction = false,
                    textEdit = updateText,
                )
                OnlineTodoPhase.SENDING -> return MutationSyncUi(
                    MutationSyncState.WAITING,
                    replyText = text,
                    // 完成、稍後、移除在卡上只留一行「送出中」；加入與回覆照原本的說明。
                    // 改內容走信稿欄位的黃底說明區，送出中／被拒都給「再送一次／放棄修改」。
                    onlineAction = !reply && online.kind != TodoActionKind.TODO_ACTION_KIND_ADD && !updateText,
                    textEdit = updateText,
                )
                OnlineTodoPhase.FAILED -> return MutationSyncUi(
                    state = MutationSyncState.REJECTED,
                    clientMutationId = online.clientMutationId,
                    rejection = online.rejection,
                    replyText = text,
                    // 加入被拒要說清楚會用你的內容、放棄就換成最新的，不能只給一顆重試圖示。
                    onlineAction = !reply && online.kind != TodoActionKind.TODO_ACTION_KIND_ADD && !updateText,
                    textEdit = updateText,
                )
            }
        }
        return MutationSync.of(rows)
    }


    /**
     * 一張待查卡的同步狀態：連網送出中／被拒的優先於佇列。
     * 按下就進等待（跟舊佇列版一樣寫「正在送出」）；被拒回到原狀，只留再送一次與放棄。
     */
    private fun pendingSync(pendingId: String): MutationSyncUi {
        val online = editor.onlinePendingAnswerFor(pendingId)
        if (online != null) {
            return when (online.phase) {
                OnlineActionPhase.WAITING_UNDO, OnlineActionPhase.SENDING, OnlineActionPhase.WAITING_RETRY ->
                    MutationSyncUi(MutationSyncState.WAITING, onlineAction = true)
                OnlineActionPhase.FAILED -> MutationSyncUi(
                    state = MutationSyncState.REJECTED,
                    clientMutationId = online.clientMutationId,
                    rejection = online.rejection,
                    onlineAction = true,
                )
            }
        }
        return MutationSync.of(vault.legacyWritesForSyncEntity(pendingId))
    }

    /**
     * 一封信的同步狀態：連網送出的建議決定與改字／附件中／被拒的優先於佇列。
     * 4 秒復原窗內不畫成「送出中」（信稿與建議已經是結果，復原由快訊提供）。
     */
    private fun letterSync(letterId: String, rows: List<LegacyWrite> = vault.legacyWritesForSyncEntity(letterId)): MutationSyncUi {
        val decision = editor.onlineSuggestionDecisionFor(letterId)
        if (decision != null) {
            return when (decision.phase) {
                OnlineActionPhase.WAITING_UNDO -> MutationSyncUi.Synced
                OnlineActionPhase.SENDING, OnlineActionPhase.WAITING_RETRY ->
                    MutationSyncUi(MutationSyncState.WAITING, onlineAction = true)
                OnlineActionPhase.FAILED -> MutationSyncUi(
                    state = MutationSyncState.REJECTED,
                    clientMutationId = decision.clientMutationId,
                    rejection = decision.rejection,
                    onlineAction = true,
                )
            }
        }
        val online = editor.onlineLetterAction(letterId)
        if (online != null) {
            return when (online.phase) {
                OnlineActionPhase.WAITING_UNDO -> MutationSyncUi.Synced
                OnlineActionPhase.SENDING, OnlineActionPhase.WAITING_RETRY ->
                    MutationSyncUi(MutationSyncState.WAITING, onlineAction = true)
                OnlineActionPhase.FAILED -> MutationSyncUi(
                    state = MutationSyncState.REJECTED,
                    clientMutationId = online.clientMutationId,
                    rejection = online.rejection,
                    onlineAction = true,
                    // 整批附件：把還沒拿到回執的檔名交給畫面點名。
                    pendingAttachmentNames = online.pendingAttachments.map { it.fileName },
                )
            }
        }
        return MutationSync.of(rows)
    }

    private fun snapshotTranscript(recordingId: String): TranscriptUi {
        val session = vault.session(recordingId)
        val names = vault.speakerNames(recordingId)
        val segments = vault.segments(recordingId)
        val missing = segments.filter { it.state == ProcessingCoordinator.PHASE_SKIPPED }
        val transcriptRecordingId = recordingId
        return TranscriptUi(
            recordingId = recordingId,
            lines = vault.transcriptLines(recordingId).map { line ->
                val segment = segments.firstOrNull { line.start_ms >= it.start_ms && line.start_ms < it.end_ms }
                TranscriptLineUi(
                    ordinal = line.ordinal.toInt(),
                    segmentIndex = line.segment_index.toInt(),
                    speakerLabel = line.speaker_label,
                    speakerName = names[line.speaker_label] ?: line.speaker_label,
                    startMs = line.start_ms,
                    endMs = line.end_ms,
                    text = line.text,
                    humanEdited = line.human_edited == 1L,
                    sourceRef = segment?.let { seg ->
                        localSourceRef {
                            deviceId = session?.device_id.orEmpty()
                            this.recordingId = transcriptRecordingId
                            startMs = line.start_ms
                            endMs = line.end_ms
                            localDigest = seg.local_digest
                            excerpt = line.text
                        }
                    },
                )
            },
            missingRanges = missing.map {
                timeRange {
                    startMs = it.start_ms
                    endMs = it.end_ms
                }
            },
            audioExpiresAtMs = session?.audio_expires_at ?: 0,
            transcriptExpiresAtMs = session?.transcript_expires_at ?: 0,
            audioRemoved = segments.isNotEmpty() && segments.all { it.audio_removed == 1L },
            terms = vault.rememberedTerms(),
            callLabel = callLabelOf(recordingId),
            meetingTitle = meetingTitleOf(recordingId),
        )
    }

    // ---------------------------------------------------------------- 票 #230 本機聯絡人（只存手機、不進雲端）

    override fun allContacts(): List<Contact> = vault.allContacts()

    override fun contactsForBrand(brandId: String): List<Contact> = vault.contactsForBrand(brandId)

    override fun contact(contactId: String): Contact? = vault.contact(contactId)

    override fun createContact(draft: ContactDraft): ContactWriteResult = vault.createContact(draft)

    override fun saveCloudCreatedContact(draft: ContactDraft): ContactWriteResult = vault.saveCloudCreatedContact(draft)

    override fun updateContact(contactId: String, draft: ContactDraft): ContactWriteResult = vault.updateContact(contactId, draft)

    override fun deleteContact(contactId: String): Boolean = vault.deleteContact(contactId)

    override fun restoreContact(contact: Contact): ContactWriteResult = vault.restoreContact(contact)

    /**
     * 品牌名單跟品牌頁、選品牌面板同一份（票 #246）：雲端 GET /v1/brands 的品牌快取
     * 加上本機 deals 與 drafts 推出來的，用品牌編號去重，依名稱排序。
     * 雲端目錄是這個帳號的完整清單，同一個 id 以雲端名字為準；離線時快取照樣可用。
     */
    fun knownBrands(): List<KnownBrand> =
        vault.selectableBrandNames().map { KnownBrand(it.key, it.value) }.sortedBy { it.name }

    // ---------------------------------------------------------------- 票 #291 聯絡人上雲：Pull 與新增連網優先

    /** 登入／開 App 時：先補品牌目錄，再拉雲端聯絡人清單合併到手機（離線失敗本機不動）。 */
    suspend fun syncContacts(): Boolean {
        if (!connectivity.isOnlineNow()) return false
        refreshBrandCatalog()
        flushPendingAutoContacts()
        return contactCloud.sync.pullContacts()
    }

    /** 4 秒復原窗已過的聯絡人刪除現在送出。 */
    suspend fun flushContactDeletes() = contactCloud.deletes.flush()

    /** 新增可上雲聯絡人：雲端 APPLIED 才呼叫 localCreate 寫本機；失敗不寫本機也不進佇列。 */
    suspend fun createContactOnline(
        draft: ContactDraft,
        clientMutationId: String,
        localCreate: (ContactDraft) -> ContactWriteResult,
    ): ContactCreateOutcome = contactCloud.sync.createContact(draft, clientMutationId, localCreate)

    // ---------------------------------------------------------------- 票 #246 品牌目錄（GET/POST /v1/brands）

    /** 補拉這個帳號的品牌清單；離線或失敗回 false，本機快取原封不動。 */
    suspend fun refreshBrandCatalog(): Boolean {
        if (!connectivity.isOnlineNow()) return false
        if (!brandCatalog.refresh()) return false
        vault.setSetting(KEY_BRANDS_READ, "1")
        _brandListRead.update { it.copy(brandsReady = true) }
        return true
    }

    // ---------------------------------------------------------------- 票 #366 品牌清單與改名

    /** 打開品牌清單時補拉品牌與商機；離線照看本機這一份。 */
    fun refreshBrandList() {
        if (!connectivity.isOnlineNow()) return
        // 先記成讀取中再排背景：畫面不會先閃一下「讀不到」。
        _brandListRead.update { it.copy(loading = it.loading + 1) }
        scope.launch(Dispatchers.IO) {
            try {
                runCatching {
                    refreshBrandCatalog()
                    refreshAllDeals()
                }
            } finally {
                _brandListRead.update { it.copy(loading = it.loading - 1) }
            }
        }
    }

    fun brandList(): List<BrandListEntry> = brandListRows(vault, brandCatalog, clock.nowMs(), zone())

    /** 品牌頁手動新增商機（票 #367）：只走連網。 */
    suspend fun createDeal(brandId: String, name: String, clientMutationId: String, reuseUnnamed: Boolean = false): DealWriteResult =
        deals?.takeIf { connectivity.isOnlineNow() }?.createDeal(workspaceId, brandId, name, clientMutationId, reuseUnnamed)
            ?: DealWriteResult.Failed(DealWriteResult.OFFLINE)

    suspend fun renameDeal(dealId: String, name: String, baseRevision: Long, clientMutationId: String, learnTerms: Boolean = true, draftId: String? = null): DealWriteResult {
        val oldName = vault.deal(dealId)?.shortName.orEmpty()
        val result = deals?.takeIf { connectivity.isOnlineNow() }?.renameDeal(workspaceId, dealId, name, baseRevision, clientMutationId)
            ?: DealWriteResult.Failed(DealWriteResult.OFFLINE)
        if (result is DealWriteResult.Saved) learnRename(TermEditKind.TERM_EDIT_KIND_DEAL_NAME, "deal:$dealId", oldName, result.deal.shortName, draftId, learnTerms)
        return result
    }

    fun expectedCloseWrites() = deals?.takeIf { connectivity.isOnlineNow() }?.expectedCloseWrites(workspaceId) // 票 #412：只走連網

    suspend fun changeDealStage(dealId: String, stage: com.toptomcruise.missy.v2.data.deal.DealPhase, baseRevision: Long, clientMutationId: String) =
        deals?.takeIf { connectivity.isOnlineNow() }?.changeDealStage(workspaceId, dealId, stage, baseRevision, clientMutationId)
            ?: DealWriteResult.Failed(DealWriteResult.OFFLINE)

    /** 商機改名要帶的版本；本機沒有這一案（或還沒回執）回 null。 */
    fun dealRevision(dealId: String): Long? = vault.dealRow(dealId)?.takeIf { it.pending == 0L }?.revision

    /** 改名要帶的版本；目錄裡沒有這個品牌回 null。 */
    fun brandRevision(brandId: String): Long? = brandCatalog.cached().firstOrNull { it.brandId == brandId }?.revision

    /** 改品牌名稱：只走連網；同一個 [clientMutationId] 重送拿回同一張回執。[learnTerms] 為 false 是對話裡請 Missy 改的（票 #578）。 */
    suspend fun renameBrand(brandId: String, rawName: String, baseRevision: Long, clientMutationId: String, learnTerms: Boolean = true, draftId: String? = null): BrandRenameResult {
        val name = when (val checked = BrandNameRules.normalize(rawName)) {
            is BrandNameResult.Ok -> checked.name
            is BrandNameResult.Invalid -> return BrandRenameResult.Failed(BrandNameRules.errorMessage(checked.problem))
        }
        if (!connectivity.isOnlineNow()) return BrandRenameResult.Failed(BrandCreateResult.NO_NETWORK)
        val body = RenameBrand.newBuilder()
            .setMutation(
                MutationRef.newBuilder()
                    .setWorkspaceId(workspaceId)
                    .setClientMutationId(clientMutationId)
                    .setEntityId(brandId)
                    .setBaseRevision(baseRevision),
            )
            .setDisplayName(name)
            .build()
        val oldName = brandCatalog.cached().firstOrNull { it.brandId == brandId }?.displayName.orEmpty()
        return try {
            val result = brandCatalog.rename(brandId, ProtoJson.write(body))
            when {
                result.brand.brandId != brandId || result.brand.displayName.isBlank() ->
                    BrandRenameResult.Failed(BrandRenameResult.UNAVAILABLE)
                result.receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED -> BrandRenameResult.Renamed
                    .also { learnRename(TermEditKind.TERM_EDIT_KIND_BRAND_NAME, "brand:$brandId", oldName, result.brand.displayName, draftId, learnTerms) }
                result.receipt.status == ReceiptStatus.RECEIPT_STATUS_CONFLICT -> BrandRenameResult.Conflict(result.brand)
                else -> BrandRenameResult.Failed(BrandRenameResult.UNAVAILABLE)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            val message = if (error.code == ApiException.CODE_NETWORK || error.isTimeout) {
                BrandCreateResult.NO_NETWORK
            } else {
                error.message.ifBlank { BrandRenameResult.UNAVAILABLE }
            }
            BrandRenameResult.Failed(message)
        } catch (_: Exception) {
            BrandRenameResult.Failed(BrandRenameResult.UNAVAILABLE)
        }
    }

    /**
     * 單獨建立品牌（聯絡人「儲存」時先走這一步）：同一個 request_id 重送同一個品牌，
     * 不多建。名稱先過共用 BrandNameRules；離線、雲端拒絕與其他失敗都回照實說的原因。
     */
    suspend fun createBrand(requestId: String, rawName: String): BrandCreateResult {
        val normalized = when (val checked = BrandNameRules.normalize(rawName)) {
            is BrandNameResult.Ok -> checked.name
            is BrandNameResult.Invalid -> return BrandCreateResult.Failed(BrandNameRules.errorMessage(checked.problem))
        }
        if (requestId.isBlank()) return BrandCreateResult.Failed(BrandCreateResult.UNAVAILABLE)
        if (!connectivity.isOnlineNow()) return BrandCreateResult.Failed(BrandCreateResult.NO_NETWORK)
        return try {
            val brand: Brand = brandCatalog.create(requestId, normalized)
            if (brand.brandId.isBlank() || brand.displayName.isBlank()) {
                BrandCreateResult.Failed(BrandCreateResult.UNAVAILABLE)
            } else {
                BrandCreateResult.Created(brand)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: ApiException) {
            val message = if (error.code == ApiException.CODE_NETWORK || error.isTimeout) {
                BrandCreateResult.NO_NETWORK
            } else {
                error.message.ifBlank { BrandCreateResult.UNAVAILABLE }
            }
            BrandCreateResult.Failed(message)
        } catch (_: Exception) {
            BrandCreateResult.Failed(BrandCreateResult.UNAVAILABLE)
        }
    }

    fun contactEditorDraftJson(): String? = vault.setting(KEY_CONTACT_EDITOR_DRAFT)

    fun setContactEditorDraftJson(json: String) = vault.setSetting(KEY_CONTACT_EDITOR_DRAFT, json)

    fun clearContactEditorDraft() = vault.clearSetting(KEY_CONTACT_EDITOR_DRAFT)

    private fun parseDraft(json: String): Draft = Draft.newBuilder().also { ProtoJson.parseInto(json, it) }.build()

    private fun invalidate(vararg flows: Flow<*>): Flow<Unit> {
        val unitFlows: List<Flow<Unit>> = flows.map { flow -> flow.map { Unit } }
        return merge(*unitFlows.toTypedArray()).onStart { emit(Unit) }
    }

    /** 每次失敗一行：只留例外型別與 id，不記內容。 */
    private fun logRefreshFailure(label: String, entityId: String, failure: Exception) {
        Log.w(TAG, "$label refresh failed: ${failure.javaClass.simpleName} id=$entityId")
    }

    private companion object {
        const val TAG = "MissyRepository"
        /** 離開 App 時最多再送幾輪（每封信排著的欄位一輪一個）。 */
        const val MAX_LEAVE_ROUNDS = 8
        const val KEY_CONTACT_EDITOR_DRAFT = "contact_editor_draft"
        const val KEY_BRANDS_READ = "brand_catalog_read"
        const val KEY_DEALS_READ = "deal_list_read"
        const val SNOOZE_PREFIX = "draft_snooze:"
        const val HOME_TICK_MILLIS = 30_000L
        const val MAX_TERMS = 1_000
        const val BYTES_PER_MINUTE = 16_000L * 2 * 60
    }
}
