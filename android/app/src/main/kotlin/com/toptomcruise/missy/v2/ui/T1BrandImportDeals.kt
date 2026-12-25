package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.toptomcruise.missy.v2.data.brandimport.DealTarget
import com.toptomcruise.missy.v2.data.brandimport.ImportDraft
import com.toptomcruise.missy.v2.data.brandimport.ImportItem
import com.toptomcruise.missy.v2.data.brandimport.ImportKind
import com.toptomcruise.missy.v2.data.brandimport.ImportedDeal
import com.toptomcruise.missy.v2.data.brandimport.ImportedEntry
import com.toptomcruise.missy.v2.data.brandimport.KnownDeal
import com.toptomcruise.missy.v2.data.brandimport.PlannedDeal
import com.toptomcruise.missy.v2.data.brandimport.UNNAMED_DEAL_NAME
import com.toptomcruise.missy.v2.data.brandimport.importDate
import com.toptomcruise.missy.v2.data.brandimport.planDeals
import com.toptomcruise.missy.v2.data.brandimport.writable
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.brandStanding
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.LocalDate

/*
 * 票 #443：匯入名單帶進來的商機、往來與待辦，在預覽裡看得到、改得掉。
 * 照 design/import-list-mock 第 2 張：列尾階段點，副標寫幾筆往來。
 */

/** 這一家匯入後清單上是哪一階；null＝已經有、但沒有任何商機。 */
internal fun previewStage(item: ImportItem, known: List<KnownDeal>, planned: List<PlannedDeal>): DealPhase? {
    val there = if (item.kind == ImportKind.EXISTING) known.filter { it.brandId == item.brandId }.map { it.stage } else emptyList()
    val opened = planned.filter { it.target is DealTarget.New }.map { it.deal.stage ?: DealPhase.PROSPECT }
    val stages = there + opened
    if (stages.isEmpty() && item.kind == ImportKind.EXISTING) return null
    return brandStanding(stages).stage
}

private fun List<PlannedDeal>.written() = filterNot { it.target is DealTarget.NeedsPick }

/** 「2 筆往來，1 件待辦」；沒有就是 null。 */
internal fun entryCounts(planned: List<PlannedDeal>): String? {
    val written = planned.written()
    return listOfNotNull(
        written.sumOf { it.notes.size }.takeIf { it > 0 }?.let { "${numberWithUnit(it, "筆")}往來" },
        written.sumOf { it.todos.size }.takeIf { it > 0 }?.let { "${numberWithUnit(it, "件")}待辦" },
    ).joinToString("，").ifEmpty { null }
}

/** 已經有的那一家寫到哪個商機。 */
internal fun targetSummary(planned: List<PlannedDeal>): String? = planned.mapNotNull { deal ->
    val content = deal.notes.isNotEmpty() || deal.todos.isNotEmpty()
    when (val target = deal.target) {
        is DealTarget.New -> "開「${target.name}」"
        is DealTarget.Existing -> "補到「${target.deal.name}」".takeIf { content }
        is DealTarget.NeedsPick -> "有內容還沒選商機".takeIf { content }
    }
}.distinct().joinToString("，").ifEmpty { null }

/** 寫出去的日期跟今年不同才帶年份。 */
private fun dayLabel(iso: String, today: LocalDate): String {
    val date = LocalDate.parse(iso)
    return (if (date.year == today.year) "" else "${date.year}年") + T1Format.date(date)
}

/** 會寫進去、而且日期已經過了的待辦（品牌名配待辦）。 */
internal fun overdueOf(draft: ImportDraft, today: LocalDate): List<Pair<String, ImportedEntry>> = draft.writable.flatMap { item ->
    planDeals(item, draft.known, null, today).written()
        .flatMap { it.todos }
        .filter { it.value.date.isNotEmpty() && it.value.date < today.toString() }
        .map { item.name to it.value }
}

