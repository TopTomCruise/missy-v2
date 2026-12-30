package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.data.domain.meddicCells
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.completedProgress
import com.toptomcruise.missy.v2.data.domain.stageProgressSuggestion
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.data.timeline.dealTimeline
import com.toptomcruise.missy.v2.data.timeline.timelineSpine
import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSource
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.ExpectedCloseBasis
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentSource
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAutoAssignmentState
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoAutoState
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.confirmedAtOrNull
import com.toptomcruise.missy.v2.laterUntilOrNull
import com.toptomcruise.missy.v2.occurredAtOrNull
import com.toptomcruise.missy.v2.sourceOrNull
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.state.DealDataState
import com.toptomcruise.missy.v2.data.state.DealTodoCloseUi
import com.toptomcruise.missy.v2.data.state.BrandDealGroupUi
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.DealChoiceUi
import com.toptomcruise.missy.v2.data.state.DealFactSourceUi
import com.toptomcruise.missy.v2.data.state.DealFactState
import com.toptomcruise.missy.v2.data.state.DealFactUi
import com.toptomcruise.missy.v2.data.state.DealOptionUi
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.DealTodoUi
import com.toptomcruise.missy.v2.data.state.DraftDealUi
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 品牌／案子畫面的唯一投影：同一個品牌底下每個案子只看到自己的最新事實與待辦。
 *
 * 樂觀歸案的關鍵在這裡：本機草稿被改到哪一案，這一場的待辦與事實就跟著出現在那一案，
 * 原案不再看得到它們；不是等雲端快照回來才換，也不會在舊案留下殘影。
 * 所有契約欄位都直接讀 contract/gen/kotlin 的 Draft／DealSnapshot 生成型別。
 */
object DealProjection {
    fun brandPage(
        vault: Vault,
        brandId: String,
        nowMs: Long,
        zone: ZoneId,
        displayFact: (BrandFact) -> BrandFact = { it },
        factActions: (String) -> FactActionAvailability = { FactActionAvailability.None },
        factSync: (String) -> MutationSyncUi? = { null },
        displayTodo: (com.toptomcruise.missy.v2.TodoCard) -> com.toptomcruise.missy.v2.TodoCard = { it },
        todoActions: (String) -> TodoActionAvailability = { TodoActionAvailability.None },
        todoSync: (String) -> MutationSyncUi? = { null },
        updateOverlay: (String) -> DealUpdateOverlay? = { null },
        statusUpdateRevision: Long = 0,
        dataState: (String) -> DealDataState = { DealDataState.READY },
        listState: () -> DealDataState = { DealDataState.READY },
    ): BrandPageUi {
        // 跟案子一樣先讀狀態再讀資料，兩次讀取之間清單落地才不會配成「讀到了、沒有案子」。
        val data = listState()
        return BrandPageUi(
            brandId = brandId,
            brandDisplayName = brandDisplayNameOf(vault, brandId),
            deals = summaries(
                vault,
                brandId,
                nowMs,
                displayFact,
                factActions,
                factSync,
                displayTodo,
                todoActions,
                todoSync,
                updateOverlay,
                dataState,
            ).map { withTimeline(vault, it, nowMs, zone) },
            statusUpdateRevision = statusUpdateRevision,
            data = data,
            brandNote = vault.brandCache().firstOrNull { it.brandId == brandId }?.note,
        )
    }

    /** 票 #396、#411：往來與 MEDDIC 只有品牌頁與商機頁要看，選案清單不算。 */
    private fun withTimeline(vault: Vault, summary: DealSummaryUi, nowMs: Long, zone: ZoneId): DealSummaryUi {
        val reads = dealMeetingReads(vault, summary.dealId)
        val meddic = meddicCells(dealMeddicSources(vault, summary.dealId, zone, reads))
        return summary.copy(
            timeline = timelineSpine(
                dealTimeline(vault, summary.dealId, nowMs, zone),
                Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate(),
            ),
            appliedUpdates = reads.snapshot?.appliedUpdatesList.orEmpty(),
            meddic = meddic,
            progress = progressOf(vault, summary, meddic, reads, Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()),
            autoActions = reads.snapshot?.autoActionsList.orEmpty(),
        )
    }

