package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.toptomcruise.missy.v2.data.brandimport.Additions
import com.toptomcruise.missy.v2.data.brandimport.DealTarget
import com.toptomcruise.missy.v2.data.brandimport.ItemOutcome
import com.toptomcruise.missy.v2.data.brandimport.PlannedDeal
import com.toptomcruise.missy.v2.data.brandimport.ImportDraft
import com.toptomcruise.missy.v2.data.brandimport.ImportItem
import com.toptomcruise.missy.v2.data.brandimport.ImportKind
import com.toptomcruise.missy.v2.data.brandimport.ImportSession
import com.toptomcruise.missy.v2.data.brandimport.ImportStage
import com.toptomcruise.missy.v2.data.brandimport.ImportedContact
import com.toptomcruise.missy.v2.data.brandimport.UnclearRow
import com.toptomcruise.missy.v2.data.brandimport.writable
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyAlertDialog
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySkeletonCard
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.LocalDate

/** 匯入名單畫面要顯示的東西；`open`＝false 時只代表有一份還沒做完。 */
data class BrandImportView(
    val open: Boolean,
    val session: ImportSession? = null,
    val busy: String? = null,
    val error: String? = null,
    val over: ImportOverView? = null,
    /** 已經有的那幾家還能補什麼（預覽時才算）。 */
    val additions: Map<Int, Additions> = emptyMap(),
    /** 整批復原之後要說的話；null＝沒復原過。 */
    val undone: List<String>? = null,
    val notes: List<String> = emptyList(),
    val online: Boolean = true,
    /** 預覽裡每一家的案子要寫到哪裡（票 #443）。 */
    val plans: Map<Int, List<PlannedDeal>> = emptyMap(),
    val today: LocalDate = LocalDate.now(),
    /** 票 #444：匯入完成後的「近期有機會」建議。 */
    val opportunities: List<com.toptomcruise.missy.v2.data.brandimport.ImportOpportunityCardUi> = emptyList(),
    val opportunityLoad: com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState =
        com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState.Idle,
)

data class ImportOverView(val total: Int, val take: Int)

/** 票 #442：匯入名單畫面上的動作。 */
interface BrandImportActions {
    fun start(text: String) = Unit
    fun pickFile(name: String, load: () -> ByteArray?) = Unit
    fun resume() = Unit
    fun close() = Unit
    fun discard() = Unit
    fun takeFirst() = Unit
    fun retry() = Unit
    fun apply() = Unit
    fun undo() = Unit
    fun finish() = Unit
    fun edit(item: ImportItem) = Unit
    fun exclude(id: Int) = Unit
    fun merge(id: Int, target: String) = Unit
    fun separate(id: Int) = Unit
    fun addRow(row: Int, name: String) = Unit
    fun dropRow(row: Int) = Unit
    /** 日期過了的待辦要不要留。 */
    fun keepOverdue(keep: Boolean) = Unit
    /** 票 #444：重試產生「近期有機會」建議。 */
    fun retryOpportunities() = Unit

    object None : BrandImportActions
}

/** 按過加入之後：幾家建好、幾家補到、幾家還沒。 */
private data class ImportTally(val added: Int, val filled: Int, val pending: Int)

private val ItemOutcome.filledSomething: Boolean
    get() = noteSaved || contacts.isNotEmpty() || wroteDeals

private fun tally(session: ImportSession): ImportTally {
    val writable = session.draft.writable
    val done = writable.filter { session.outcomes[it.id]?.done == true }
    return ImportTally(
        // 併成同一個名字的兩列只算一家。
        added = done.filter { it.kind == ImportKind.NEW }.map { session.outcomes.getValue(it.id).brandId }.distinct().size,
        filled = done.count { item ->
            item.kind == ImportKind.EXISTING && session.outcomes.getValue(item.id).filledSomething
        },
        pending = writable.size - done.size,
    )
}

