package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.prep.MeetingPrepActions
import com.toptomcruise.missy.v2.data.prep.MeetingPrepView
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.buildLocalMeetingPrep
import com.toptomcruise.missy.v2.data.state.clearMeetingDeal
import com.toptomcruise.missy.v2.data.state.confirmMeetingDeal
import com.toptomcruise.missy.v2.data.state.fetchMeetingPrepRemote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * 票 #435：會前準備的狀態機與動作控制器（獨立檔案，不撐大 T1Presenter.kt）。
 * 使用 token 防止舊的網路回應覆蓋新開的會議、換帳號或使用者剛確認的對應。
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
    private val _state = MutableStateFlow(MeetingPrepView())
    val state: StateFlow<MeetingPrepView> = _state.asStateFlow()

    private var fetchJob: Job? = null
    private var generation = 0L
    private var activeKey: String? = null
    private var activeWorkspaceId: String? = null

    fun resetForAccountSwitch() {
        generation++
        fetchJob?.cancel()
        fetchJob = null
        activeKey = null
        activeWorkspaceId = null
        _state.value = MeetingPrepView()
    }

    override fun openMeetingPrep(occurrenceKey: String) {
        val data = repository() ?: return
        if (occurrenceKey.isBlank()) return
        val local = data.buildLocalMeetingPrep(occurrenceKey, loading = online(), offline = !online())
        if (local == null) {
            onNotice("找不到這場會議")
            return
        }
        activeKey = occurrenceKey
        activeWorkspaceId = data.workspaceId
        _state.value = local
        onNavigateOpen()
        if (online()) {
            refreshRemote(data, occurrenceKey)
        }
    }

    override fun closeMeetingPrep() {
        generation++
        fetchJob?.cancel()
        fetchJob = null
        activeKey = null
        _state.value = MeetingPrepView()
        onNavigateBack()
    }

    override fun retryMeetingPrep() {
        val data = repository() ?: return
        val key = activeKey ?: return
        if (!online()) {
            _state.value = data.buildLocalMeetingPrep(
                occurrenceKey = key,
                offline = true,
                error = "目前離線，顯示手機上已有的資料",
            ) ?: _state.value
            return
        }
        _state.value = _state.value.copy(loading = true, offline = false, error = null)
        refreshRemote(data, key)
    }

    override fun confirmSuggestedDeal(dealId: String, brandId: String, brandName: String, dealName: String) {
        applyDealSelection(dealId, brandId, brandName, dealName)
    }

    override fun pickMeetingDeal(dealId: String, brandId: String, brandName: String, dealName: String) {
        applyDealSelection(dealId, brandId, brandName, dealName)
    }

    private fun applyDealSelection(dealId: String, brandId: String, brandName: String, dealName: String) {
        val data = repository() ?: return
        val key = activeKey ?: return
        // 取消任何還在途的舊請求，避免背景回傳把剛確認的對應洗回舊建議。
        generation++
        fetchJob?.cancel()
        data.confirmMeetingDeal(key, brandId, brandName, dealId, dealName)
        val updated = data.buildLocalMeetingPrep(
            occurrenceKey = key,
            loading = online(),
            offline = !online(),
        ) ?: return
        _state.value = updated.copy(dealPickerOpen = false)
        onNotice("已確認對應「$brandName」")
        if (online()) refreshRemote(data, key)
    }

    override fun openMeetingDealPicker() {
        val data = repository()
        val key = activeKey
        if (data != null && key != null) {
            val fresh = data.buildLocalMeetingPrep(key, loading = _state.value.loading, offline = _state.value.offline)
            if (fresh != null) {
                _state.value = fresh.copy(
                    suggestedDeals = _state.value.suggestedDeals,
                    lastTalked = _state.value.lastTalked,
                    questions = _state.value.questions,
                    dealPickerOpen = true,
                )
                return
            }
        }
        _state.value = _state.value.copy(dealPickerOpen = true)
    }

    override fun closeMeetingDealPicker() {
        _state.value = _state.value.copy(dealPickerOpen = false)
    }

    override fun clearMeetingDeal() {
        val data = repository() ?: return
        val key = activeKey ?: return
        generation++
        fetchJob?.cancel()
        data.clearMeetingDeal(key)
        val updated = data.buildLocalMeetingPrep(key, loading = online(), offline = !online()) ?: return
        _state.value = updated.copy(dealPickerOpen = false)
        if (online()) refreshRemote(data, key)
    }

    override fun openMeetingPrepDeal() {
        val confirmed = _state.value.confirmed ?: return
        onOpenDeal(confirmed.brandId, confirmed.dealId)
    }

    override fun openMeetingPrepTodo(todoId: String) {
        if (todoId.isNotBlank()) onOpenTodo(todoId)
    }

    override fun openMeetingPrepDraft(draftId: String) {
        if (draftId.isNotBlank()) onOpenDraft(draftId)
    }

    override fun openMeetingPrepNote(noteId: String) {
        val confirmed = _state.value.confirmed ?: return
        if (noteId.isNotBlank()) onOpenNote(confirmed.brandId, confirmed.dealId, noteId)
    }

    /** 從待辦／草稿／商機頁返回或畫面重畫時，重讀本機 Vault（保留進行中的狀態與已取回的遠端內容）。 */
    fun refreshLocal() {
        val data = repository() ?: return
        val key = activeKey ?: return
        val current = _state.value
        val fresh = data.buildLocalMeetingPrep(
            occurrenceKey = key,
            loading = current.loading,
            offline = current.offline,
            error = current.error,
        ) ?: return
        val sameDeal = fresh.confirmed?.dealId == current.confirmed?.dealId
        _state.value = fresh.copy(
            dealPickerOpen = current.dealPickerOpen,
            suggestedDeals = if (fresh.suggestedDeals.isNotEmpty() || !sameDeal) fresh.suggestedDeals else current.suggestedDeals,
            lastTalked = if (fresh.lastTalked != null || !sameDeal) fresh.lastTalked else current.lastTalked,
            questions = if (fresh.questions.isNotEmpty() || !sameDeal) fresh.questions else current.questions,
            hasHistory = fresh.hasHistory || (sameDeal && current.lastTalked != null),
        )
    }

    override fun startRecordingFromPrep() {
        val key = activeKey ?: return
        onStartRecording(key)
    }

    private fun refreshRemote(data: MissyRepository, occurrenceKey: String) {
        val token = ++generation
        val workspace = data.workspaceId
        fetchJob?.cancel()
        fetchJob = boundScope().launch(Dispatchers.IO) {
            val result = data.fetchMeetingPrepRemote(occurrenceKey)
            if (token != generation || activeKey != occurrenceKey || activeWorkspaceId != workspace) return@launch
            result.fold(
                onSuccess = { response ->
                    val merged = data.buildLocalMeetingPrep(
                        occurrenceKey = occurrenceKey,
                        loading = false,
                        offline = false,
                        remoteOverride = response,
                    )
                    if (merged != null && token == generation && activeKey == occurrenceKey && activeWorkspaceId == workspace) {
                        _state.value = merged.copy(dealPickerOpen = _state.value.dealPickerOpen)
                    }
                },
                onFailure = {
                    val fallback = data.buildLocalMeetingPrep(
                        occurrenceKey = occurrenceKey,
                        loading = false,
                        offline = true,
                        error = "連不上雲端，顯示手機上已有的資料",
                    )
                    if (fallback != null && token == generation && activeKey == occurrenceKey && activeWorkspaceId == workspace) {
                        _state.value = fallback.copy(dealPickerOpen = _state.value.dealPickerOpen)
                    }
                },
            )
        }
    }
}