    /** 票 #413：推進清單的完成與階段建議，會議與小蛇卡那幾項現算不另存。 */
    private fun progressOf(
        vault: Vault,
        summary: DealSummaryUi,
        meddic: List<MeddicCell>,
        reads: DealMeetingReads,
        today: LocalDate,
    ): DealProgressUi? {
        val progress = reads.snapshot?.progress ?: return null
        val done = completedProgress(progress.entriesList, meddic, dealHasMeeting(vault, reads))
        return DealProgressUi(
            revision = progress.revision,
            entries = progress.entriesList.associateBy { it.itemId },
            done = done,
            suggestion = stageProgressSuggestion(summary.stage, done, progress.dismissedItemIdsList),
            today = today,
            candidates = progress.candidatesList,
        )
    }

    /** 品牌名稱只讀雲端回傳的 Deal／Draft brand_display_name，不在本機推測或快取。 */
    private fun brandDisplayNameOf(vault: Vault, brandId: String): String {
        val fromDeal = vault.dealsForBrand(brandId)
            .asSequence()
            .map { it.brandDisplayName }
            .firstOrNull { it.isNotBlank() }
        if (fromDeal != null) return fromDeal
        val fromDealSnapshot = vault.dealsForBrand(brandId)
            .asSequence()
            .mapNotNull { vault.dealSnapshot(it.dealId)?.deal?.brandDisplayName?.takeIf(String::isNotBlank) }
            .firstOrNull()
        if (fromDealSnapshot != null) return fromDealSnapshot
        val fromDraft = localDrafts(vault)
            .asSequence()
            .map { (_, draft) -> draft }
            .firstOrNull { it.brandId == brandId && it.brandDisplayName.isNotBlank() }
            ?.brandDisplayName
        if (!fromDraft.isNullOrBlank()) return fromDraft
        // 票 #246：沒有會議也沒有案子的新品牌，名字只在雲端品牌目錄快取裡。
        return vault.brandCache().firstOrNull { it.brandId == brandId }?.displayName.orEmpty()
    }

    /** 可被選入的案子：只限同品牌、已拿到雲端 id 且不在本機暫存（pending／local_）的案子。 */
    private fun selectableSummaries(
        vault: Vault,
        brandId: String,
        nowMs: Long,
        displayFact: (BrandFact) -> BrandFact,
        factActions: (String) -> FactActionAvailability = { FactActionAvailability.None },
        factSync: (String) -> MutationSyncUi? = { null },
    ): List<DealSummaryUi> =
        summaries(vault, brandId, nowMs, displayFact, factActions, factSync).filter { summary ->
            summary.dealId.isNotBlank() &&
                !summary.dealId.startsWith("local_") &&
                vault.dealRow(summary.dealId)?.pending == 0L
        }

