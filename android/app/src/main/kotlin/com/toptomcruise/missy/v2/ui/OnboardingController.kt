package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.UserProfile
import com.toptomcruise.missy.v2.UserProfileChange
import com.toptomcruise.missy.v2.UserProfileField
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatEntry
import com.toptomcruise.missy.v2.data.chat.ChatKind
import com.toptomcruise.missy.v2.data.chat.ChatState
import com.toptomcruise.missy.v2.data.net.firstRunHasData
import com.toptomcruise.missy.v2.data.net.onboardingDemo
import com.toptomcruise.missy.v2.data.onboarding.DemoContent
import com.toptomcruise.missy.v2.data.onboarding.DemoPage
import com.toptomcruise.missy.v2.data.onboarding.DemoStatus
import com.toptomcruise.missy.v2.data.onboarding.GENERIC_DEMO
import com.toptomcruise.missy.v2.data.onboarding.OnboardingPhase
import com.toptomcruise.missy.v2.data.onboarding.OnboardingState
import com.toptomcruise.missy.v2.data.onboarding.OnboardingStore
import com.toptomcruise.missy.v2.data.profile.ProfileRecorder
import com.toptomcruise.missy.v2.data.profile.ProfileWrite
import com.toptomcruise.missy.v2.data.recording.RecorderState
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.time.Clock
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus

/** 三題合起來要在雲端的 2,000 字以內。 */
private const val MAX_FIELD_CHARS = 600

/** 超過這麼久就說「比較慢，可以先開始」。 */
private const val SLOW_DEMO_MS = 6_000L
private const val SLOW_READ_MS = 15_000L
private const val READING_TICK_MS = 400L
private const val RECORD_TICK_MS = 200L
private const val UNDO_MS = 4_000L

/** 一次打開問卷的畫面狀態；不存檔，重開就是空的。 */
private data class FormUi(
    val partly: String? = null,
    val recorder: ProfileRecorderView? = null,
    val recorderHint: String = "",
    val audioError: String? = null,
    val urlDismissed: Boolean = false,
    val urlSince: Long? = null,
    val fileDismissed: Boolean = false,
    val fileSince: Long? = null,
    val fileRejected: String? = null,
    val picking: Boolean = false,
    val micAsk: String? = null,
    val micDenied: Boolean = false,
    val notice: String? = null,
    val listening: Boolean = false,
)

/**
 * 票 #498：第一次打開 → 填一頁 → 首頁示範 → 第一個真客戶。
 * 走到哪存在帳號自己的設定欄（[OnboardingStore]）；示範內容只在那裡，不寫任何正式資料。
 * 換帳號時整組重綁。[presenter] 是既有的畫面邏輯：讀網址、傳檔案、跟 Missy 說話都走它。
 */