@Composable
internal fun ImportOverdue(overdue: List<Pair<String, ImportedEntry>>, keep: Boolean?, today: LocalDate, onKeep: (Boolean) -> Unit) {
    if (overdue.isEmpty()) return
    BrandCard {
        Column(
            Modifier.fillMaxWidth().padding(MissySpacing.x16).testTag("import-overdue"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text("${numberWithUnit(overdue.size, "件")}待辦日期過了，要留嗎", MissyType.titleRow)
            overdue.forEach { (brand, todo) ->
                Column {
                    Body("$brand：${todo.text}")
                    Meta(dayLabel(todo.date, today))
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                SmallPillButton("都留著", { onKeep(true) }, Modifier.testTag("import-overdue-keep"), filled = keep == true)
                SmallPillButton("都不留", { onKeep(false) }, Modifier.testTag("import-overdue-drop"), filled = keep == false)
            }
        }
    }
}

/** 編輯中的一筆：日期是使用者打的字。位置不動，拿掉只做記號。 */
private data class EntryDraft(val text: String, val date: String, val removed: Boolean = false)

private data class DealDraft(
    val name: String,
    val stage: DealPhase?,
    val pickedDealId: String,
    val notes: List<EntryDraft>,
    val todos: List<EntryDraft>,
    val removed: Boolean = false,
)

private fun ImportedEntry.draft() = EntryDraft(text, date.replace('-', '/'))

private fun dateReadable(entry: EntryDraft, today: LocalDate, preferNearest: Boolean) =
    entry.removed || entry.date.isBlank() || importDate(entry.date, today, preferNearest) != null

private fun entries(drafts: List<EntryDraft>, today: LocalDate, preferNearest: Boolean) = drafts.filter { !it.removed && it.text.isNotBlank() }
    .map { ImportedEntry(it.text.trim(), importDate(it.date, today, preferNearest)?.toString().orEmpty()) }

private fun DealDraft.result(today: LocalDate) = ImportedDeal(
    name.trim(),
    stage,
    entries(notes, today, preferNearest = false),
    entries(todos, today, preferNearest = true),
    pickedDealId,
)

/** 「改這一家」面板裡商機那一段的暫存。 */
internal class DealEditState(initial: List<ImportedDeal>) {
    private var drafts by mutableStateOf(
        initial.map { deal -> DealDraft(deal.name, deal.stage, deal.pickedDealId, deal.notes.map { it.draft() }, deal.todos.map { it.draft() }) },
    )

    fun result(today: LocalDate): List<ImportedDeal> = drafts.filterNot { it.removed }.map { it.result(today) }

    fun datesReadable(today: LocalDate): Boolean = drafts.filterNot { it.removed }.all { deal ->
        deal.notes.all { dateReadable(it, today, preferNearest = false) } &&
            deal.todos.all { dateReadable(it, today, preferNearest = true) }
    }

    private fun change(at: Int, transform: (DealDraft) -> DealDraft) {
        drafts = drafts.mapIndexed { index, deal -> if (index == at) transform(deal) else deal }
    }

    @Composable
    fun Editor(item: ImportItem, draft: ImportDraft, today: LocalDate) {
        val there = if (item.kind == ImportKind.EXISTING) draft.known.filter { it.brandId == item.brandId } else emptyList()
        drafts.forEachIndexed { at, deal ->
            if (deal.removed) return@forEachIndexed
            val planned = planDeals(item.copy(deals = listOf(deal.result(today))), draft.known, null, today).firstOrNull()
            HorizontalDivider(color = MissyColors.borderSubtle)
            val target = planned?.target
            if (target is DealTarget.Existing) T1Text("補到「${target.deal.name}」", MissyType.titleRow, modifier = Modifier.testTag("import-edit-target:$at"))
            // 沒寫案名、這家又不只一個商機：挑一個，沒挑就不帶上。
            if (deal.name.isBlank() && there.size > 1) {
                Meta("這幾筆要補到哪個商機？沒選就不帶上。")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    there.forEach { choice ->
                        SmallPillButton(
                            choice.name,
                            { change(at) { it.copy(pickedDealId = choice.dealId) } },
                            Modifier.testTag("import-edit-pick:$at:${choice.dealId}"),
                            filled = deal.pickedDealId == choice.dealId,
                        )
                    }
                    SmallPillButton(
                        "不帶上",
                        { change(at) { it.copy(pickedDealId = "") } },
                        Modifier.testTag("import-edit-pick-none:$at"),
                        filled = deal.pickedDealId.isEmpty(),
                    )
                }
            } else if (deal.name.isNotBlank() || there.isEmpty()) {
                ImportField("商機名稱", deal.name, "import-edit-deal:$at", placeholder = UNNAMED_DEAL_NAME) { value ->
                    change(at) { it.copy(name = value) }
                }
            }
            if (target is DealTarget.New || target == null && there.isEmpty()) StagePicker(at, deal.stage)
            Entries(at, "往來", "日期", "note", deal.notes, planned?.notes?.map { it.index }, target, today, preferNearest = false) { entries ->
                change(at) { it.copy(notes = entries) }
            }
            Entries(at, "待辦", "期限", "todo", deal.todos, planned?.todos?.map { it.index }, target, today, preferNearest = true) { entries ->
                change(at) { it.copy(todos = entries) }
            }
            SmallPillButton(
                "這個商機都不帶",
                { change(at) { it.copy(removed = true) } },
                Modifier.testTag("import-edit-deal-drop:$at"),
            )
        }
    }

    @Composable
    private fun StagePicker(at: Int, stage: DealPhase?) {
        var open by rememberSaveable(at) { mutableStateOf(false) }
        SmallPillButton(
            "階段：${(stage ?: DealPhase.PROSPECT).label()}",
            { open = !open },
            Modifier.testTag("import-edit-stage:$at"),
        )
        if (stage == null) Meta("檔案沒寫階段，先記潛在")
        if (!open) return
        Column {
            DealPhase.entries.forEach { option ->
                StageChoiceRow(
                    option.label(),
                    option == (stage ?: DealPhase.PROSPECT),
                    {
                        change(at) { it.copy(stage = option) }
                        open = false
                    },
                    Modifier.testTag("import-edit-stage:$at:${option.name}"),
                )
            }
        }
    }

    @Composable
    private fun Entries(
        deal: Int,
        title: String,
        dateLabel: String,
        kind: String,
        entries: List<EntryDraft>,
        /** 會寫進去的是哪幾筆；沒在裡面的是商機上已經有了。 */
        writing: List<Int>?,
        target: DealTarget?,
        today: LocalDate,
        preferNearest: Boolean,
        onChange: (List<EntryDraft>) -> Unit,
    ) {
        if (entries.none { !it.removed }) return
        T1Text(title, MissyType.label, MissyColors.textSecondary)
        // 序號照沒拿掉的排：planDeals 看到的就是這一份。
        var shown = 0
        entries.forEachIndexed { index, entry ->
            if (entry.removed) return@forEachIndexed
            val position = if (entry.text.isBlank()) -1 else shown++
            fun replace(next: EntryDraft) = onChange(entries.mapIndexed { at, old -> if (at == index) next else old })
            ImportField(dateLabel, entry.date, "import-edit-$kind-date:$deal:$index", placeholder = "沒有日期") {
                replace(entry.copy(date = it))
            }
            if (!dateReadable(entry, today, preferNearest)) Meta("看不懂這個日期，請寫成 2026/11/28 這樣，或清空")
            ImportField("內容", entry.text, "import-edit-$kind-text:$deal:$index", singleLine = false) { replace(entry.copy(text = it)) }
            if (target is DealTarget.Existing && writing != null && position >= 0 && position !in writing) {
                Meta("這個商機已經有了，不重複寫")
            }
            SmallPillButton("拿掉", { replace(entry.copy(removed = true)) }, Modifier.testTag("import-edit-$kind-drop:$deal:$index"))
        }
    }
}