    fun draftDealUi(
        vault: Vault,
        draftId: String,
        nowMs: Long,
        zone: ZoneId,
        crossBrand: CrossBrandAssignment? = null,
        assignment: OnlineDealAssignment? = null,
        assignmentActions: DealAssignmentAvailability = DealAssignmentAvailability.None,
        displayFact: (BrandFact) -> BrandFact = { it },
        newBrandName: String = "",
        newBrandError: String? = null,
    ): DraftDealUi? {
        val draft = runCatching { vault.draft(draftId) }.getOrNull() ?: return null
        val hasDealData = draft.dealId.isNotBlank() || draft.dealShortName.isNotBlank() ||
            draft.suggestedDealShortName.isNotBlank() ||
            draft.assignmentStatus != DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNSPECIFIED
        if (!hasDealData) return null
        // 跨品牌選案或歸案已經選了、還沒收到雲端回覆：畫面先照使用者的動作顯示（本機資料不動）。
        val crossTarget = crossBrand?.takeIf { it.showsTarget }
        val pendingTarget = assignment?.takeIf { it.showsTarget }
        val brandId = crossTarget?.targetBrandId?.takeIf { it.isNotBlank() } ?: draft.brandId
        val brandDisplayName = crossTarget?.targetBrandDisplayName?.takeIf { it.isNotBlank() } ?: draft.brandDisplayName
        val dealId = crossTarget?.targetDealId ?: pendingTarget?.displayDealId ?: draft.dealId
        val shortName = crossTarget?.targetDealShortName ?: pendingTarget?.displayShortName ?: draft.dealShortName
        val autoAssigned = crossTarget == null && pendingTarget == null &&
            draft.autoAssignmentState == DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED
        val brandByMissy = crossTarget == null && pendingTarget == null && draft.autoActionsEnabled && dealId.isBlank() &&
            draft.brandAssignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED &&
            draft.brandAssignmentSource == DraftAssignmentSource.DRAFT_ASSIGNMENT_SOURCE_MODEL
        // 等復原／送出中先照使用者的動作顯示；新品牌沒有案子、或復原到原本未歸，都是未歸案。
        val status = when {
            crossTarget != null -> if (crossTarget.newBrand) {
                DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
            } else {
                crossTarget.placement.status
            }
            pendingTarget != null -> DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            autoAssigned -> DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            else -> draft.assignmentStatus
        }
        val selectable = selectableSummaries(vault, brandId, nowMs, displayFact)
        val choices = selectable
            .filter { it.dealId != dealId }
            .map { summary ->
                DealChoiceUi(
                    dealId = summary.dealId,
                    brandId = brandId,
                    shortName = summary.shortName,
                    factCount = summary.facts.size,
                    todoCount = summary.todos.size,
                )
            }
        val allChoices = selectable.map { summary ->
            DealChoiceUi(
                dealId = summary.dealId,
                brandId = brandId,
                shortName = summary.shortName,
                factCount = summary.facts.size,
                todoCount = summary.todos.size,
            )
        }
        val last = if (crossTarget == null && pendingTarget == null) {
            DealLastEvent.parse(vault.setting("deal_last:$draftId"))
        } else {
            null
        }
        val previous = last?.takeIf {
            it.fromDealId.isNotBlank() && it.fromDealId != dealId && it.toDealId == dealId
        }?.let { event -> summaryOf(vault, brandId, event.fromDealId, event.fromShortName, nowMs, displayFact, dataState = { DealDataState.READY }) }
        val wakeAt = vault.setting("deal_snooze:$draftId")?.toLongOrNull()
        return DraftDealUi(
            brandId = brandId,
            brandDisplayName = brandDisplayName,
            dealId = dealId,
            shortName = shortName,
            status = status,
            autoAssigned = autoAssigned,
            brandByMissy = brandByMissy,
            suggestedShortName = draft.suggestedDealShortName,
            choices = choices,
            allChoices = allChoices,
            snoozedLabel = wakeAt?.takeIf { it > nowMs }?.let { formatSnooze(it, nowMs, zone) },
            previousDeal = previous,
            brandGroups = brandGroups(vault, brandId),
            crossBrandSending = crossBrand?.phase == CrossBrandPhase.SENDING,
            crossBrandRetryId = crossBrand?.takeIf { it.phase == CrossBrandPhase.FAILED }?.clientMutationId,
            crossBrandRejection = crossBrand?.takeIf { it.phase == CrossBrandPhase.FAILED }?.rejection,
            crossBrandError = crossBrand?.takeIf { it.newBrand && it.phase == CrossBrandPhase.FAILED }?.failureMessage,
            newBrandName = newBrandName,
            newBrandError = newBrandError,
            assignmentActions = assignmentActions,
            assignmentSending = assignment?.phase == OnlineActionPhase.SENDING,
            assignmentRetryId = assignment?.takeIf { it.phase == OnlineActionPhase.FAILED }?.clientMutationId,
            assignmentRejection = assignment?.takeIf { it.phase == OnlineActionPhase.FAILED }?.rejection,
            newDealName = vault.setting(dealNewNameKey(draftId)).orEmpty(),
        )
    }

    /**
     * 選案清單的分組：這個帳號所有品牌的案子，猜到的（這一場目前的）品牌排第一組，
     * 其餘照案子的建立順序；同一品牌内也照建立順序。本地暫存案（尚未拿到雲端 id）不列。
     */
    fun brandGroups(vault: Vault, brandId: String): List<BrandDealGroupUi> {
        val selectable = vault.selectableBrandNames()
        val pending = vault.pendingDealIds()
        val groups = LinkedHashMap<String, MutableList<DealOptionUi>>()
        for (deal in vault.allDeals()) {
            if (deal.dealId.isBlank() || deal.dealId.startsWith("local_") || deal.dealId in pending) continue
            if (deal.brandId !in selectable) continue
            groups.getOrPut(deal.brandId) { mutableListOf() } += DealOptionUi(deal.dealId, deal.shortName)
        }
        for (row in vault.allDrafts()) {
            val draft = runCatching { vault.draft(row.draft_id) }.getOrNull() ?: continue
            if (draft.brandId in selectable) groups.getOrPut(draft.brandId) { mutableListOf() }
        }
        for (id in selectable.keys) groups.getOrPut(id) { mutableListOf() }
        val ordered = LinkedHashMap<String, MutableList<DealOptionUi>>()
        groups[brandId]?.let { ordered[brandId] = it }
        for ((id, deals) in groups) if (id != brandId) ordered[id] = deals
        return ordered.map { (id, deals) ->
            BrandDealGroupUi(brandId = id, brandDisplayName = selectable[id].orEmpty(), deals = deals)
        }
    }