internal class OnboardingController(
    private val scope: CoroutineScope,
    private val presenter: T1Presenter,
    private val clock: Clock = Clock.System,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : OnboardingActions {
    private val _boundWorkspace = MutableStateFlow<String?>(null)
    val boundWorkspace: StateFlow<String?> = _boundWorkspace.asStateFlow()
    private val _view = MutableStateFlow<OnboardingView?>(null)
    val view: StateFlow<OnboardingView?> = _view.asStateFlow()
    private val _home = MutableStateFlow<OnboardingHome?>(null)
    val home: StateFlow<OnboardingHome?> = _home.asStateFlow()

    private var repository: MissyRepository? = null
    private var store: OnboardingStore? = null
    private var state: OnboardingState? = null
    private var jobs: CoroutineScope = scope
    private var startupFailed = false
    private var form = FormUi()
    private var recorder: ProfileRecorder? = null
    private var demoAttempt = 0
    private var demoSlow = false
    private var resume = false
    private var notificationSheet = false
    private var notificationRequested = false
    private var capture = false
    private var savingProfile = false
    private var editor: ProfileEditorView? = null
    private var editorBase = UserProfile.getDefaultInstance()
    private var editorToken = 0
    private var editorOp = ""
    private var featuresUndo: Job? = null
    /** 進問卷前就在紀錄裡的退件，不是這次選的。 */
    private var seenRejections = emptySet<String>()

    fun bind(next: MissyRepository?) {
        if (next === repository) return
        recorder?.stop()
        recorder = null
        jobs.coroutineContext.job.takeIf { jobs !== scope }?.cancel()
        repository = next
        store = next?.let { OnboardingStore(it.vault) }
        state = null
        startupFailed = false
        form = FormUi()
        demoAttempt++
        demoSlow = false
        resume = false
        capture = false
        savingProfile = false
        editor = null
        featuresUndo = null
        _view.value = null
        _home.value = null
        if (next == null) {
            _boundWorkspace.value = null
            return
        }
        jobs = scope + Job(scope.coroutineContext[Job])
        val saved = checkNotNull(store).read()
        if (saved != null) restore(next, saved) else decide(next)
        _boundWorkspace.value = next.workspaceId
        presenter.ui.onEach { onDataChanged() }.launchIn(jobs)
        next.vault.brandCacheFlow().onEach { onDataChanged() }.launchIn(jobs)
        next.vault.allTodosFlow().onEach { onDataChanged() }.launchIn(jobs)
    }

    // ---------------------------------------------------------------- 要不要帶他走

    /** 手機上已經有東西的（更新後的老使用者）直接算用過；空的才問雲端。 */
    private fun decide(data: MissyRepository) {
        val used = checkNotNull(store).hasRealWork() || data.chat.log.entries().isNotEmpty() ||
            data.profile.cached() != UserProfile.getDefaultInstance()
        if (used) return set(OnboardingState(OnboardingPhase.DONE))
        val cloud = data.cloudApi ?: return
        startupFailed = false
        _view.value = OnboardingView.Startup
        jobs.launch {
            val answer = try {
                Result.success(cloud.firstRunHasData())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
            if (repository !== data) return@launch
            val hasData = answer.getOrElse {
                startupFailed = true
                publish()
                return@launch
            }
            // 答不出來（舊雲端）：照平常進首頁，下次打開再問。
            if (hasData == null) {
                _view.value = null
                return@launch
            }
            set(OnboardingState(if (hasData) OnboardingPhase.DONE else OnboardingPhase.QUESTIONNAIRE))
            enter(data)
        }
    }

    override fun retryStartup() {
        repository?.let(::decide)
    }

    private fun restore(data: MissyRepository, saved: OnboardingState) {
        state = saved
        if (saved.phase == OnboardingPhase.DEMO) resume = saved.demo != null
        enter(data)
        if (saved.phase == OnboardingPhase.DEMO && saved.demo == null && saved.demoStatus == DemoStatus.PENDING) generate()
        publish()
    }

    private fun enter(data: MissyRepository) {
        val current = state ?: return
        if (current.phase == OnboardingPhase.QUESTIONNAIRE) {
            seenRejections = rejections(data).map { it.id }.toSet()
            if (current.recordingId != null) form = form.copy(audioError = "上次那段錄音還沒聽懂。")
            watchReading(data)
        }
        saveProfile()
    }

    private fun set(next: OnboardingState) {
        state = next
        store?.write(next)
        publish()
    }

    private fun update(change: (OnboardingState) -> OnboardingState) {
        val current = state ?: return
        set(change(current))
    }

    private fun onDataChanged() {
        val data = repository ?: return
        val current = state ?: return
        // 示範中出現了真的資料（同步、通話助手）：假的立刻讓位，不能蓋住真客戶。
        if (current.phase == OnboardingPhase.DEMO && checkNotNull(store).hasRealWork()) return endDemo()
        if (current.phase == OnboardingPhase.DONE && current.guided && current.recentBrandId == null) {
            data.vault.brandCache().firstOrNull()?.let { first ->
                return set(current.copy(recentBrandId = first.brandId, recentDay = today()))
            }
        }
        publish()
    }

    private fun today(): Long = Instant.ofEpochMilli(clock.nowMs()).atZone(zone()).toLocalDate().toEpochDay()

    private fun online(data: MissyRepository): Boolean = data.connectivity.isOnlineNow()

    // ---------------------------------------------------------------- 問卷

    override fun edit(field: OnboardingField, value: String) {
        val text = value.take(MAX_FIELD_CHARS)
        form = form.copy(partly = null, notice = null)
        update {
            when (field) {
                OnboardingField.COMPANY -> it.copy(company = text, profileSaved = false)
                OnboardingField.SELLS -> it.copy(sells = text, profileSaved = false)
                OnboardingField.TARGET -> it.copy(target = text, profileSaved = false)
            }
        }
    }

    override fun editUrl(value: String) {
        form = form.copy(notice = null)
        update { it.copy(url = value.take(MAX_FIELD_CHARS)) }
    }

    /** 「好了，開始」：沒填也能按；填的留著，接著在首頁示範。 */
    override fun finishQuestionnaire() {
        val data = repository ?: return
        val current = state?.takeIf { it.phase == OnboardingPhase.QUESTIONNAIRE } ?: return
        // 還在聽的那一段不能就這樣丟掉。
        if (form.listening) return stillListening()
        stopRecorder()?.delete()
        current.recordingId?.let { data.profile.recording(it).delete() }
        val filled = listOf(current.company, current.sells, current.target, current.other).any { it.isNotBlank() } ||
            current.urlEntryId != null || current.fileEntryId != null
        form = FormUi()
        set(
            current.copy(
                phase = OnboardingPhase.DEMO,
                guided = true,
                profileOp = UUID.randomUUID().toString(),
                recordingId = null,
                demo = if (filled) null else GENERIC_DEMO,
                demoStatus = if (filled) DemoStatus.PENDING else DemoStatus.READY,
            ),
        )
        saveProfile()
        if (filled) generate()
    }

    /** 把填的內容寫回雲端；沒成功留著，下次打開或改內容時再送。 */
    private fun saveProfile() {
        val data = repository ?: return
        val current = state ?: return
        if (current.profileSaved || current.phase == OnboardingPhase.QUESTIONNAIRE || savingProfile) return
        savingProfile = true
        jobs.launch {
            var saved = false
            // 別處先改過（409）時快取已換成最新的，用新的基準再送一次。
            for (attempt in 0..1) {
                val changes = profileChanges(data.profile.cached(), current)
                if (changes.isEmpty()) {
                    saved = true
                    break
                }
                val result = data.profile.write(changes, mutationId(current.profileOp, changes))
                saved = result is ProfileWrite.Saved
                if (result != ProfileWrite.Conflict) break
            }
            if (repository !== data) return@launch
            savingProfile = false
            if (saved) update { it.copy(profileSaved = true) }
        }
    }

    /** 同一次儲存（[op]）同樣內容同一個編號；改過去又改回來是另一次，不能拿到舊回執。 */

    // ---------------------------------------------------------------- 用說的

    /** [field]＝null 是「一次用說的講完」。沒有麥克風權限時先說明。 */
    override fun record(field: OnboardingField?) {
        val data = repository ?: return
        if (form.listening) return stillListening()
        val key = field?.key.orEmpty()
        form = form.copy(notice = null, micDenied = false)
        if (!data.hasMicrophonePermission()) {
            form = form.copy(micAsk = key)
            return publish()
        }
        startRecorder(data, field)
    }

    override fun micAnswered(granted: Boolean) {
        val data = repository ?: return
        val key = form.micAsk ?: return
        form = form.copy(micAsk = null, micDenied = !granted)
        if (granted) startRecorder(data, OnboardingField.entries.find { it.key == key }) else publish()
    }

    override fun closeMicSheet() {
        form = form.copy(micAsk = null, micDenied = false)
        publish()
    }

    private fun startRecorder(data: MissyRepository, field: OnboardingField?) {
        if (recorder != null) return
        val problem = when {
            !online(data) -> "沒有網路，打字也可以。"
            RecorderState.capturing -> "正在錄音，先停止那一場再說。"
            else -> null
        }
        val id = "profile_onboarding_" + UUID.randomUUID().toString().replace("-", "")
        val started = if (problem == null) ProfileRecorder.start(data.profile.recording(id)) else null
        if (started == null) {
            form = form.copy(notice = problem ?: "麥克風打不開，打字也可以。")
            return publish()
        }
        recorder = started
        form = form.copy(
            recorder = ProfileRecorderView(),
            recorderHint = field?.recordHint ?: "可以說：公司、賣什麼、哪種客戶最適合你們。",
            audioError = null,
            partly = null,
        )
        // 新的一段蓋掉上一段沒聽成的。
        state?.recordingId?.let { data.profile.recording(it).delete() }
        update { it.copy(recordingId = id, recordingField = field?.key.orEmpty()) }
        jobs.launch {
            while (recorder === started && !started.done) {
                form = form.copy(recorder = ProfileRecorderView(started.elapsedMs, started.levels))
                publish()
                delay(RECORD_TICK_MS)
            }
        }
    }

    private fun stopRecorder(): java.io.File? {
        val active = recorder ?: return null
        active.stop()
        recorder = null
        form = form.copy(recorder = null)
        return active.file
    }

    override fun hideListening() {
        if (form.recorder?.processing != true) return
        form = form.copy(recorder = null, listening = true)
        publish()
    }

    private fun stillListening() {
        form = form.copy(notice = "剛剛那段還在聽，聽完再按。")
        publish()
    }

    /** 回桌面、鎖螢幕（#495 同樣做法）：放掉麥克風，錄到的留在手機上。 */
    override fun interruptRecording() {
        if (stopRecorder() == null) return
        form = form.copy(audioError = "上次那段錄音還沒聽懂。")
        publish()
    }

    override fun cancelRecording() {
        stopRecorder()?.delete()
        form = form.copy(recorder = null)
        update { it.copy(recordingId = null) }
    }

    override fun finishRecording() {
        val active = recorder ?: return
        val elapsed = active.stop()
        recorder = null
        if (elapsed <= 0) {
            active.file.delete()
            form = form.copy(recorder = null)
            return update { it.copy(recordingId = null) }
        }
        form = form.copy(recorder = ProfileRecorderView(elapsed, processing = true))
        publish()
        listen()
    }

    override fun resendRecording() {
        if (recorder != null || state?.recordingId == null) return
        form = form.copy(audioError = null, recorder = ProfileRecorderView(processing = true))
        publish()
        listen()
    }

    override fun discardRecording() {
        val data = repository ?: return
        state?.recordingId?.let { data.profile.recording(it).delete() }
        form = form.copy(audioError = null, recorder = null)
        update { it.copy(recordingId = null) }
    }

    private fun listen() {
        val data = repository ?: return
        val current = state ?: return
        val id = current.recordingId ?: return
        val field = OnboardingField.entries.find { it.key == current.recordingField }
        jobs.launch {
            val heard = try {
                data.profile.listen(id, field?.key)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            // 他已經按了「好了，開始」或收掉這段：回來的結果不算。
            if (repository !== data || state?.recordingId != id || state?.phase != OnboardingPhase.QUESTIONNAIRE) return@launch
            if (heard == null) {
                form = form.copy(recorder = null, listening = false, notice = null, audioError = "現在聽不了，錄音還在手機上。")
                return@launch publish()
            }
            data.profile.recording(id).delete()
            val values = heard.changesList.associate { it.field to it.value.take(MAX_FIELD_CHARS) }
            fun next(which: UserProfileField, before: String) = values[which]?.takeIf { it.isNotBlank() } ?: before
            val company = next(UserProfileField.USER_PROFILE_FIELD_COMPANY, current.company)
            val sells = next(UserProfileField.USER_PROFILE_FIELD_SELLS, current.sells)
            val target = next(UserProfileField.USER_PROFILE_FIELD_TARGET, current.target)
            val other = next(UserProfileField.USER_PROFILE_FIELD_OTHER, current.other)
            val complete = listOf(company, sells, target).all { it.isNotBlank() } && heard.question.isBlank()
            form = form.copy(
                recorder = null,
                listening = false,
                notice = if (heard.heard) null else "沒聽到聲音，再說一次。",
                partly = if (heard.heard && !complete && field == null) partlyNote(listOf(company, sells, target), heard.question) else heard.question.ifBlank { null },
            )
            update { it.copy(company = company, sells = sells, target = target, other = other, recordingId = null, profileSaved = false) }
            if (complete && field == null && heard.heard) finishQuestionnaire()
        }
    }

    // ---------------------------------------------------------------- 網址與檔案

    /** 走跟 Missy 說話那一條：它讀網頁、記成公司資料。 */
    override fun readUrl() {
        val data = repository ?: return
        val url = state?.url?.trim().orEmpty()
        if (url.isEmpty()) return
        if (urlReading(data) in setOf(ReadingStatus.READING, ReadingStatus.SLOW)) {
            form = form.copy(notice = "上一個網址還在讀，讀完再按一次。")
            return publish()
        }
        if (!online(data)) {
            form = form.copy(notice = "沒有網路，連上後再讀。")
            return publish()
        }
        val said = "把這個網頁記成公司資料：$url"
        val before = data.chat.log.entries().map { it.id }.toSet()
        presenter.sendChat(said)
        val entry = data.chat.log.entries().lastOrNull { it.kind == ChatKind.USER && it.id !in before }
        if (entry == null) {
            form = form.copy(notice = "Missy 還在忙上一件，等一下再按。")
            return publish()
        }
        form = form.copy(urlSince = clock.nowMs(), urlDismissed = false, notice = null)
        update { it.copy(urlEntryId = entry.id, urlSent = url) }
    }

    override fun dismissUrlStatus() {
        form = form.copy(urlDismissed = true)
        publish()
    }

    override fun openPicker() {
        form = form.copy(picking = true, fileRejected = null, notice = null)
        publish()
    }

    override fun closePicker() {
        form = form.copy(picking = false, fileRejected = null)
        publish()
    }

    private fun rejections(data: MissyRepository): List<ChatEntry> =
        data.chat.log.entries().filter { it.card?.kind == ChatCard.FILE_REJECTED }

    /** 選好的檔案直接「記成公司資料」；讀不了的照實說。 */
    private fun takeFile(data: MissyRepository) {
        rejections(data).lastOrNull { it.id !in seenRejections }?.let { rejected ->
            seenRejections = seenRejections + rejected.id
            form = form.copy(
                fileRejected = when (rejected.card?.id) {
                    "too_large" -> "這個檔案超過 50\u00A0MB"
                    "encrypted" -> "這個檔案有密碼"
                    else -> "這個檔案壞掉了"
                },
                picking = false,
            )
        }
        if (data.chat.files.attached() == null || !online(data)) return
        val before = data.chat.log.entries().map { it.id }.toSet()
        presenter.chatFiles.quick(true)
        val entry = data.chat.log.entries().lastOrNull { it.kind == ChatKind.USER && it.id !in before } ?: return
        form = form.copy(fileSince = clock.nowMs(), fileDismissed = false, picking = false, fileRejected = null)
        update { it.copy(fileEntryId = entry.id) }
    }

    /** 讀網址、讀檔在背景進行，問卷開著時每隔一下看一次做到哪。 */
    private fun watchReading(data: MissyRepository) {
        jobs.launch {
            while (repository === data && state?.phase == OnboardingPhase.QUESTIONNAIRE) {
                takeFile(data)
                publish()
                delay(READING_TICK_MS)
            }
        }
    }

    private fun urlReading(data: MissyRepository) = reading(data, state?.urlEntryId, form.urlSince)

    /** [since]＝null 是上次打開時送的：沒讀完就當沒讀到，讓他重送。 */
    private fun reading(data: MissyRepository, entryId: String?, since: Long?): ReadingStatus? {
        if (entryId == null) return null
        val entry = data.chat.log.entry(entryId) ?: return ReadingStatus.FAILED
        val saves = data.chat.log.entries().filter { it.id.startsWith("$entryId:") && it.card?.kind == ChatCard.COMPANY_INFO }
        if (saves.any { it.state == ChatState.COMPANY_INFO_SAVED }) return ReadingStatus.DONE
        val busy = entry.state == ChatState.SENDING || saves.any { it.state == ChatState.COMPANY_INFO_SENDING } ||
            entryId in presenter.chatFilePlatform.reading
        return when {
            !busy || since == null -> ReadingStatus.FAILED
            clock.nowMs() - since > SLOW_READ_MS -> ReadingStatus.SLOW
            else -> ReadingStatus.READING
        }
    }

    // ---------------------------------------------------------------- 示範

    private fun generate() {
        val data = repository ?: return
        val current = state ?: return
        val attempt = ++demoAttempt
        demoSlow = false
        update { it.copy(demoStatus = DemoStatus.PENDING, demo = null) }
        jobs.launch {
            delay(SLOW_DEMO_MS)
            if (attempt == demoAttempt && state?.demoStatus == DemoStatus.PENDING) {
                demoSlow = true
                publish()
            }
        }
        jobs.launch {
            val content = try {
                data.cloudApi?.onboardingDemo(current.company.trim(), current.sells.trim(), current.target.trim())?.let {
                    DemoContent(it.customer, it.contact, it.nextStep, it.todo, it.stage, it.lastTalk, it.need, it.concernsList.toList())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            // 換帳號、改用通用示範、結束示範之後才回來的不算。
            if (attempt != demoAttempt || repository !== data || state?.phase != OnboardingPhase.DEMO) return@launch
            update {
                if (content == null || content.customer.isBlank()) {
                    it.copy(demoStatus = DemoStatus.FAILED)
                } else {
                    it.copy(demo = content, demoStatus = DemoStatus.READY)
                }
            }
        }
    }

    override fun retryDemo() {
        if (state?.phase == OnboardingPhase.DEMO && state?.demo == null) generate()
    }

    override fun useGenericDemo() {
        demoAttempt++
        update { if (it.phase == OnboardingPhase.DEMO) it.copy(demo = GENERIC_DEMO, demoStatus = DemoStatus.READY) else it }
    }

    /** 示範中走去設定、行事曆這類別頁：回來先問要不要接著看。 */
    override fun demoLeft() {
        if (resume || state?.let { it.phase == OnboardingPhase.DEMO && it.demo != null } != true) return
        resume = true
        publish()
    }

    override fun openNotificationSheet() {
        notificationSheet = true
        publish()
    }

    override fun closeNotificationSheet() {
        notificationSheet = false
        publish()
    }

    /** 系統的權限框只跳得出一兩次；問過還沒開就帶去系統設定。 */
    override fun allowNotifications(openSettings: () -> Unit) {
        val ask = presenter.requestNotifications.takeUnless { notificationRequested }
        notificationRequested = true
        closeNotificationSheet()
        if (ask != null) ask() else openSettings()
    }

    override fun resumeDemo() {
        resume = false
        publish()
    }

    override fun endDemo() {
        demoAttempt++
        resume = false
        update { if (it.phase == OnboardingPhase.DEMO) it.finished() else it }
        saveProfile()
    }

    override fun addDemoTodo() = demoStep { it.copy(todoAdded = true, step = maxOf(it.step, 2)) }

    override fun demoHome() = demoStep { it.copy(page = DemoPage.HOME) }

    override fun demoBrands() = demoStep { it.copy(page = DemoPage.BRANDS, step = maxOf(it.step, 3)) }

    override fun demoDeal() = demoStep { it.copy(page = DemoPage.DEAL, step = 4) }

    private fun demoStep(change: (OnboardingState) -> OnboardingState) {
        resume = false
        update { if (it.phase == OnboardingPhase.DEMO && it.demo != null) change(it) else it }
    }

    /** 示範裡（或還沒有客戶的首頁）點中間的 Missy：假資料全部清掉，接著記真客戶。 */
    override fun demoMissy() {
        capture = true
        endDemo()
    }

    // ---------------------------------------------------------------- 第一個真客戶

    override fun closeCapture() {
        capture = false
        publish()
    }

    /** 走平常跟 Missy 說話那一條。沒網路時留在這頁，打的字還在。 */
    override fun send(text: String): Boolean {
        val data = repository ?: return false
        if (text.isBlank() || !online(data) || turnedAway()) return false
        presenter.openMissy()
        presenter.sendChat(text)
        closeCapture()
        return true
    }

    override fun speak() {
        if (turnedAway()) return
        presenter.openMissy()
        presenter.chatFiles.startVoice()
        closeCapture()
    }

    /** Missy 還在忙（例如官網還沒讀完）：照實說，打的字留在原地。 */
    private fun turnedAway(): Boolean {
        if (!presenter.chatBusy) return false
        presenter.notice("Missy 還在忙上一件，等一下再送。")
        return true
    }

    // ---------------------------------------------------------------- 首頁

    override fun feature(phrase: String) {
        if (turnedAway()) return
        presenter.openMissy()
        if (phrase.endsWith("（錄音）")) presenter.missyRecord() else presenter.sendChat(phrase)
    }

    override fun dismissFeatures() {
        featuresUndo = jobs.launch {
            delay(UNDO_MS)
            featuresUndo = null
            publish()
        }
        update { it.copy(featuresDismissed = true) }
    }

    override fun undoDismissFeatures() {
        featuresUndo?.cancel()
        featuresUndo = null
        update { it.copy(featuresDismissed = false) }
    }

    override fun openEditor() {
        val data = repository ?: return
        editorBase = data.profile.cached()
        val current = state ?: return
        val values = PROFILE_ORDER.zip(typed(current)).map { (field, value) ->
            if (!current.profileSaved && value.isNotBlank()) value else editorBase.value(field)
        }
        editor = ProfileEditorView(++editorToken, values)
        editorOp = UUID.randomUUID().toString()
        publish()
    }

    override fun closeEditor() {
        editor = null
        publish()
    }

    override fun saveEditor(values: List<String>) {
        val data = repository ?: return
        val open = editor?.takeIf { !it.busy && online(data) } ?: return
        val changes = PROFILE_ORDER.mapIndexedNotNull { index, field ->
            val value = values.getOrElse(index) { "" }.trim()
            val before = editorBase.value(field)
            if (value == before) null else UserProfileChange.newBuilder().setField(field).setPrevious(before).setValue(value).build()
        }
        editor = open.copy(busy = true, error = null)
        publish()
        jobs.launch {
            val result = if (changes.isEmpty()) null else data.profile.write(changes, mutationId(editorOp, changes))
            if (repository !== data || editor == null) return@launch
            when (result) {
                null, is ProfileWrite.Saved -> {
                    editor = null
                    // 面板上的就是最新的：問卷暫存不再蓋它。
                    update { it.copy(company = "", sells = "", target = "", other = "", profileSaved = true) }
                }
                ProfileWrite.Conflict -> {
                    editorBase = data.profile.cached()
                    editor = open.copy(error = "這份資料剛在別處改過。再按一次儲存會改成你現在填的。")
                }
                is ProfileWrite.Failed -> editor = open.copy(error = "沒存成：${result.message}")
            }
            publish()
        }
    }

    // ---------------------------------------------------------------- 畫面

    private fun publish() {
        val data = repository ?: return
        if (startupFailed && state == null) {
            _view.value = OnboardingView.StartupFailed
            return
        }
        val current = state ?: return
        _view.value = when {
            current.phase == OnboardingPhase.QUESTIONNAIRE -> OnboardingView.Questionnaire(formView(data, current))
            current.phase == OnboardingPhase.DEMO -> OnboardingView.Demo(
                content = current.demo,
                status = current.demoStatus,
                slow = demoSlow,
                step = current.step,
                page = current.page,
                todoAdded = current.todoAdded,
                resume = resume,
            )
            capture -> OnboardingView.Capture(online(data))
            else -> null
        }
        _home.value = if (current.phase == OnboardingPhase.DEMO || current.phase == OnboardingPhase.DONE && current.guided) onboardingHome(data, current, today(), featuresUndo != null, editor?.copy(online = online(data)))?.copy(notificationSheet = notificationSheet) else null
    }

    private fun formView(data: MissyRepository, current: OnboardingState): OnboardingForm {
        val file = current.fileEntryId?.let { data.chat.log.entry(it)?.card?.id }
        return OnboardingForm(
            company = current.company,
            sells = current.sells,
            target = current.target,
            url = current.url,
            online = online(data),
            partly = form.partly,
            recorder = form.recorder,
            recorderHint = form.recorderHint,
            audioError = form.audioError,
            urlStatus = urlReading(data).takeUnless { form.urlDismissed },
            urlHost = hostOf(current.urlSent),
            fileStatus = reading(data, current.fileEntryId, form.fileSince).takeUnless { form.fileDismissed },
            fileName = file?.let { data.chat.files.meta(it)?.name }.orEmpty(),
            fileRejected = form.fileRejected,
            picking = form.picking,
            micAsk = form.micAsk != null,
            micDenied = form.micDenied,
            notice = form.notice,
            listening = form.listening,
        )
    }
}
