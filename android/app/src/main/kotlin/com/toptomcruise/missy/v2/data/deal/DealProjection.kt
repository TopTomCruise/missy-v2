package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.BrandFact
import com.toptomcruise.missy.v2.BrandFactSourceKind
import com.toptomcruise.missy.v2.BrandFactState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.confirmedAtOrNull
import com.toptomcruise.missy.v2.laterUntilOrNull
import com.toptomcruise.missy.v2.occurredAtOrNull
import com.toptomcruise.missy.v2.sourceOrNull
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.draft.toEpochMs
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
    ): BrandPageUi =
        BrandPageUi(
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
            ),
        )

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
        // 等復原／送出中先照使用者的動作顯示；新品牌沒有案子、或復原到原本未歸，都是未歸案。
        val status = when {
            crossTarget != null -> if (crossTarget.newBrand) {
                DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_UNASSIGNED
            } else {
                crossTarget.placement.status
            }
            pendingTarget != null -> DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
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
        }?.let { event -> summaryOf(vault, brandId, event.fromDealId, event.fromShortName, nowMs, displayFact) }
        val wakeAt = vault.setting("deal_snooze:$draftId")?.toLongOrNull()
        return DraftDealUi(
            brandId = brandId,
            brandDisplayName = brandDisplayName,
            dealId = dealId,
            shortName = shortName,
            status = status,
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
    private fun brandGroups(vault: Vault, brandId: String): List<BrandDealGroupUi> {
        val pending = vault.pendingDealIds()
        val groups = LinkedHashMap<String, MutableList<DealOptionUi>>()
        val names = LinkedHashMap<String, String>()
        for (deal in vault.allDeals()) {
            if (deal.dealId.isBlank() || deal.dealId.startsWith("local_") || deal.dealId in pending) continue
            groups.getOrPut(deal.brandId) { mutableListOf() } += DealOptionUi(deal.dealId, deal.shortName)
            if (names[deal.brandId].isNullOrBlank() && deal.brandDisplayName.isNotBlank()) {
                names[deal.brandId] = deal.brandDisplayName
            }
        }
        // 比照雲端 visibleBrandRows：草稿的備用「未命名品牌」未確認前不是可選品牌；
        // 新品牌剛歸到、還沒開案時只有草稿上有真名字，選品牌面板也要列得出來。
        for (row in vault.allDrafts()) {
            val draft = runCatching { vault.draft(row.draft_id) }.getOrNull() ?: continue
            val id = draft.brandId
            if (id.isBlank()) continue
            val named = draft.brandDisplayName.isNotBlank() && draft.brandDisplayName != "未命名品牌"
            val confirmed = draft.brandAssignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_CONFIRMED
            if (!named && !confirmed) continue
            groups.getOrPut(id) { mutableListOf() }
            if (names[id].isNullOrBlank() && draft.brandDisplayName.isNotBlank()) {
                names[id] = draft.brandDisplayName
            }
        }
        // 票 #246：雲端 GET /v1/brands 的目錄（沒有會議的新品牌）併進來，用品牌編號去重；
        // 沒有案子的品牌照樣列成一組，面板上可選，不再只從草稿與案子推。
        for (brand in vault.brandCache()) {
            val id = brand.brandId
            if (id.isBlank() || id in groups) continue
            groups[id] = mutableListOf()
            if (names[id].isNullOrBlank() && brand.displayName.isNotBlank()) names[id] = brand.displayName
        }
        val ordered = LinkedHashMap<String, MutableList<DealOptionUi>>()
        groups[brandId]?.let { ordered[brandId] = it }
        for ((id, deals) in groups) if (id != brandId) ordered[id] = deals
        return ordered.map { (id, deals) ->
            BrandDealGroupUi(
                brandId = id,
                brandDisplayName = names[id].orEmpty(),
                deals = deals,
            )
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
    ): List<DealSummaryUi> {
        val deals = vault.dealsForBrand(brandId)
        val result = deals.map { deal ->
            summaryOf(vault, brandId, deal.dealId, deal.shortName, nowMs, displayFact, factActions, factSync, displayTodo, todoActions, todoSync)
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

    private fun summaryOf(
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
    ): DealSummaryUi {
        val drafts = localDrafts(vault)
        val localDraftDeals = drafts.associate { (draftId, draft) -> draftId to draft.dealId }
        val factsOfDraft: Map<String, String> = buildMap {
            for ((draftId, draft) in drafts) {
                for (pending in draft.pendingList) put(pending.pendingId, draftId)
                for (fact in draft.brandFactsList) {
                    if (fact.pendingId.isNotBlank()) put(fact.pendingId, draftId)
                }
            }
        }
        val localTodoIds = HashSet<String>()
        val localTodos = LinkedHashMap<String, DealTodoUi>()
        for ((draftId, draft) in drafts) {
            if (draft.dealId != dealId) continue
            for (todo in vault.todos(draftId)) {
                localTodoIds += todo.todoId
                // 跟草稿頁、首頁共用同一個稍後喚回規則：完成／移除／未到喚回時間的不列，到點就回來。
                val shown = visibleTodo(displayTodo(todo), nowMs) ?: continue
                localTodos[shown.todoId] = dealTodo(shown, todoActions, todoSync)
            }
        }
        // 事實以 fact_id 為鍵：快照是雲端的真相，本機舊 payload 不能把它蓋回希望。
        val facts = LinkedHashMap<String, DealFactUi>()
        val todos = LinkedHashMap<String, DealTodoUi>()
        val snapshot = vault.dealSnapshot(dealId)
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
                putFact(facts, fact, nowMs, factActions, factSync)
            }
            for (todo in snapshot.todosList) {
                val assigned = localDraftDeals[todo.draftId]
                if (assigned != null && assigned != dealId) continue
                if (todo.todoId in localTodoIds) continue
                if (assigned == dealId && vault.todos(todo.draftId).isNotEmpty()) continue
                val shown = visibleTodo(displayTodo(todo), nowMs) ?: continue
                todos[shown.todoId] = dealTodo(shown, todoActions, todoSync)
            }
        }
        for ((_, draft) in drafts) {
            if (draft.dealId != dealId) continue
            for (source in draft.brandFactsList) {
                if (source.text.isBlank()) continue
                val fact = displayFact(source)
                // 快照已有的同一筆（含剛補答的答案）一律以雲端為準，不讓本機舊 payload 蓋回來。
                if (facts.containsKey(fact.brandFactId)) continue
                putFact(facts, fact, nowMs, factActions, factSync)
            }
        }
        for ((id, todo) in localTodos) todos[id] = todo
        // 已歸到這個案子的草稿，若快照尚未回來，仍看得到它的待辦與事實（離線可讀）。
        return DealSummaryUi(
            dealId = dealId,
            shortName = shortName.ifBlank { snapshot?.deal?.shortName.orEmpty() },
            facts = facts.values.toList(),
            todos = todos.values.toList(),
        )
    }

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
    ) {
        val existing = into[fact.brandFactId]
        if (existing != null && existing.revision > fact.revision) return
        into[fact.brandFactId] = dealFact(fact, nowMs, factActions, factSync)
    }

    /** 缺欄位（舊資料）與保留值都當已確認；客戶希望才需要問「要不要改成已確認」。 */
    private fun dealFact(
        fact: BrandFact,
        nowMs: Long,
        factActions: (String) -> FactActionAvailability,
        factSync: (String) -> MutationSyncUi?,
    ): DealFactUi {
        val state = when (fact.state) {
            BrandFactState.BRAND_FACT_STATE_CUSTOMER_HOPE -> DealFactState.CUSTOMER_HOPE
            else -> DealFactState.CONFIRMED
        }
        val laterUntilMs = fact.laterUntilOrNull?.let { it.toEpochMs() }
        val source = fact.source
        return DealFactUi(
            factId = fact.brandFactId,
            text = fact.text,
            state = state,
            source = source
                ?.takeIf { it.kind == BrandFactSourceKind.BRAND_FACT_SOURCE_KIND_MEETING && it.draftId.isNotBlank() }
                ?.let {
                    DealFactSourceUi(
                        draftId = it.draftId,
                        quote = it.quote,
                        startMs = it.startMs,
                        occurredAtMs = it.occurredAtOrNull?.let { at -> at.toEpochMs() },
                    )
                },
            confirmedAtMs = fact.confirmedAtOrNull?.let { it.toEpochMs() },
            laterUntilMs = laterUntilMs,
            revision = fact.revision,
            asksNow = state == DealFactState.CUSTOMER_HOPE && (laterUntilMs == null || laterUntilMs <= nowMs),
            actions = factActions(fact.brandFactId),
            sync = factSync(fact.brandFactId),
        )
    }

    private fun dealTodo(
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
        return DealTodoUi(
            todoId = todo.todoId,
            text = todo.text,
            dueDate = date,
            done = todo.state == TodoState.TODO_STATE_DONE,
            actions = todoActions(todo.todoId),
            sync = todoSync(todo.todoId),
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