    fun summaries(
        vault: Vault,
        brandId: String,
        nowMs: Long,
        displayFact: (BrandFact) -> BrandFact = { it },
        factActions: (String) -> FactActionAvailability = { FactActionAvailability.None },
        factSync: (String) -> MutationSyncUi? = { null },
        displayTodo: (com.toptomcruise.missy.v2.TodoCard) -> com.toptomcruise.missy.v2.TodoCard = { it },
        todoActions: (String) -> TodoActionAvailability = { TodoActionAvailability.None },
        todoSync: (String) -> MutationSyncUi? = { null },
        updateOverlay: (String) -> DealUpdateOverlay? = { null },
        dataState: (String) -> DealDataState = { DealDataState.READY },
    ): List<DealSummaryUi> {
        val deals = vault.dealsForBrand(brandId)
        val result = deals.map { deal ->
            summaryOf(vault, brandId, deal.dealId, deal.shortName, nowMs, displayFact, factActions, factSync, displayTodo, todoActions, todoSync, updateOverlay, dataState)
        }.toMutableList()
        // 草稿已歸到這個品牌、但案子清單快取還沒有它時，補一個暫存卡（例如離線開新案剛回執前）。
        val listed = deals.map { it.dealId }.toMutableSet()
        val localDrafts = localDrafts(vault)
        for ((_, draft) in localDrafts) {
            if (draft.dealId.isBlank() || draft.dealId in listed) continue
            if (draft.brandId != brandId) continue
            val summary = summaryOf(
                vault,
                brandId,
                draft.dealId,
                draft.dealShortName,
                nowMs,
                displayFact,
                factActions,
                factSync,
                displayTodo,
                todoActions,
                todoSync,
                updateOverlay,
                dataState = dataState,
            )
            if (summary.facts.isNotEmpty() || summary.todos.isNotEmpty()) {
                result += summary
                listed += draft.dealId
            }
        }
        return result
    }

    private fun localDrafts(vault: Vault): List<Pair<String, Draft>> = vault.allDrafts().mapNotNull { row ->
        runCatching { row.draft_id to vault.draft(row.draft_id) }.getOrNull()
    }