internal fun importSummary(session: ImportSession): String {
    val count = tally(session)
    return listOfNotNull(
        count.added.takeIf { it > 0 }?.let { "加入了 ${numberWithUnit(it, "家")}" },
        count.filled.takeIf { it > 0 }?.let { "補了 ${numberWithUnit(it, "家")}" },
        count.pending.takeIf { it > 0 }?.let { "還有 ${numberWithUnit(it, "家")}沒加入" },
    ).joinToString("，").ifEmpty { "沒有要加入的" }
}

private fun contactSummary(item: ImportItem, planned: List<PlannedDeal>): String {
    val names = item.contacts.map { it.name }.filter { it.isNotEmpty() }
    val phone = item.contacts.any { it.phone.isNotEmpty() || it.companyPhone.isNotEmpty() }
    return listOfNotNull(
        when {
            names.isEmpty() -> null
            names.size <= 2 -> names.joinToString("、")
            else -> numberWithUnit(names.size, "位聯絡人")
        },
        "有電話".takeIf { phone },
        "有 Email".takeIf { !phone && item.contacts.any { it.email.isNotEmpty() } },
        planned.count { it.target is DealTarget.New }.takeIf { it > 1 }?.let { numberWithUnit(it, "個商機") },
        entryCounts(planned),
        heldNote(item),
        item.sheet.takeIf { it.isNotEmpty() },
    ).joinToString("，").ifEmpty { "只有名稱" }
}

private fun numberNote(item: ImportItem): String? =
    item.heldNumbers.takeIf { it.isNotEmpty() }?.let { "有號碼沒帶上：${it.joinToString("、")}" }

private fun heldNote(item: ImportItem): String? = listOfNotNull(
    numberNote(item),
    "Email 是電話號碼，沒有帶上".takeIf { item.contacts.any { it.emailHeld } },
).joinToString("，").ifEmpty { null }

private fun additionSummary(item: ImportItem, additions: Additions?, planned: List<PlannedDeal>): String = listOfNotNull(
    listOfNotNull(
        additions?.contacts?.takeIf { it > 0 }?.let { "補聯絡人 ${numberWithUnit(it, "位")}" },
        "補備註".takeIf { !additions?.note.isNullOrEmpty() },
        entryCounts(planned),
        targetSummary(planned),
    ).joinToString("，").ifEmpty { "沒有要補的" },
    heldNote(item),
    item.sheet.takeIf { it.isNotEmpty() },
).joinToString("，")

private fun unsureSummary(item: ImportItem): String = listOfNotNull(
    item.targets.firstOrNull()?.let { "可能是「$it」" } ?: "不確定是不是同一家",
    heldNote(item),
    item.sheet.takeIf { it.isNotEmpty() },
).joinToString("，")

@Composable
internal fun BrandImportScreen(view: BrandImportView, actions: BrandImportActions, hostActions: T1Actions = object : T1Actions {}) {
    val session = view.session
    var editing by rememberSaveable(session?.batch) { mutableStateOf<Int?>(null) }
    var reading by rememberSaveable(session?.batch) { mutableStateOf<Int?>(null) }
    BackHandler(onBack = actions::close)
    Column(Modifier.fillMaxSize().background(MissyColors.canvas).navigationBarsPadding().testTag("import-screen")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = MissySizes.rowMinHeight), verticalAlignment = Alignment.CenterVertically) {
                T1IconButton("返回", actions::close, Modifier.testTag("import-back")) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null, tint = MissyColors.textPrimary)
                }
                T1Text("匯入名單", MissyType.titleSection, modifier = Modifier.semantics { heading() })
            }
            // 寫入途中沒有「不匯入」：寫到一半的紀錄不能丟。
            if (session != null && (session.stage == ImportStage.READ || session.stage == ImportStage.PREVIEW && view.busy == null)) {
                SmallPillButton("不匯入", actions::discard, Modifier.padding(end = MissySpacing.x16).testTag("import-discard"))
            }
        }
        val preview = session?.takeIf { it.stage == ImportStage.PREVIEW && view.busy == null && view.over == null && view.error == null }
        val applied = session?.takeIf { (it.stage == ImportStage.APPLIED || it.stage == ImportStage.UNDOING) && view.over == null }
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            when {
                view.busy != null && applied == null -> ImportWorking(view.busy)
                view.undone != null -> {
                    T1Text("已復原", MissyType.titleCard)
                    view.undone.forEach { Body(it) }
                }
                view.over != null -> Body(
                    "這份有 ${numberWithUnit(view.over.total, "列")}，一次最多 300 列。可以先做前 ${numberWithUnit(view.over.take, "列")}，剩下的另存一份再匯入。",
                )
                applied != null -> ImportResult(view, applied, actions, hostActions)
                view.error != null -> Body(view.error, modifier = Modifier.testTag("import-error"))
                preview != null ->
                    ImportPreview(view, preview.draft, onItem = { editing = it }, onRow = { reading = it }, onKeep = actions::keepOverdue)
                else -> Body("這份名單還沒整理。")
            }
            if (!view.online && view.undone == null) Meta("沒有網路，連上後再試")
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ImportButtons(view, actions)
        }
    }
    val items = session?.takeIf { it.stage == ImportStage.PREVIEW }?.draft
    items?.items?.firstOrNull { it.id == editing }?.let { item -> ImportItemSheet(item, items, view.today, actions) { editing = null } }
    items?.unclear?.firstOrNull { it.row == reading }?.let { row -> ImportRowSheet(row, actions) { reading = null } }
}

