package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.DealPhase
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

/** 一次往來或一件接下來要做的事。`date`＝ISO，原文算不出來是空字串。 */
data class ImportedEntry(val text: String, val date: String = "")

/** 名單裡一個在談的案子。`name` 空＝沒寫案名；`stage` null＝沒寫階段。 */
data class ImportedDeal(
    val name: String = "",
    val stage: DealPhase? = null,
    val notes: List<ImportedEntry> = emptyList(),
    val todos: List<ImportedEntry> = emptyList(),
    /** 沒寫案名、這家又有兩個以上舊商機時使用者挑的那一個；空＝沒挑，不帶上。 */
    val pickedDealId: String = "",
)

/** 雲端已經有的一個商機，和它身上的往來、待辦。 */
data class KnownDeal(
    val dealId: String,
    val brandId: String,
    val name: String,
    val notes: List<ImportedEntry> = emptyList(),
    val todos: List<ImportedEntry> = emptyList(),
    val stage: DealPhase = DealPhase.PROSPECT,
)

/** 沒寫案名時新開的那一個叫這個（跟雲端對話開商機同名）。 */
const val UNNAMED_DEAL_NAME = "未命名商機"

/** 這一案要寫到哪裡。 */
sealed interface DealTarget {
    data class Existing(val deal: KnownDeal) : DealTarget
    data class New(val name: String) : DealTarget
    /** 不知道是哪一個舊商機、使用者還沒挑：不帶上。 */
    data class NeedsPick(val choices: List<KnownDeal>) : DealTarget
}

/** `notes`／`todos` 的序號是原案子清單裡的位置：寫入的編號靠它，重做不會多一份。 */
data class PlannedDeal(
    val index: Int,
    val deal: ImportedDeal,
    val target: DealTarget,
    val notes: List<IndexedValue<ImportedEntry>>,
    val todos: List<IndexedValue<ImportedEntry>>,
)

/** 這一家的每個案子要寫什麼；`keepOverdue` false＝過期的待辦不帶。 */
fun planDeals(item: ImportItem, known: List<KnownDeal>, keepOverdue: Boolean?, today: LocalDate): List<PlannedDeal> {
    val existing = if (item.kind == ImportKind.EXISTING) known.filter { it.brandId == item.brandId } else emptyList()
    val seen = HashMap<DealTarget, Seen>()
    return item.deals.mapIndexedNotNull { index, deal ->
        val target = targetOf(deal, existing)
        val already = seen.getOrPut(target) {
            val there = (target as? DealTarget.Existing)?.deal
            Seen(there?.notes.orEmpty().toMutableList(), there?.todos.orEmpty().toMutableList())
        }
        val notes = deal.notes.withIndex().filter { already.takeNote(it.value) }
        val todos = deal.todos.withIndex()
            .filterNot { keepOverdue == false && isOverdue(it.value, today) }
            .filter { already.takeTodo(it.value) }
        val hollow = deal.name.isEmpty() && deal.stage == null && notes.isEmpty() && todos.isEmpty()
        if (hollow && target is DealTarget.New) null else PlannedDeal(index, deal, target, notes, todos)
    }
}

/** 日期已經過了的待辦（要先問要不要留）。 */
fun overdueTodos(item: ImportItem, today: LocalDate): List<ImportedEntry> =
    item.deals.flatMap { deal -> deal.todos.filter { isOverdue(it, today) } }

private fun isOverdue(todo: ImportedEntry, today: LocalDate) = todo.date.isNotEmpty() && todo.date < today.toString()

private fun targetOf(deal: ImportedDeal, existing: List<KnownDeal>): DealTarget = when {
    deal.name.isNotEmpty() -> existing.firstOrNull { BrandNameRules.sameName(it.name, deal.name) }
        ?.let(DealTarget::Existing) ?: DealTarget.New(deal.name.trim())
    existing.isEmpty() -> DealTarget.New(UNNAMED_DEAL_NAME)
    existing.size == 1 -> DealTarget.Existing(existing.single())
    else -> existing.firstOrNull { it.dealId == deal.pickedDealId }?.let(DealTarget::Existing) ?: DealTarget.NeedsPick(existing)
}

/** 比對用：空白、全半形、大小寫不算不同。 */
private fun key(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFKC).filterNot(Char::isWhitespace).lowercase(Locale.ROOT)

/** 這個商機身上已經有的（含這次前面剛排進去的），同一筆不寫兩次。 */
internal class Seen(val notes: MutableList<ImportedEntry>, val todos: MutableList<ImportedEntry>) {
    /** 同一段話、日期一樣或其中一邊沒日期＝同一次往來。 */
    fun takeNote(note: ImportedEntry): Boolean {
        val same = notes.any { key(it.text) == key(note.text) && (it.date == note.date || it.date.isEmpty() || note.date.isEmpty()) }
        if (!same) notes += note
        return !same
    }

    fun takeTodo(todo: ImportedEntry): Boolean {
        val same = todos.any { key(it.text) == key(todo.text) && it.date == todo.date }
        if (!same) todos += todo
        return !same
    }
}