    internal fun summaryOf(
        vault: Vault,
        brandId: String,
        dealId: String,
        shortName: String,
        nowMs: Long,
        displayFact: (BrandFact) -> BrandFact,
        factActions: (String) -> FactActionAvailability = { FactActionAvailability.None },
        factSync: (String) -> MutationSyncUi? = { null },
        displayTodo: (com.toptomcruise.missy.v2.TodoCard) -> com.toptomcruise.missy.v2.TodoCard = { it },
        todoActions: (String) -> TodoActionAvailability = { TodoActionAvailability.None },
        todoSync: (String) -> MutationSyncUi? = { null },
        updateOverlay: (String) -> DealUpdateOverlay? = { null },
        // 不給預設值：漏傳會讓「還沒讀到」寫成「沒有」（票 #337）。
        dataState: (String) -> DealDataState,
    ): DealSummaryUi {
        // 狀態要在快照之前讀：反過來的話，兩次讀取之間快照落地會變成「讀到了」配空清單。
        val data = dataState(dealId)
        // 先讀案子快照再讀本機表：套用交易提交後才讀到新快照時，後面本機列一定也已是新版，
        // 不會出現「新快照＋舊本機列」的混搭畫面（票 #297）。
        val snapshot = vault.dealSnapshot(dealId)
        // 階段只認商機清單那一份：改階段的回執先寫那裡，快照可能還是舊的。
        val stored = vault.deal(dealId)
        val drafts = localDrafts(vault)
        val draftById = drafts.associate { (draftId, draft) -> draftId to draft }
        val localDraftDeals = drafts.associate { (draftId, draft) -> draftId to draft.dealId }
        val factsOfDraft: Map<String, String> = buildMap {
            for ((draftId, draft) in drafts) {
                for (pending in draft.pendingList) put(pending.pendingId, draftId)
                for (fact in draft.brandFactsList) {
                    if (fact.pendingId.isNotBlank()) put(fact.pendingId, draftId)
                }
            }
        }
        val localTodoCards = LinkedHashMap<String, TodoCard>()
        val localTodos = LinkedHashMap<String, DealTodoUi>()
        for ((draftId, draft) in drafts) {
            for (todo in vault.todos(draftId)) {
                val undoneSuggestion = todo.state == com.toptomcruise.missy.v2.TodoState.TODO_STATE_SUGGESTED &&
                    todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNDONE
                val belongs = if (todo.dealId.isNotBlank()) {
                    todo.dealId == dealId && !undoneSuggestion
                } else {
                    draft.dealId == dealId &&
                        todo.autoState == com.toptomcruise.missy.v2.TodoAutoState.TODO_AUTO_STATE_UNSPECIFIED &&
                        draft.autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_UNSPECIFIED
                }
                if (!belongs) continue
                localTodoCards[todo.todoId] = todo
                // 跟草稿頁、首頁共用同一個稍後喚回規則；被更新狀況收掉的那張留成收據。
                val shown = dealVisibleTodo(displayTodo(todo), nowMs) ?: continue
                localTodos[shown.todoId] = todoRow(shown, todoActions, todoSync)
            }
        }
        // 沒有草稿的本機手動待辦也要進商機頁與會前準備，跟快照用同一個版號規則收斂。
        for (todo in vault.allTodos()) {
            if (todo.draftId.isNotBlank() || todo.dealId != dealId || todo.todoId in localTodoCards) continue
            localTodoCards[todo.todoId] = todo
            val shown = dealVisibleTodo(displayTodo(todo), nowMs) ?: continue
            localTodos[shown.todoId] = todoRow(shown, todoActions, todoSync)
        }
        // 事實以 fact_id 為鍵：快照是雲端的真相，本機舊 payload 不能把它蓋回希望。
        val facts = LinkedHashMap<String, DealFactUi>()
        val todos = LinkedHashMap<String, DealTodoUi>()
        if (snapshot != null) {
            for (source in snapshot.factsList) {
                if (source.text.isBlank()) continue
                val fact = displayFact(source)
                val owner = factsOfDraft[fact.pendingId]
                    ?: fact.source?.draftId?.takeIf { it.isNotBlank() }
                if (owner != null) {
                    val assigned = localDraftDeals[owner]
                    // 這一場已改到別的案子：原案的快照不能再留下它的事實。
                    if (assigned != null && assigned != dealId) continue
                }
                putFact(facts, fact, nowMs, factActions, factSync, vault, draftById)
            }
            for (todo in snapshot.todosList) {
                val assigned = localDraftDeals[todo.draftId]
                val localCard = localTodoCards[todo.todoId]
                if (localCard != null) {
                    // 快照與本機列恰好在同一個套用交易的提交前後被讀到（票 #297）：
                    // 版號大的那一份才算數，不能讓較舊的本機列蓋掉已收掉的收據。
                    if (todo.revision <= localCard.revision) continue
                    localTodos.remove(todo.todoId)
                } else if (assigned == dealId && vault.todos(todo.draftId).isNotEmpty()) {
                    continue
                }
                // 復原收回的建議待辦可能已跟著解除歸屬：舊快照裡的那一筆不能再留在原商機（票 #577）。
                val undone = vault.todo(todo.todoId)?.takeIf {
                    it.state == TodoState.TODO_STATE_SUGGESTED && it.autoState == TodoAutoState.TODO_AUTO_STATE_UNDONE
                }
                if (undone != null && undone.revision >= todo.revision) continue
                // 手動案（draft_id 留空）的待辦也存在 todo_card：本機最新狀態優先於快照，
                // 按完成／稍後／移除的回執落地後才不會被舊快照蓋回未完成而復活。
                val current = if (todo.draftId.isBlank()) vault.todo(todo.todoId) ?: todo else todo
                val shown = dealVisibleTodo(displayTodo(current), nowMs) ?: continue
                todos[shown.todoId] = todoRow(shown, todoActions, todoSync)
            }
        }
        for ((_, draft) in drafts) {
            if (draft.dealId != dealId) continue
            for (source in draft.brandFactsList) {
                if (source.text.isBlank()) continue
                val fact = displayFact(source)
                // 快照已有的同一筆（含剛補答的答案）一律以雲端為準，不讓本機舊 payload 蓋回來。
                if (facts.containsKey(fact.brandFactId)) continue
                putFact(facts, fact, nowMs, factActions, factSync, vault, draftById)
            }
        }
        for ((id, todo) in localTodos) todos[id] = todo
        var expectedClose = snapshot?.expectedClose
        val overlay = updateOverlay(dealId)
        if (overlay != null) {
            for (item in overlay.pending) {
                when (item.kind) {
                    DealUpdateOverlayKind.ADD_FACT -> {
                        val id = "pending_update_${item.suggestionId}_${item.index}"
                        if (id !in facts) {
                            val added = BrandFact.newBuilder()
                                .setWorkspaceId(snapshot?.workspaceId.orEmpty())
                                .setBrandId(brandId)
                                .setDealId(dealId)
                                .setBrandFactId(id)
                                .setText(item.text)
                                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                                .setRevision(0)
                                .setCreatedAt(timestampFromEpochMillis(item.timeMs))
                                .setSource(supplementSource(item.quote, item.timeMs))
                                .build()
                            putFact(facts, added, nowMs, factActions, factSync, vault, draftById)
                        }
                    }
                    DealUpdateOverlayKind.REPLACE_FACT -> {
                        val existing = facts[item.targetId]
                        if (existing != null && existing.revision == item.baseRevision) {
                            facts[item.targetId] = existing.copy(
                                text = item.text,
                                source = DealFactSourceUi("", item.quote.trim('「', '」'), 0, item.timeMs, isBusinessSupplement = true),
                                laterUntilMs = null,
                                asksNow = existing.state == DealFactState.CUSTOMER_HOPE,
                                actions = FactActionAvailability.None,
                                sync = null,
                            )
                        }
                    }
                    DealUpdateOverlayKind.CLOSE_TODO -> {
                        val existing = todos[item.targetId]
                        if (existing != null && !existing.done && existing.revision == item.baseRevision) {
                            todos[item.targetId] = existing.copy(
                                done = true,
                                actions = TodoActionAvailability.None,
                                sync = null,
                                closeSource = DealTodoCloseUi(item.suggestionId, item.quote, item.timeMs),
                            )
                        }
                    }
                    DealUpdateOverlayKind.ADD_TODO -> {
                        val id = "pending_todo_${item.suggestionId}_${item.index}"
                        if (id !in todos) {
                            todos[id] = DealTodoUi(
                                todoId = id,
                                text = item.text,
                                dueDate = item.dueDate.takeIf { it.isNotBlank() },
                                revision = 0,
                                actions = TodoActionAvailability.None,
                                sync = null,
                            )
                        }
                    }
                    DealUpdateOverlayKind.ANSWER_PENDING -> {
                        val id = "pending_answer_${item.suggestionId}_${item.index}"
                        // 手機已經知道這題不是待查了（Tom 自己答過、或雲端回來了）：雲端不會套用，不畫回答（票 #328）。
                        if (id !in facts && !pendingClosed(vault, snapshot, item.targetId)) {
                            val added = BrandFact.newBuilder()
                                .setWorkspaceId(snapshot?.workspaceId.orEmpty())
                                .setBrandId(brandId)
                                .setDealId(dealId)
                                .setBrandFactId(id)
                                .setPendingId(item.targetId)
                                .setText(item.text)
                                .setState(BrandFactState.BRAND_FACT_STATE_CONFIRMED)
                                .setRevision(0)
                                .setCreatedAt(timestampFromEpochMillis(item.timeMs))
                                .build()
                            putFact(facts, added, nowMs, factActions, factSync, vault, draftById)
                        }
                    }
                    DealUpdateOverlayKind.UPDATE_TODO -> {
                        val existing = todos[item.targetId]
                        if (existing != null && !existing.done) {
                            todos[item.targetId] = existing.copy(
                                text = item.text.takeIf { it.isNotBlank() } ?: existing.text,
                                dueDate = item.dueDate.takeIf { it.isNotBlank() } ?: existing.dueDate,
                                actions = TodoActionAvailability.None,
                                sync = null,
                            )
                        }
                    }
                    DealUpdateOverlayKind.REVISE_LETTER, DealUpdateOverlayKind.RENAME_BRAND, DealUpdateOverlayKind.SET_PROGRESS -> Unit
                    // 套用中先照按下的樣子顯示（雲端套用後算使用者定的）。
                    DealUpdateOverlayKind.SET_EXPECTED_CLOSE -> expectedClose = expectedClose?.toBuilder()
                        ?.setDate(item.text)
                        ?.setOrigin(ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_HUMAN)
                        ?.setBasis(ExpectedCloseBasis.newBuilder().setSuggestionId(item.suggestionId).setQuote(item.quote))
                        ?.clearSuggestion()
                        ?.build()
                }
            }
            if (overlay.freshClosedTodoIds.isNotEmpty()) {
                for ((id, todo) in todos) {
                    if (todo.closeSource != null && id in overlay.freshClosedTodoIds) {
                        todos[id] = todo.copy(justClosedByUpdate = true)
                    }
                }
            }
        }
        // 已歸到這個案子的草稿，若快照尚未回來，仍看得到它的待辦與事實（離線可讀）。
        return DealSummaryUi(
            dealId = dealId,
            shortName = shortName.ifBlank { snapshot?.deal?.shortName.orEmpty() },
            facts = facts.values.toList(),
            todos = todos.values.toList(),
            updateSkipped = overlay?.skipped.orEmpty(),
            data = data,
            stage = stored?.stage?.toPhase() ?: DealPhase.PROSPECT,
            stageHistory = stored?.stageHistoryList.orEmpty(),
            expectedClose = expectedClose,
        )
    }