@Composable
private fun ImportWorking(label: String) {
    Column(Modifier.testTag("import-working"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
        MissySkeletonCard(contentDescription = label)
        Meta(label)
    }
}

@Composable
private fun ImportPreview(
    view: BrandImportView,
    draft: ImportDraft,
    onItem: (Int) -> Unit,
    onRow: (Int) -> Unit,
    onKeep: (Boolean) -> Unit,
) {
    val kept = draft.items.filter { !it.excluded }
    val new = kept.filter { it.kind == ImportKind.NEW }
    val existing = kept.filter { it.kind == ImportKind.EXISTING }
    val unsure = kept.filter { it.kind == ImportKind.UNSURE }
    var allNew by rememberSaveable { mutableStateOf(false) }
    // 沒按過之前，有東西沒帶上的那一組自己打開。
    var existingChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var unclearChoice by rememberSaveable { mutableStateOf<Boolean?>(null) }
    fun plan(item: ImportItem) = view.plans[item.id].orEmpty()
    val openExisting = existingChoice ?: existing.any { item -> item.leftBehind || plan(item).any { it.target is DealTarget.NeedsPick } }
    val openUnclear = unclearChoice ?: unsure.any { it.leftBehind }
    if (new.isNotEmpty()) {
        // 示意稿：先露兩家，其餘收在「還有 N 家」。三家以內直接全列。
        val shown = if (allNew || new.size <= 3) new else new.filterIndexed { index, item -> index < 2 || item.leftBehind }
        ImportRows(shown, onItem, stage = { previewStage(it, draft.known, plan(it)) }) { contactSummary(it, plan(it)) }
        if (shown.size < new.size) {
            ImportFold("還有 ${numberWithUnit(new.size - shown.size, "家")}", null, open = false, tag = "import-more") { allNew = true }
        }
    }
    if (existing.isNotEmpty()) {
        ImportFold("${numberWithUnit(existing.size, "家")}已經有了", "只補空的欄位", openExisting, "import-existing") {
            existingChoice = !openExisting
        }
        if (openExisting) {
            // 點進去改過之後這一組保持打開：改完要看得到結果。
            val openItem: (Int) -> Unit = { id ->
                existingChoice = true
                onItem(id)
            }
            ImportRows(existing, openItem, stage = { previewStage(it, draft.known, plan(it)) }) {
                additionSummary(it, view.additions[it.id], plan(it))
            }
        }
    }
    val unclear = unsure.size + draft.unclear.size
    if (unclear > 0) {
        ImportFold("${numberWithUnit(unclear, "列")}看不懂", "點進去自己選，或不加入", openUnclear, "import-unclear") {
            unclearChoice = !openUnclear
        }
        if (openUnclear) {
            if (unsure.isNotEmpty()) ImportRows(unsure, onItem, subtitle = ::unsureSummary)
            if (draft.unclear.isNotEmpty()) {
                BrandCard {
                    draft.unclear.forEachIndexed { index, row ->
                        if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = MissySizes.rowMinHeight)
                                .clickable(role = Role.Button) { onRow(row.row) }
                                .testTag("import-unclear-row:${row.row}")
                                .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Body(row.text)
                                Meta(listOf(row.sheet, "第 ${row.row} 列").filter { it.isNotEmpty() }.joinToString("，"))
                            }
                            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
                        }
                    }
                }
            }
        }
    }
    if (new.isEmpty() && existing.isEmpty() && unclear == 0) Body("沒有要加入的")
    ImportOverdue(overdueOf(draft, view.today), draft.keepOverdue, view.today, onKeep)
}

