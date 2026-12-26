package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.MeetingPrepResponse
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.NextEventFormat
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.allPendingFlow
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealProjection
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.MeddicSource
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.ProgressKind
import com.toptomcruise.missy.v2.data.domain.facetState
import com.toptomcruise.missy.v2.data.domain.meddicCells
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.data.prep.ConfirmedMeetingDeal
import com.toptomcruise.missy.v2.data.prep.MeetingDealOption
import com.toptomcruise.missy.v2.data.prep.MeetingMappingStore
import com.toptomcruise.missy.v2.data.prep.MeetingPrepHistoryRowUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepLastTalkedUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepLocalUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepProgressUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepQuestionUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepRemoteUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSuggestedDealUi
import com.toptomcruise.missy.v2.data.prep.MeetingPrepTodoUi
import com.toptomcruise.missy.v2.data.prep.buildMeetingPrepRequest
import com.toptomcruise.missy.v2.data.timeline.TimelineItem
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import com.toptomcruise.missy.v2.data.timeline.dealTimeline
import com.toptomcruise.missy.v2.designsystem.metaLine
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn

private fun LocalDate.shortDate(): String = "${monthValue}/${dayOfMonth}"

private fun DealPhase.stageText(): String = when (this) {
    DealPhase.PROSPECT -> "潛在"
    DealPhase.PROPOSAL -> "提案\u2060／報價"
    DealPhase.NEGOTIATION -> "議價"
    DealPhase.WON -> "成交"
    DealPhase.LOST -> "未成交"
}

/**
 * 票 #435／#200：MissyRepository 的會前準備擴充（不撐大 MissyRepository.kt）。
 * 本機資料、雲端推論、畫面開關三層分開；本機資料比照 `brand()` 由訂閱重算。
 */
internal fun MissyRepository.meetingMappingStore(): MeetingMappingStore = MeetingMappingStore(vault)

internal fun MissyRepository.calendarEventsSnapshot(): List<CalendarEvent> =
    calendarCoordinator.homeState().snapshot?.events.orEmpty()

internal fun MissyRepository.calendarEventByKey(occurrenceKey: String): CalendarEvent? =
    calendarEventsSnapshot().firstOrNull { it.storageString() == occurrenceKey }

internal fun MissyRepository.confirmedDealForEvent(event: CalendarEvent): ConfirmedMeetingDeal? =
    meetingMappingStore().resolve(event)

internal fun MissyRepository.confirmedDealForOccurrence(occurrenceKey: String): ConfirmedMeetingDeal? {
    val store = meetingMappingStore()
    val event = calendarEventByKey(occurrenceKey)
    return if (event != null) store.resolve(event) else store.resolveByKey(occurrenceKey)
}

internal fun MissyRepository.confirmMeetingDeal(
    occurrenceKey: String,
    brandId: String,
    brandName: String,
    dealId: String,
    dealName: String,
): ConfirmedMeetingDeal? {
    val event = calendarEventByKey(occurrenceKey) ?: return null
    val mapping = ConfirmedMeetingDeal(
        brandId = brandId,
        brandName = brandName,
        dealId = dealId,
        dealName = dealName,
        confirmedAtMs = clock.nowMs(),
    )
    meetingMappingStore().confirm(event, mapping)
    refreshHome()
    onMeetingMappingChanged?.invoke()
    return mapping
}

internal fun MissyRepository.clearMeetingDeal(occurrenceKey: String) {
    val event = calendarEventByKey(occurrenceKey) ?: return
    meetingMappingStore().clear(event)
    refreshHome()
    onMeetingMappingChanged?.invoke()
}

internal fun MissyRepository.meetingPrepLeadMinutes(): Int =
    com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore(vault).leadMinutes()

internal fun MissyRepository.saveMeetingPrepLeadMinutes(minutes: Int) {
    com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore(vault).setLeadMinutes(minutes)
    onMeetingMappingChanged?.invoke()
}

internal fun MissyRepository.availableMeetingDeals(): List<MeetingDealOption> {
    val brandNames = vault.brandCache().associate { it.brandId to it.displayName }
    return vault.allDeals().map { deal ->
        MeetingDealOption(
            brandId = deal.brandId,
            brandName = brandNames[deal.brandId] ?: deal.brandId,
            dealId = deal.dealId,
            dealName = deal.shortName,
            stageLabel = deal.stage.toPhase().stageText(),
        )
    }
}

/** 比照 `MissyRepository.brand()`：本機資料、連網動作、`clockTick` 任何一個變了就重算。 */
internal fun MissyRepository.meetingPrepLocal(occurrenceKey: String): Flow<MeetingPrepLocalUi?> = snapshots(
    calendarCoordinator.changes,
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
    homeRevision,
    clockTick,
    online,
    label = "meeting_prep",
    entityId = occurrenceKey,
) {
    buildLocalMeetingPrep(occurrenceKey)
}.flowOn(Dispatchers.IO)

