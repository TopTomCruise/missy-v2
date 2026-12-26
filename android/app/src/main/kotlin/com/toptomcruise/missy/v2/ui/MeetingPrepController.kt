package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.prep.MeetingPrepActions
import com.toptomcruise.missy.v2.data.prep.MeetingPrepLocalUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepRemoteUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepView
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.buildLocalMeetingPrep
import com.toptomcruise.missy.v2.data.state.cachedMeetingPrepRemote
import com.toptomcruise.missy.v2.data.state.clearMeetingDeal
import com.toptomcruise.missy.v2.data.state.confirmMeetingDeal
import com.toptomcruise.missy.v2.data.state.fetchMeetingPrepRemote
import com.toptomcruise.missy.v2.data.state.meetingPrepLocal
import com.toptomcruise.missy.v2.data.state.meetingPrepLeadMinutes
import com.toptomcruise.missy.v2.data.state.meetingPrepRemoteOf
import com.toptomcruise.missy.v2.data.state.saveMeetingPrepLeadMinutes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 票 #435：會前準備控制器。三種來源分開放，最後才合成一個 [MeetingPrepView]：
 * 1) [localState]：比照商機頁由 [MissyRepository.meetingPrepLocal] 訂閱重算（含 4 秒復原窗與 clockTick）。
 * 2) [remoteState]：雲端推論（建議商機、上次談到哪、問項），綁定帳號＋會議＋確認商機，不符就作廢。
 * 3) [uiState]：畫面自己的狀態（載入、離線、錯誤、選單開著）。
 */