@Composable
private fun ImportRows(
    items: List<ImportItem>,
    onItem: ((Int) -> Unit)?,
    stage: (ImportItem) -> DealPhase? = { null },
    subtitle: (ImportItem) -> String,
) {
    BrandCard {
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
            val phase = stage(item)
            BrandRow(
                BrandRowView("import:${item.id}", item.name, phase?.let { 1 }),
                subtitle = subtitle(item),
                stage = phase,
                tag = "import-row:${item.id}",
                onClick = onItem?.let { open -> { open(item.id) } },
            )
        }
    }
}

@Composable
private fun ImportFold(title: String, hint: String?, open: Boolean, tag: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(onClickLabel = if (open) "收合" else "展開", role = Role.Button, onClick = onClick)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T1Text(title, MissyType.titleRow)
            hint?.let { Meta(it) }
        }
        Icon(
            when {
                hint == null -> Icons.Rounded.KeyboardArrowRight
                open -> Icons.Rounded.KeyboardArrowUp
                else -> Icons.Rounded.KeyboardArrowDown
            },
            contentDescription = null,
            tint = MissyColors.iconMuted,
        )
    }
}

@Composable
private fun ImportResult(view: BrandImportView, session: ImportSession, actions: BrandImportActions, hostActions: T1Actions) {
    val undoing = session.stage == ImportStage.UNDOING
    T1Text(view.busy ?: if (undoing) "還沒收回完" else importSummary(session), MissyType.titleCard, modifier = Modifier.testTag("import-result"))
    view.notes.forEach { Body(it) }
    ImportRows(session.draft.writable, onItem = null) { item ->
        val outcome = session.outcomes[item.id]
        val state = when {
            undoing -> if (outcome?.createdBrand == true || outcome?.filledSomething == true) "還沒收回" else "已收回"
            outcome?.done != true -> "還沒加入"
            item.kind == ImportKind.NEW -> "已加入"
            outcome.filledSomething -> "已補上"
            else -> "沒有要補的"
        }
        listOfNotNull(state, outcome?.message?.takeIf { it.isNotEmpty() }).joinToString("，")
    }
    if (!undoing && view.busy == null && tally(session).pending == 0) {
        when (val load = view.opportunityLoad) {
            com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState.Loading -> {
                MissySkeletonCard(contentDescription = "正在挑近期有機會的")
                Meta("正在挑近期有機會的…")
            }
            is com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState.Failed -> {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Meta(load.message, modifier = Modifier.weight(1f).testTag("impopp-error"))
                    SmallPillButton(
                        "再試一次",
                        onClick = actions::retryOpportunities,
                        enabled = view.online,
                        modifier = Modifier.testTag("impopp-retry-generate"),
                    )
                }
            }
            com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState.Idle,
            com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState.Ready,
            -> ImportOpportunitiesSection(view.opportunities, view.online, hostActions)
        }
    }
}