    private fun pendingClosed(vault: Vault, snapshot: DealSnapshot?, pendingId: String): Boolean {
        if (snapshot?.factsList?.any { it.pendingId == pendingId && it.text.isNotBlank() } == true) return true
        val status = vault.pendingCard(pendingId)?.question?.status ?: return false
        return status != PendingStatus.PENDING_STATUS_OPEN
    }

    private fun supplementSource(quote: String, timeMs: Long): BrandFactSource =
        BrandFactSource.newBuilder()
            .setKind(BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT)
            .setQuote(quote)
            .setOccurredAt(timestampFromEpochMillis(timeMs))
            .build()

    private fun dealVisibleTodo(
        todo: com.toptomcruise.missy.v2.TodoCard,
        nowMs: Long,
    ): com.toptomcruise.missy.v2.TodoCard? =
        if (todo.state == TodoState.TODO_STATE_DONE && todo.hasCloseSource()) todo else visibleTodo(todo, nowMs)

    /** 同一套稍後喚回規則：到期回不來的不替使用者加入，時間到就回到清單。 */
    private fun visibleTodo(
        todo: com.toptomcruise.missy.v2.TodoCard,
        nowMs: Long,
    ): com.toptomcruise.missy.v2.TodoCard? = TodoSnooze.visible(listOf(todo), nowMs).firstOrNull()