/** 把雲端（或快取）的 `MeetingPrepResponse` 轉成綁定帳號／會議／確認商機的不可變資料。 */
internal fun MissyRepository.meetingPrepRemoteOf(
    occurrenceKey: String,
    confirmedDealId: String,
    response: MeetingPrepResponse,
): MeetingPrepRemoteUi? {
    val matched = if (confirmedDealId.isBlank()) response.dealId.isBlank() else response.dealId == confirmedDealId
    if (!matched) return null
    val suggested = if (confirmedDealId.isBlank()) {
        response.suggestedDealsList.map { deal ->
            MeetingPrepSuggestedDealUi(
                dealId = deal.dealId,
                brandId = deal.brandId,
                brandName = deal.brandName,
                dealName = deal.dealName,
                reason = deal.reason,
            )
        }
    } else {
        emptyList()
    }
    val lastTalked = if (confirmedDealId.isNotBlank()) {
        response.takeIf { it.hasLastTalked() && it.lastTalked.text.isNotBlank() }?.lastTalked?.let { lt ->
            MeetingPrepLastTalkedUi(
                text = lt.text,
                estimated = lt.estimated,
                dateLabel = lt.date,
                draftId = lt.draftId.takeIf { it.isNotBlank() },
            )
        }
    } else {
        null
    }
    val questions = if (confirmedDealId.isNotBlank()) {
        response.questionsList.map { q ->
            MeetingPrepQuestionUi(
                id = q.id,
                kind = q.kind,
                category = q.category,
                text = q.text,
                reason = q.reason,
                sourceLabel = q.sourceLabel,
                draftId = q.draftId.takeIf { it.isNotBlank() },
            )
        }
    } else {
        emptyList()
    }
    return MeetingPrepRemoteUi(
        workspaceId = workspaceId,
        occurrenceKey = occurrenceKey,
        confirmedDealId = confirmedDealId,
        suggestedDeals = suggested,
        lastTalked = lastTalked,
        questions = questions,
        hasHistory = response.hasHistory,
    )
}

internal fun MissyRepository.cachedMeetingPrepRemote(
    occurrenceKey: String,
    confirmedDealId: String,
): MeetingPrepRemoteUi? =
    meetingMappingStore().cachedResponse(occurrenceKey)?.let { meetingPrepRemoteOf(occurrenceKey, confirmedDealId, it) }