/** 底下固定的動作列；一個畫面只有一顆實心主鈕。 */
@Composable
private fun ImportButtons(view: BrandImportView, actions: BrandImportActions) {
    val session = view.session
    val idle = view.busy == null
    val full = Modifier.fillMaxWidth()
    when {
        view.undone != null -> PrimaryPillButton("完成", actions::close, full.testTag("import-done"), fill = true)
        view.over != null -> PrimaryPillButton(
            "先做前 ${numberWithUnit(view.over.take, "列")}",
            actions::takeFirst,
            full.testTag("import-over-confirm"),
            fill = true,
        )
        session == null -> if (idle) SecondaryPillButton("返回", actions::close, full, fill = true)
        session.stage == ImportStage.UNDOING -> {
            if (!idle) return
            PrimaryPillButton("接著復原", actions::undo, full.testTag("import-undo"), enabled = view.online, fill = true)
            SecondaryPillButton("完成", actions::finish, full.testTag("import-done"), fill = true)
        }
        session.stage == ImportStage.APPLIED -> {
            if (!idle) return
            val pending = tally(session).pending
            if (pending > 0) {
                PrimaryPillButton("再試一次", actions::retry, full.testTag("import-retry"), enabled = view.online, fill = true)
                SecondaryPillButton("完成", actions::finish, full.testTag("import-done"), fill = true)
            } else {
                PrimaryPillButton("完成", actions::finish, full.testTag("import-done"), fill = true)
            }
            if (session.outcomes.isNotEmpty()) {
                SecondaryPillButton("整批復原", actions::undo, full.testTag("import-undo"), enabled = view.online, fill = true)
            }
        }
        !idle -> Unit
        view.error != null || session.stage == ImportStage.READ ->
            PrimaryPillButton("再試一次", actions::retry, full.testTag("import-retry"), enabled = view.online, fill = true)
        else -> {
            val kept = session.draft.writable
            val added = kept.filter { it.kind == ImportKind.NEW }.distinctBy { it.name.trim().lowercase() }.size
            val filled = kept.count { it.kind == ImportKind.EXISTING && view.additions[it.id]?.isEmpty == false }
            val label = listOfNotNull(
                added.takeIf { it > 0 }?.let { "加入 ${numberWithUnit(it, "家")}" },
                filled.takeIf { it > 0 }?.let { "補 ${numberWithUnit(it, "家")}" },
            ).joinToString("，")
            if (label.isEmpty()) {
                Meta("沒有要加入的")
                SecondaryPillButton("完成", actions::finish, full.testTag("import-done"), fill = true)
            } else {
                // 過期的待辦要先回答，不替使用者決定。
                val unanswered = session.draft.keepOverdue == null && overdueOf(session.draft, view.today).isNotEmpty()
                if (unanswered) Meta("先回答過期的待辦要不要留")
                PrimaryPillButton(label, actions::apply, full.testTag("import-apply"), enabled = view.online && !unanswered, fill = true)
            }
        }
    }
}