class MeetingPrepController(
    private val boundScope: () -> CoroutineScope,
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val onNavigateOpen: () -> Unit,
    private val onNavigateBack: () -> Unit,
    private val onOpenDeal: (brandId: String, dealId: String) -> Unit,
    private val onOpenTodo: (todoId: String) -> Unit,
    private val onOpenDraft: (draftId: String) -> Unit,
    private val onStartRecording: (occurrenceKey: String) -> Unit,
    private val onNotice: (String) -> Unit,
    private val onOpenNote: (brandId: String, dealId: String, noteId: String) -> Unit = { _, _, _ -> },
) : MeetingPrepActions {
    private data class UiFlags(
        val activeKey: String? = null,
        val activeWorkspaceId: String? = null,
        val loading: Boolean = false,
        val offline: Boolean = false,
        val error: String? = null,
        val dealPickerOpen: Boolean = false,
    )

    private val localState = MutableStateFlow<MeetingPrepLocalUi?>(null)
    private val remoteState = MutableStateFlow<MeetingPrepRemoteUi?>(null)
    private val uiState = MutableStateFlow(UiFlags())
    private val _state = MutableStateFlow(MeetingPrepView())
    val state: StateFlow<MeetingPrepView> = _state.asStateFlow()
    private val _leadMinutes = MutableStateFlow(com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.DEFAULT_LEAD_MINUTES)
    internal val leadMinutes: StateFlow<Int> = _leadMinutes.asStateFlow()

    private var observeJob: Job? = null
    private var fetchJob: Job? = null
    private var generation = 0L

    internal fun loadLeadMinutes() {
        val data = repository() ?: return
        val workspace = data.workspaceId
        boundScope().launch(Dispatchers.IO) {
            val stored = data.meetingPrepLeadMinutes()
            if (repository()?.workspaceId == workspace) _leadMinutes.value = stored
        }
    }

    internal fun saveLeadMinutes(minutes: Int) {
        val data = repository() ?: return
        val clamped = minutes.coerceAtLeast(0)
        _leadMinutes.value = clamped
        boundScope().launch(Dispatchers.IO) {
            data.saveMeetingPrepLeadMinutes(clamped)
        }
    }

    fun resetForAccountSwitch() {
        generation++
        observeJob?.cancel()
        observeJob = null
        fetchJob?.cancel()
        fetchJob = null
        localState.value = null
        remoteState.value = null
        uiState.value = UiFlags()
        _leadMinutes.value = com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.DEFAULT_LEAD_MINUTES
        publish()
    }

    override fun openMeetingPrep(occurrenceKey: String) {
        val data = repository() ?: return
        if (occurrenceKey.isBlank()) return
        val local = data.buildLocalMeetingPrep(occurrenceKey)
        if (local == null) {
            onNotice("找不到這場會議")
            return
        }
        generation++
        observeJob?.cancel()
        fetchJob?.cancel()
        val isOnline = online()
        localState.value = local
        remoteState.value = data.cachedMeetingPrepRemote(occurrenceKey, local.confirmed?.dealId.orEmpty())
        uiState.value = UiFlags(
            activeKey = occurrenceKey,
            activeWorkspaceId = data.workspaceId,
            loading = isOnline,
            offline = !isOnline,
        )
        publish()
        startObserving(data, occurrenceKey)
        onNavigateOpen()
        if (isOnline) refreshRemote(data, occurrenceKey, local.confirmed?.dealId.orEmpty())
    }

    override fun closeMeetingPrep() {
        resetForAccountSwitch()
        onNavigateBack()
    }

    override fun retryMeetingPrep() {
        val data = repository() ?: return
        val ui = uiState.value
        val key = ui.activeKey ?: return
        if (!online()) {
            uiState.value = ui.copy(loading = false, offline = true, error = "目前離線，顯示手機上已有的資料")
            publish()
            return
        }
        uiState.value = ui.copy(loading = true, offline = false, error = null)
        publish()
        val dealId = localState.value?.confirmed?.dealId.orEmpty()
        refreshRemote(data, key, dealId)
    }

    override fun confirmSuggestedDeal(dealId: String, brandId: String, brandName: String, dealName: String) {
        applyDealSelection(dealId, brandId, brandName, dealName)
    }

    override fun pickMeetingDeal(dealId: String, brandId: String, brandName: String, dealName: String) {
        applyDealSelection(dealId, brandId, brandName, dealName)
    }

    private fun applyDealSelection(dealId: String, brandId: String, brandName: String, dealName: String) {
        val data = repository() ?: return
        val ui = uiState.value
        val key = ui.activeKey ?: return
        generation++
        fetchJob?.cancel()
        data.confirmMeetingDeal(key, brandId, brandName, dealId, dealName)
        val local = data.buildLocalMeetingPrep(key) ?: return
        val isOnline = online()
        localState.value = local
        remoteState.value = data.cachedMeetingPrepRemote(key, local.confirmed?.dealId.orEmpty())
        uiState.value = ui.copy(loading = isOnline, offline = !isOnline, error = null, dealPickerOpen = false)
        publish()
        onNotice("已確認對應「$brandName」")
        if (isOnline) refreshRemote(data, key, local.confirmed?.dealId.orEmpty())
    }

    override fun openMeetingDealPicker() {
        uiState.value = uiState.value.copy(dealPickerOpen = true)
        publish()
    }

    override fun closeMeetingDealPicker() {
        uiState.value = uiState.value.copy(dealPickerOpen = false)
        publish()
    }

    override fun clearMeetingDeal() {
        val data = repository() ?: return
        val ui = uiState.value
        val key = ui.activeKey ?: return
        generation++
        fetchJob?.cancel()
        data.clearMeetingDeal(key)
        val local = data.buildLocalMeetingPrep(key) ?: return
        val isOnline = online()
        localState.value = local
        remoteState.value = data.cachedMeetingPrepRemote(key, "")
        uiState.value = ui.copy(loading = isOnline, offline = !isOnline, error = null, dealPickerOpen = false)
        publish()
        if (isOnline) refreshRemote(data, key, "")
    }

    override fun openMeetingPrepDeal() {
        val confirmed = localState.value?.confirmed ?: return
        onOpenDeal(confirmed.brandId, confirmed.dealId)
    }

    override fun openMeetingPrepTodo(todoId: String) {
        if (todoId.isNotBlank()) onOpenTodo(todoId)
    }

    override fun openMeetingPrepDraft(draftId: String) {
        if (draftId.isNotBlank()) onOpenDraft(draftId)
    }

    override fun openMeetingPrepNote(noteId: String) {
        val confirmed = localState.value?.confirmed ?: return
        if (noteId.isNotBlank()) onOpenNote(confirmed.brandId, confirmed.dealId, noteId)
    }

    override fun startRecordingFromPrep() {
        val key = uiState.value.activeKey ?: return
        onStartRecording(key)
    }

    private fun startObserving(data: MissyRepository, occurrenceKey: String) {
        val workspace = data.workspaceId
        observeJob = boundScope().launch(Dispatchers.IO) {
            data.meetingPrepLocal(occurrenceKey).collect { local ->
                val ui = uiState.value
                if (ui.activeKey != occurrenceKey || ui.activeWorkspaceId != workspace) return@collect
                localState.value = local
                publish()
            }
        }
    }

    private fun refreshRemote(data: MissyRepository, occurrenceKey: String, expectedDealId: String) {
        val token = ++generation
        val workspace = data.workspaceId
        fetchJob?.cancel()
        fetchJob = boundScope().launch(Dispatchers.IO) {
            val result = data.fetchMeetingPrepRemote(occurrenceKey)
            val ui = uiState.value
            if (token != generation || ui.activeKey != occurrenceKey || ui.activeWorkspaceId != workspace) return@launch
            result.fold(
                onSuccess = { response ->
                    val currentDealId = localState.value?.confirmed?.dealId.orEmpty()
                    if (currentDealId != expectedDealId) return@launch
                    remoteState.value = data.meetingPrepRemoteOf(occurrenceKey, currentDealId, response)
                    uiState.value = uiState.value.copy(loading = false, offline = false, error = null)
                    publish()
                },
                onFailure = {
                    uiState.value = uiState.value.copy(
                        loading = false,
                        offline = true,
                        error = "連不上雲端，顯示手機上已有的資料",
                    )
                    publish()
                },
            )
        }
    }

    @Synchronized
    private fun publish() {
        val local = localState.value
        val ui = uiState.value
        if (local == null || ui.activeKey == null) {
            _state.value = MeetingPrepView()
            return
        }
        val confirmedDealId = local.confirmed?.dealId.orEmpty()
        val remote = remoteState.value?.takeIf {
            it.workspaceId == ui.activeWorkspaceId &&
                it.occurrenceKey == local.occurrenceKey &&
                it.confirmedDealId == confirmedDealId
        }
        val confirmed = local.confirmed != null
        val suggestedDeals = if (!confirmed) remote?.suggestedDeals.orEmpty() else emptyList()
        val lastTalked = if (confirmed) remote?.lastTalked else null
        val questions = if (confirmed) remote?.questions.orEmpty() else emptyList()
        val hasHistory = local.hasLocalHistory || (confirmed && (lastTalked != null || remote?.hasHistory == true))
        _state.value = MeetingPrepView(
            occurrenceKey = local.occurrenceKey,
            title = local.title,
            timeLabel = local.timeLabel,
            countdownLabel = local.countdownLabel,
            calendarName = local.calendarName,
            location = local.location,
            attendees = local.attendees,
            description = local.description,
            confirmed = local.confirmed,
            suggestedDeals = suggestedDeals,
            availableDeals = local.availableDeals,
            loading = ui.loading,
            offline = ui.offline,
            error = ui.error,
            hasHistory = hasHistory,
            lastTalked = lastTalked,
            questions = questions,
            openTodos = local.openTodos,
            progress = local.progress,
            history = local.history,
            meddicCells = local.meddicCells,
            dealPickerOpen = ui.dealPickerOpen,
        )
    }
}