    /** 同一筆事實出現兩份（雲端快照與本機草稿各一份）時，版號大的那一份才算數。 */
    private fun putFact(
        into: MutableMap<String, DealFactUi>,
        fact: BrandFact,
        nowMs: Long,
        factActions: (String) -> FactActionAvailability,
        factSync: (String) -> MutationSyncUi?,
        vault: Vault? = null,
        draftById: Map<String, com.toptomcruise.missy.v2.Draft> = emptyMap(),
    ) {
        val existing = into[fact.brandFactId]
        if (existing != null && existing.revision > fact.revision) return
        into[fact.brandFactId] = dealFact(fact, nowMs, factActions, factSync, vault, draftById)
    }

    /** 缺欄位（舊資料）與保留值都當已確認；客戶希望才需要問「要不要改成已確認」。 */
    private fun dealFact(
        fact: BrandFact,
        nowMs: Long,
        factActions: (String) -> FactActionAvailability,
        factSync: (String) -> MutationSyncUi?,
        vault: Vault? = null,
        draftById: Map<String, com.toptomcruise.missy.v2.Draft> = emptyMap(),
    ): DealFactUi {
        val state = when (fact.state) {
            BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE -> DealFactState.CUSTOMER_HOPE
            else -> DealFactState.CONFIRMED
        }
        val laterUntilMs = fact.laterUntilOrNull?.let { it.toEpochMs() }
        fun mapSource(raw: com.toptomcruise.missy.v2.BrandFactSource): DealFactSourceUi? {
            val isSupplement = raw.kind == BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_BUSINESS_SUPPLEMENT
            val isMeeting = raw.kind == BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING && raw.draftId.isNotBlank()
            if (!isSupplement && !isMeeting) return null
            var recordingId = ""
            var deviceId = ""
            var digest = ""
            var transcriptAvailable = false
            if (isMeeting && vault != null) {
                val draft = draftById[raw.draftId] ?: runCatching { vault.draft(raw.draftId) }.getOrNull()
                if (draft != null && draft.recordingId.isNotBlank()) {
                    recordingId = draft.recordingId
                    val session = vault.session(recordingId)
                    val segments = vault.segments(recordingId)
                    digest = segments.firstOrNull { raw.startMs >= it.start_ms && raw.startMs < it.end_ms }?.local_digest.orEmpty()
                    deviceId = session?.device_id.orEmpty()
                    val lines = vault.transcriptLines(recordingId)
                    val expired = session?.transcript_expires_at?.let { Retention.isExpired(it, nowMs) } ?: false
                    transcriptAvailable = lines.isNotEmpty() && !expired
                }
            }
            return DealFactSourceUi(
                draftId = raw.draftId,
                quote = raw.quote,
                startMs = raw.startMs,
                occurredAtMs = raw.occurredAtOrNull?.let { at -> at.toEpochMs() },
                isBusinessSupplement = isSupplement,
                endMs = raw.endMs,
                recordingId = recordingId,
                deviceId = deviceId,
                localDigest = digest,
                transcriptAvailable = transcriptAvailable,
            )
        }
        val source = fact.source?.let(::mapSource)
        val allSources = fact.sourcesList.mapNotNull(::mapSource).ifEmpty { listOfNotNull(source) }
        return DealFactUi(
            factId = fact.brandFactId,
            text = fact.text,
            state = state,
            source = source,
            confirmedAtMs = fact.confirmedAtOrNull?.let { it.toEpochMs() },
            laterUntilMs = laterUntilMs,
            revision = fact.revision,
            asksNow = state == DealFactState.CUSTOMER_HOPE && (laterUntilMs == null || laterUntilMs <= nowMs),
            actions = factActions(fact.brandFactId),
            sync = factSync(fact.brandFactId),
            sources = allSources,
        )
    }