@Composable
internal fun ImportField(
    label: String,
    value: String,
    tag: String,
    singleLine: Boolean = true,
    placeholder: String = "",
    onChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
        Meta(label)
        T1Input(
            value = value,
            onValueChange = onChange,
            singleLine = singleLine,
            placeholder = placeholder,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

/** 點一家：改名稱、聯絡人、備註，或拿掉；看不懂的在這裡選是不是同一家。 */
@Composable
private fun ImportItemSheet(item: ImportItem, draft: ImportDraft, today: LocalDate, actions: BrandImportActions, onClose: () -> Unit) {
    var name by rememberSaveable(item.id) { mutableStateOf(item.name) }
    var note by rememberSaveable(item.id) { mutableStateOf(item.note) }
    var contacts by remember(item.id) { mutableStateOf(item.contacts) }
    var asking by rememberSaveable(item.id) { mutableStateOf(false) }
    val deals = remember(item.id) { DealEditState(item.deals) }
    val edited = item.copy(name = name.trim(), note = note.trim(), contacts = contacts, deals = deals.result(today))
    val dirty = edited != item || !deals.datesReadable(today)
    fun change(index: Int, transform: (ImportedContact) -> ImportedContact) {
        contacts = contacts.mapIndexed { at, contact -> if (at == index) transform(contact) else contact }
    }
    MissyBottomSheet(
        title = "改這一家",
        onDismissRequest = onClose,
        onBlockedDismiss = if (dirty) ({ asking = true }) else null,
    ) {
        // 捲動由共用面板處理；這裡不再包一層。
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            if (item.kind == ImportKind.UNSURE) {
                Meta("是同一家嗎？")
                item.targets.forEach { target ->
                    SmallPillButton(
                        "併入「$target」",
                        onClick = {
                            actions.merge(item.id, target)
                            onClose()
                        },
                        modifier = Modifier.testTag("import-merge:$target"),
                    )
                }
                SmallPillButton(
                    "是不同的一家",
                    onClick = {
                        actions.separate(item.id)
                        onClose()
                    },
                    modifier = Modifier.testTag("import-separate"),
                )
            }
            numberNote(item)?.let { Meta(it) }
            ImportField("品牌名稱", name, "import-edit-name") { name = it }
            contacts.forEachIndexed { index, contact ->
                if (contacts.size > 1) Meta("聯絡人 ${index + 1}")
                ImportField("姓名", contact.name, "import-edit-person:$index") { value -> change(index) { it.copy(name = value) } }
                ImportField("職稱", contact.title, "import-edit-title:$index") { value -> change(index) { it.copy(title = value) } }
                ImportField("手機", contact.phone, "import-edit-phone:$index") { value -> change(index) { it.copy(phone = value) } }
                ImportField("公司電話", contact.companyPhone, "import-edit-company-phone:$index") { value ->
                    change(index) { it.copy(companyPhone = value) }
                }
                ImportField("Email", contact.email, "import-edit-email:$index") { value -> change(index) { it.copy(email = value) } }
            }
            ImportField("備註", note, "import-edit-note", singleLine = false) { note = it }
            if (item.deals.isNotEmpty()) {
                T1Text("原文", MissyType.label, MissyColors.textSecondary)
                item.sources.forEach { Body(it) }
                // 「併入哪一家」還沒決定時不知道有哪些商機，決定了再看。
                if (item.kind != ImportKind.UNSURE) deals.Editor(edited, draft, today)
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(top = MissySpacing.x16),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            PrimaryPillButton(
                "儲存",
                onClick = {
                    actions.edit(edited)
                    onClose()
                },
                modifier = Modifier.fillMaxWidth().testTag("import-edit-save"),
                enabled = name.isNotBlank() && name.trim().let { it.codePointCount(0, it.length) } <= BrandNameRules.MAX_CHARS &&
                    deals.datesReadable(today),
                fill = true,
            )
            SmallPillButton(
                "不加入這家",
                onClick = {
                    actions.exclude(item.id)
                    onClose()
                },
                modifier = Modifier.testTag("import-edit-exclude"),
            )
        }
    }
    if (asking) {
        MissyAlertDialog(
            title = "要放棄變更嗎？",
            confirmLabel = "放棄變更",
            onConfirm = onClose,
            onDismissRequest = { asking = false },
            dismissLabel = "繼續編輯",
        )
    }
}

@Composable
private fun ImportRowSheet(row: UnclearRow, actions: BrandImportActions, onClose: () -> Unit) {
    var name by rememberSaveable(row.row) { mutableStateOf("") }
    MissyBottomSheet(title = "這一列看不懂", onDismissRequest = onClose) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Body(row.text)
            ImportField("屬於哪個品牌", name, "import-unclear-name") { name = it }
            PrimaryPillButton(
                "加入",
                onClick = {
                    actions.addRow(row.row, name.trim())
                    onClose()
                },
                modifier = Modifier.fillMaxWidth().testTag("import-unclear-add"),
                enabled = name.isNotBlank(),
                fill = true,
            )
            SmallPillButton(
                "不加入",
                onClick = {
                    actions.dropRow(row.row)
                    onClose()
                },
                modifier = Modifier.testTag("import-unclear-drop"),
            )
        }
    }
}