/** 只組會前準備的本機部分；待辦共用 `DealProjection.summaryOf` 與 `editor::displayTodo`，往來共用 `dealTimeline`。 */
internal fun MissyRepository.buildLocalMeetingPrep(occurrenceKey: String): MeetingPrepLocalUi? {
    val event = calendarEventByKey(occurrenceKey) ?: return null
    val nowMs = clock.nowMs()
    val z = zone()
    val store = meetingMappingStore()
    val confirmed = store.resolve(event)
    val calendarName = calendar.value.calendars.firstOrNull { it.id == event.calendarId }?.displayName ?: "行事曆"
    val attendees = event.attendees
        .filter { !it.resource }
        .map { it.name?.takeIf(String::isNotBlank) ?: it.email }

    val snapshot = confirmed?.let { vault.dealSnapshot(it.dealId) }
    val dealRecord = confirmed?.let { c -> snapshot?.deal ?: vault.allDeals().firstOrNull { it.dealId == c.dealId } }
    val today = Instant.ofEpochMilli(nowMs).atZone(z).toLocalDate()

    // 與商機頁、首頁同一份待辦投影與 4 秒復原窗（displayTodo = editor::displayTodo）。
    val openTodos = if (confirmed != null) {
        val snapshotTodosById = snapshot?.todosList.orEmpty().associateBy { it.todoId }
        val projected = DealProjection.summaryOf(
            vault = vault,
            brandId = confirmed.brandId,
            dealId = confirmed.dealId,
            shortName = confirmed.dealName,
            nowMs = nowMs,
            displayFact = { it },
            displayTodo = editor::displayTodo,
            dataState = { DealDataState.READY },
        ).todos
        projected.mapNotNull { row ->
            if (row.done) return@mapNotNull null
            val raw = vault.todo(row.todoId) ?: snapshotTodosById[row.todoId] ?: return@mapNotNull null
            val displayed = editor.displayTodo(raw)
            if (displayed.state != TodoState.TODO_STATE_ADDED) return@mapNotNull null
            val dueDate = row.dueDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                ?: DueReminder.dueDateOf(displayed, z)
            MeetingPrepTodoUi(
                todoId = row.todoId,
                draftId = displayed.draftId,
                text = row.text,
                dueLabel = dueDate?.shortDate(),
                overdue = dueDate != null && dueDate.isBefore(today),
            )
        }
    } else {
        emptyList()
    }

    // 推進進度與條件（直接對照 DealSnapshot.progress 與 PROGRESS_ITEMS）。
    val progress = dealRecord?.let { deal ->
        val phase = deal.stage.toPhase()
        val entries = snapshot?.progress?.entriesList.orEmpty().associateBy { it.itemId }
        val doneIds = entries.values.filter { it.done }.map { it.itemId }.toSet()
        val incomplete = PROGRESS_ITEMS
            .filter { it.stage == phase && it.kind != ProgressKind.MEDDIC && it.id !in doneIds }
            .map { it.label }
        val terms = PROGRESS_ITEMS
            .filter { it.kind == ProgressKind.TERM }
            .mapNotNull { item ->
                val entry = entries[item.id] ?: return@mapNotNull null
                if (!entry.hasValue()) return@mapNotNull null
                val display = progressTermDisplay(entry.value) { d -> "${d.monthValue}/${d.dayOfMonth}" }
                if (display == "未設定") return@mapNotNull null
                item.label to display
            }
        MeetingPrepProgressUi(
            stageLabel = phase.stageText(),
            incomplete = incomplete,
            terms = terms,
        )
    }

    // 往來紀錄：與商機頁共用 dealTimeline（含這支手機剛整理好、尚未進快照的會議），新到舊。
    val history = if (confirmed != null) {
        dealTimeline(vault, confirmed.dealId, nowMs, z)
            .sortedWith(compareByDescending<TimelineItem> { it.date }.thenByDescending { it.atMs })
            .mapNotNull { item ->
                val label = if (item.undated || item.date == LocalDate.MIN) "" else item.date.shortDate()
                when (item.kind) {
                    TimelineKind.NOTE -> MeetingPrepHistoryRowUi(
                        key = "note:${item.noteId}",
                        title = item.title,
                        meta = metaLine(listOf(label, if (item.imported) "匯入" else "人工紀錄")),
                        draftId = null,
                        noteId = item.noteId.takeIf { it.isNotBlank() },
                    )
                    TimelineKind.MAIL -> {
                        val content = item.excerpt.ifBlank { item.title.ifBlank { "來信" } }
                        MeetingPrepHistoryRowUi(
                            key = "mail:${item.mailId}",
                            title = content,
                            meta = metaLine(listOf(label, item.title.takeIf { it.isNotBlank() && it != content }, "來信")),
                            draftId = null,
                            mailId = item.mailId.takeIf { it.isNotBlank() },
                            mailSender = item.title,
                            mailDate = label,
                        )
                    }
                    TimelineKind.UPDATE -> null
                    else -> MeetingPrepHistoryRowUi(
                        key = "draft:${item.draftId}",
                        title = item.title.ifBlank { "對話紀錄" },
                        meta = metaLine(listOf(label, "對話紀錄")),
                        draftId = item.draftId.takeIf { it.isNotBlank() },
                    )
                }
            }
    } else {
        emptyList()
    }

    // MEDDIC 小蛇卡（只有這一家有紀錄／證據時才顯示）。
    val meddicSources = snapshot?.meddicList.orEmpty().map { m ->
        val atMs = if (m.hasOccurredAt()) m.occurredAt.seconds * 1000L else 0L
        val date = if (atMs > 0L) Instant.ofEpochMilli(atMs).atZone(z).toLocalDate() else today
        val pending = if (m.hasPending()) m.pending else null
        MeddicSource(
            draftId = m.evidence.draftId,
            facetKey = m.evidence.facetKey,
            state = facetState(
                status = m.evidence.status,
                hasPending = pending != null,
                pendingStatus = pending?.status,
                answeredWith = pending?.answeredWith,
            ),
            atMs = atMs,
            date = date,
            statement = m.evidence.point,
            answer = m.answer,
        )
    }
    val meddic = if (meddicSources.isNotEmpty()) meddicCells(meddicSources) else emptyList()

    return MeetingPrepLocalUi(
        occurrenceKey = occurrenceKey,
        title = event.title,
        timeLabel = NextEventFormat.timeLabel(event.startMs, event.endMs, z),
        countdownLabel = NextEventFormat.countdown(event.startMs, nowMs),
        calendarName = calendarName,
        location = event.location?.takeIf(String::isNotBlank),
        attendees = attendees,
        description = event.description?.takeIf(String::isNotBlank),
        confirmed = confirmed,
        availableDeals = availableMeetingDeals(),
        openTodos = openTodos,
        progress = progress,
        history = history,
        meddicCells = meddic,
    )
}

/** 呼叫 `POST /v1/meeting-prep`：只送標題與已確認商機編號，地點／參加者／備註絕不離開手機。 */
internal suspend fun MissyRepository.fetchMeetingPrepRemote(occurrenceKey: String): Result<MeetingPrepResponse> {
    val event = calendarEventByKey(occurrenceKey) ?: return Result.failure(IllegalStateException("找不到這場會議"))
    val api = cloudApi ?: return Result.failure(IllegalStateException("目前無法連線"))
    val confirmed = meetingMappingStore().resolve(event)
    val today = Instant.ofEpochMilli(clock.nowMs()).atZone(zone()).toLocalDate().toString()
    val request = buildMeetingPrepRequest(
        event = event,
        confirmedDealId = confirmed?.dealId.orEmpty(),
        today = today,
    )
    return try {
        val response = api.meetingPrep(request)
        meetingMappingStore().saveCachedResponse(occurrenceKey, response)
        Result.success(response)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Result.failure(error)
    }
}