    internal fun todoRow(
        todo: com.toptomcruise.missy.v2.TodoCard,
        todoActions: (String) -> TodoActionAvailability = { TodoActionAvailability.None },
        todoSync: (String) -> MutationSyncUi? = { null },
    ): DealTodoUi {
        val due = todo.due
        val date = when {
            due.dueDate.isNotBlank() -> due.dueDate
            due.hasDueAt() && due.dueAt.seconds > 0 -> Instant.ofEpochMilli(due.dueAt.toEpochMs())
                .atZone(ZoneId.of("UTC"))
                .toLocalDate()
                .toString()
            else -> null
        }
        val close = if (todo.hasCloseSource()) {
            DealTodoCloseUi(
                suggestionId = todo.closeSource.suggestionId,
                quote = todo.closeSource.quote,
                closedAtMs = if (todo.closeSource.hasClosedAt()) todo.closeSource.closedAt.seconds * 1000 + todo.closeSource.closedAt.nanos / 1_000_000 else 0L,
            )
        } else {
            null
        }
        return DealTodoUi(
            todoId = todo.todoId,
            text = todo.text,
            dueDate = date,
            done = todo.state == TodoState.TODO_STATE_DONE,
            revision = todo.revision,
            closeSource = close,
            actions = todoActions(todo.todoId),
            sync = todoSync(todo.todoId),
            hasWakeTime = todo.hasSnoozedUntil(),
        )
    }

    private fun formatSnooze(wakeAtMs: Long, nowMs: Long, zone: ZoneId): String {
        val wake = Instant.ofEpochMilli(wakeAtMs).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val clock = wake.format(DateTimeFormatter.ofPattern("HH:mm"))
        return when (wake.toLocalDate()) {
            today -> "今天 $clock"
            today.plusDays(1) -> "明天 $clock"
            else -> "${wake.monthValue}月${wake.dayOfMonth}日 $clock"
        }
    }
}
