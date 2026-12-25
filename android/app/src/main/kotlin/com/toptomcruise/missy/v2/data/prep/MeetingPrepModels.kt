package com.toptomcruise.missy.v2.data.prep

import com.toptomcruise.missy.v2.MeetingPrepRequest
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.storageString

/**
 * 票 #435：建立送給雲端與模型的 `MeetingPrepRequest`。
 * 簽章在型別層面就只允許標題與已確認商機編號；地點、參加者、備註完全無法進入請求。
 */
fun buildMeetingPrepRequest(
    event: CalendarEvent,
    confirmedDealId: String = "",
    today: String = "",
): MeetingPrepRequest = MeetingPrepRequest.newBuilder()
    .setOccurrenceKey(event.storageString())
    .setTitle(event.title)
    .setConfirmedDealId(confirmedDealId)
    .setToday(today)
    .build()

/** 供改選商機面板使用的選項（來自本機已同步的品牌與商機）。 */
data class MeetingDealOption(
    val brandId: String,
    val brandName: String,
    val dealId: String,
    val dealName: String,
    val stageLabel: String,
)

/** V0 `MeetingBriefContent` 對應的會前準備畫面資料（不含「範圍待確認」）。 */
data class MeetingPrepSuggestedDealUi(
    val dealId: String,
    val brandId: String,
    val brandName: String,
    val dealName: String,
    val reason: String,
)

data class MeetingPrepLastTalkedUi(
    val text: String,
    val estimated: Boolean,
    val dateLabel: String,
    val draftId: String?,
)

data class MeetingPrepQuestionUi(
    val id: String,
    val kind: String,
    val category: String,
    val text: String,
    val reason: String,
    val sourceLabel: String,
    val draftId: String?,
)

data class MeetingPrepTodoUi(
    val todoId: String,
    val draftId: String,
    val text: String,
    val dueLabel: String?,
    val overdue: Boolean,
)

data class MeetingPrepHistoryRowUi(
    val key: String,
    val title: String,
    val meta: String,
    val draftId: String?,
    val noteId: String? = null,
    val mailId: String? = null,
    val mailSender: String = "",
    val mailDate: String = "",
)

data class MeetingPrepProgressUi(
    val stageLabel: String,
    val incomplete: List<String>,
    val terms: List<Pair<String, String>>,
)

/** 會前準備的三層狀態之一：只含本機資料（行事曆、確認對應、商機投影、時間），不含雲端推論與畫面開關。 */
data class MeetingPrepLocalUi(
    val occurrenceKey: String,
    val title: String,
    val timeLabel: String,
    val countdownLabel: String,
    val calendarName: String,
    val location: String?,
    val attendees: List<String>,
    val description: String?,
    val confirmed: ConfirmedMeetingDeal?,
    val availableDeals: List<MeetingDealOption>,
    val openTodos: List<MeetingPrepTodoUi>,
    val progress: MeetingPrepProgressUi?,
    val history: List<MeetingPrepHistoryRowUi>,
    val meddicCells: List<com.toptomcruise.missy.v2.data.domain.MeddicCell>,
) {
    val hasLocalHistory: Boolean get() = history.isNotEmpty() || meddicCells.isNotEmpty()
}

/** 會前準備的三層狀態之二：雲端回來的建議與排序，嚴格綁定帳號、會議與已確認商機。 */
data class MeetingPrepRemoteUi(
    val workspaceId: String,
    val occurrenceKey: String,
    val confirmedDealId: String,
    val suggestedDeals: List<MeetingPrepSuggestedDealUi>,
    val lastTalked: MeetingPrepLastTalkedUi?,
    val questions: List<MeetingPrepQuestionUi>,
    val hasHistory: Boolean,
)

data class MeetingPrepView(
    val occurrenceKey: String = "",
    val title: String = "",
    val timeLabel: String = "",
    val countdownLabel: String = "",
    val calendarName: String = "",
    // 本機行事曆欄位：僅在手機畫面顯示，絕不離開手機。
    val location: String? = null,
    val attendees: List<String> = emptyList(),
    val description: String? = null,
    val confirmed: ConfirmedMeetingDeal? = null,
    val suggestedDeals: List<MeetingPrepSuggestedDealUi> = emptyList(),
    val availableDeals: List<MeetingDealOption> = emptyList(),
    val loading: Boolean = false,
    val offline: Boolean = false,
    val error: String? = null,
    val hasHistory: Boolean = false,
    val lastTalked: MeetingPrepLastTalkedUi? = null,
    val questions: List<MeetingPrepQuestionUi> = emptyList(),
    val openTodos: List<MeetingPrepTodoUi> = emptyList(),
    val progress: MeetingPrepProgressUi? = null,
    val history: List<MeetingPrepHistoryRowUi> = emptyList(),
    val meddicCells: List<com.toptomcruise.missy.v2.data.domain.MeddicCell> = emptyList(),
    val dealPickerOpen: Boolean = false,
)

interface MeetingPrepActions {
    fun openMeetingPrep(occurrenceKey: String)
    fun closeMeetingPrep()
    fun retryMeetingPrep()
    fun confirmSuggestedDeal(dealId: String, brandId: String, brandName: String, dealName: String)
    fun openMeetingDealPicker()
    fun closeMeetingDealPicker()
    fun pickMeetingDeal(dealId: String, brandId: String, brandName: String, dealName: String)
    fun clearMeetingDeal()
    fun openMeetingPrepDeal()
    fun openMeetingPrepTodo(todoId: String)
    fun openMeetingPrepDraft(draftId: String)
    fun openMeetingPrepNote(noteId: String) = Unit
    fun startRecordingFromPrep()
}
