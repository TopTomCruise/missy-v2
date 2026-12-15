package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.DealChoiceUi
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.DealTodoUi
import com.toptomcruise.missy.v2.data.state.DraftDealUi
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 品牌／案子畫面的唯一投影：同一個品牌底下每個案子只看到自己的最新事實與待辦。
 *
 * 樂觀歸案的關鍵在這裡：本機草稿被改到哪一案，這一場的待辦與事實就跟著出現在那一案，
 * 原案不再看得到它們；不是等雲端快照回來才換，也不會在舊案留下殘影。
 */
object DealProjection {
    fun brandPage(vault: Vault, brandId: String, nowMs: Long, zone: ZoneId): BrandPageUi {
        val label = vault.brandLabel(brandId)
        return BrandPageUi(
            brandId = brandId,
            brandLabel = label,
            monogram = label?.take(1) ?: "品",
            deals = summaries(vault, brandId),
        )
    }

    fun draftDealUi(vault: Vault, draftId: String, nowMs: Long, zone: ZoneId): DraftDealUi? {
        val row = vault.draftDeal(draftId) ?: return null
        val brandId = row.brand_id
        val brandLabel = vault.brandLabel(brandId)
        val status = runCatching { DealAssignmentStatus.valueOf(row.assignment_status) }
            .getOrDefault(DealAssignmentStatus.UNSPECIFIED)
        val choices = summaries(vault, brandId)
            .filter { it.dealId.isNotBlank() && it.dealId != row.deal_id }
            .map { summary ->
                DealChoiceUi(
                    dealId = summary.dealId,
                    brandId = brandId,
                    shortName = summary.shortName,
                    brandLabel = brandLabel,
                    factCount = summary.facts.size,
                    todoCount = summary.todos.size,
                )
            }
        val allChoices = vault.allDealRows()
            .map { deal ->
                val summary = summaryOf(vault, deal.brand_id, deal.deal_id, deal.short_name)
                DealChoiceUi(
                    dealId = deal.deal_id,
                    brandId = deal.brand_id,
                    shortName = deal.short_name,
                    brandLabel = vault.brandLabel(deal.brand_id),
                    factCount = summary.facts.size,
                    todoCount = summary.todos.size,
                )
            }
        val last = DealLastEvent.parse(vault.setting("deal_last:$draftId"))
        val previous = last?.takeIf {
            it.fromDealId.isNotBlank() && it.fromDealId != row.deal_id && it.toDealId == row.deal_id
        }?.let { event ->
            summaryOf(vault, brandId, event.fromDealId, event.fromShortName)
        }
        val wakeAt = vault.setting("deal_snooze:$draftId")?.toLongOrNull()
        return DraftDealUi(
            brandId = brandId,
            brandLabel = brandLabel,
            dealId = row.deal_id,
            shortName = row.deal_short_name,
            status = status,
            suggestedShortName = row.suggested_short_name,
            choices = choices,
            allChoices = allChoices,
            snoozedLabel = wakeAt?.takeIf { it > nowMs }?.let { formatSnooze(it, nowMs, zone) },
            previousDeal = previous,
        )
    }

    fun summaries(vault: Vault, brandId: String): List<DealSummaryUi> {
        val deals = vault.dealsForBrand(brandId)
        val result = deals.map { deal -> summaryOf(vault, brandId, deal.deal_id, deal.short_name) }.toMutableList()
        // 草稿已歸到這個品牌、但案子清單快取還沒有它時，補一個暫存卡（例如離線開新案剛回執前）。
        val listed = deals.map { it.deal_id }.toMutableSet()
        for (row in vault.allDraftDeals()) {
            if (row.brand_id != brandId) continue
            if (row.deal_id.isBlank() || row.deal_id in listed) continue
            val summary = summaryOf(vault, brandId, row.deal_id, row.deal_short_name)
            if (summary.facts.isNotEmpty() || summary.todos.isNotEmpty()) {
                result += summary
                listed += row.deal_id
            }
        }
        return result
    }

    private fun summaryOf(vault: Vault, brandId: String, dealId: String, shortName: String): DealSummaryUi {
        val localDraftDeals = vault.allDraftDeals().associateBy { it.draft_id }
        val localDrafts = vault.allDrafts().mapNotNull { row ->
            runCatching { vault.draft(row.draft_id) }.getOrNull()?.let { row.draft_id to it }
        }
        val factsOfDraft: Map<String, String> = buildMap {
            for ((draftId, draft) in localDrafts) {
                for (pending in draft.pendingList) put(pending.pendingId, draftId)
                for (fact in draft.brandFactsList) {
                    if (fact.pendingId.isNotBlank()) put(fact.pendingId, draftId)
                }
            }
        }
        val localTodos = LinkedHashMap<String, DealTodoUi>()
        val localFacts = LinkedHashSet<String>()
        for ((draftId, draft) in localDrafts) {
            val assigned = localDraftDeals[draftId]?.deal_id.orEmpty()
            if (assigned != dealId) continue
            for (todo in vault.todos(draftId)) {
                if (todo.state == TodoState.TODO_STATE_DONE || todo.state == TodoState.TODO_STATE_DISMISSED) continue
                localTodos[todo.todoId] = dealTodo(todo)
            }
            for (fact in draft.brandFactsList) {
                if (fact.text.isNotBlank()) localFacts += fact.text
            }
        }
        val facts = LinkedHashSet<String>()
        val todos = LinkedHashMap<String, DealTodoUi>()
        val snapshot = vault.dealSnapshotRow(dealId)?.let { row ->
            runCatching { DealSnapshotWire.parseJson(row.payload_json) }.getOrNull()
        }
        if (snapshot != null) {
            for (fact in snapshot.facts) {
                if (fact.text.isBlank()) continue
                val owner = factsOfDraft[fact.pendingId]
                if (owner != null) {
                    val assigned = localDraftDeals[owner]?.deal_id
                    // 這一場已改到別的案子：原案的快照不能再留下它的事實。
                    if (assigned != null && assigned != dealId) continue
                    if (assigned == dealId) continue // 本機草稿的事實下面一起補，不重複。
                }
                facts += fact.text
            }
            for (todo in snapshot.todos) {
                if (todo.state == TodoState.TODO_STATE_DONE || todo.state == TodoState.TODO_STATE_DISMISSED) continue
                val assigned = localDraftDeals[todo.draftId]?.deal_id
                if (assigned != null && assigned != dealId) continue
                if (todo.todoId in localTodos) continue
                if (assigned == dealId && vault.todos(todo.draftId).isNotEmpty()) continue
                todos[todo.todoId] = dealTodo(todo)
            }
        }
        for (fact in localFacts) facts += fact
        for ((id, todo) in localTodos) todos[id] = todo
        // 已歸到這個案子的草稿，若快照尚未回來，仍看得到它的待辦與事實（離線可讀）。
        return DealSummaryUi(
            dealId = dealId,
            shortName = shortName.ifBlank { snapshot?.deal?.shortName.orEmpty() },
            facts = facts.toList(),
            todos = todos.values.toList(),
        )
    }

    private fun dealTodo(todo: com.toptomcruise.missy.v2.TodoCard): DealTodoUi {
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
