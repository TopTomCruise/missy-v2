package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.timeline.NOTE_MAX_CHARS
import com.toptomcruise.missy.v2.data.timeline.SpineEntry
import com.toptomcruise.missy.v2.data.timeline.TimelineItem
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import com.toptomcruise.missy.v2.designsystem.MissyAlertDialog
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.SpineNode
import com.toptomcruise.missy.v2.designsystem.TimeSpineRow
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

private const val DEFAULT_VISIBLE_TIMELINE = 3

/**
 * 票 #396：商機頁的「往來」。節點、列的三行結構與「今天」、相隔天數整段照 V0 `ui/BrandScreens.kt`；
 * V2 沒有行事曆會議、報價交付與 LINE 文字訊息，那幾種列沒搬。
 * 票 #538：先顯示最近 3 筆往來，其餘收進 MissyFoldContainer。
 */
@Composable
internal fun DealTimelineSection(deal: DealSummaryView, actions: T1Actions) {
    var expanded by rememberSaveable(deal.dealId) { mutableStateOf(false) }
    val splitIndex = remember(deal.timeline) {
        var seen = 0
        var cut = deal.timeline.size
        for (i in deal.timeline.indices) {
            if (deal.timeline[i].item != null) {
                seen++
                if (seen == DEFAULT_VISIBLE_TIMELINE) {
                    cut = i + 1
                    break
                }
            }
        }
        cut
    }
    val visible = deal.timeline.take(splitIndex)
    val hidden = deal.timeline.drop(splitIndex)
    val hiddenItemCount = hidden.count { it.item != null }
    val showHidden = hiddenItemCount > 0
    Column(Modifier.fillMaxWidth().testTag("deal-timeline")) {
        T1Text("往來", MissyType.label, MissyColors.textSecondary, Modifier.padding(top = MissySpacing.x8, bottom = MissySpacing.x4))
        // 清單還沒讀到時不寫「還沒有」。
        if (deal.timeline.isEmpty() && deal.data == com.toptomcruise.missy.v2.data.state.DealDataState.READY) {
            Meta("還沒有往來紀錄")
        }
        val largeText = LocalDensity.current.fontScale >= 1.5f
        val effectiveVisible = if (showHidden) visible else deal.timeline
        effectiveVisible.forEachIndexed { index, entry ->
            val isCollapsedTail = showHidden && !expanded && index == effectiveVisible.lastIndex
            TimelineRow(
                entry = entry,
                largeText = largeText,
                first = index == 0,
                last = if (showHidden && !expanded) index == effectiveVisible.lastIndex else index == deal.timeline.lastIndex,
                actions = actions,
                hideGap = isCollapsedTail,
            )
        }
        if (showHidden) {
            MissyFoldContainer(expanded = expanded) {
                hidden.forEachIndexed { offset, entry ->
                    val globalIndex = splitIndex + offset
                    TimelineRow(
                        entry = entry,
                        largeText = largeText,
                        first = false,
                        last = globalIndex == deal.timeline.lastIndex,
                        actions = actions,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.minTouch)
                    .clip(RoundedCornerShape(MissyRadii.row))
                    .clickable(role = Role.Button, onClickLabel = if (expanded) "收起" else "展開") { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
                    .testTag("timeline-toggle")
                    .padding(horizontal = MissySpacing.x8),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                T1Text(
                    if (expanded) "收起較早的往來" else "看更多往來（還有 $hiddenItemCount 筆）",
                    MissyType.titleRow,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = null,
                    tint = MissyColors.iconMuted,
                )
            }
        }
        SmallPillButton(
            "新增紀錄",
            onClick = { actions.openNote(null) },
            modifier = Modifier.padding(top = MissySpacing.x8).testTag("note-add"),
        )
    }
}

@Composable
private fun TimelineRow(
    entry: SpineEntry,
    largeText: Boolean,
    first: Boolean,
    last: Boolean,
    actions: T1Actions,
    hideGap: Boolean = false,
) {
    val gap = if (hideGap) null else entry.gapDaysBelow?.let { numberWithUnit(it, "天") }
    val item = entry.item
    if (item == null) {
        TimeSpineRow(
            label = "今天",
            first = first,
            last = last,
            modifier = Modifier.testTag("timeline-today"),
            labelWidth = 72.dp,
            wave = true,
            gapBelow = gap,
        ) {
            T1Text(T1Format.date(entry.date), MissyType.meta)
        }
        return
    }
    TimeSpineRow(
        // 150% 以上時間欄移到內容上方，寫完整日期。
        label = when {
            item.undated -> UNDATED_LABEL
            largeText -> T1Format.date(item.date)
            else -> "${item.date.monthValue}/${item.date.dayOfMonth}"
        },
        first = first,
        last = last,
        modifier = Modifier.testTag("timeline:${item.key()}"),
        labelWidth = 72.dp,
        node = when (item.kind) {
            TimelineKind.NOTE, TimelineKind.UPDATE, TimelineKind.MAIL -> SpineNode.OTHER
            else -> if (item.hasTranscript) SpineNode.DONE else SpineNode.FUTURE
        },
        onClick = when (item.kind) {
            TimelineKind.NOTE -> ({ actions.openNote(item.noteId) })
            TimelineKind.UPDATE -> ({ actions.openUpdateRecord(item.suggestionId) })
            // 來信只能看：列上就是全部內容。
            TimelineKind.MAIL -> null
            else -> ({ actions.openDraftById(item.draftId) })
        },
        wave = true,
        gapBelow = gap,
    ) {
        when (item.kind) {
            TimelineKind.NOTE -> {
                SpineTitle(item.title)
                T1Text(if (item.imported) "匯入" else "人工紀錄", MissyType.micro)
            }
            TimelineKind.MAIL -> {
                T1Text("來信", MissyType.micro)
                SpineTitle(item.title)
                if (item.excerpt.isNotEmpty()) MailSnippetText(item.excerpt, item.excerptIsSummary)
            }
            TimelineKind.UPDATE -> {
                SpineTitle("更新狀況")
                Meta("套用了 ${numberWithUnit(item.updateCount, "項")}")
            }
            else -> {
                val source = item.sourceLabel()
                T1Text("對話紀錄", MissyType.micro)
                SpineTitle(item.title.ifBlank { source })
                val status = metaLine(
                    listOf(
                        source.takeIf { item.title.isNotBlank() },
                        item.durationMs.takeIf { it > 0 }?.let(::shortDurationLabel),
                        "有逐字稿".takeIf { item.hasTranscript },
                    ),
                )
                if (status.isNotEmpty()) Meta(status)
            }
        }
    }
}

/** 原文看不出是哪一天的往來。 */
internal const val UNDATED_LABEL = "日期不明"

@Composable
private fun SpineTitle(text: String) =
    T1Text(text, MissyType.titleRow, maxLines = 3, overflow = TextOverflow.Ellipsis)

private fun TimelineItem.key(): String = noteId.ifEmpty { suggestionId.ifEmpty { mailId.ifEmpty { draftId } } }

private fun TimelineItem.sourceLabel(): String = when (kind) {
    TimelineKind.CALL -> "通話"
    TimelineKind.LINE_CALL -> "LINE\u00A0通話"
    else -> "會議"
}

/** 整段搬自 V0 `ui/ConversationScreens.kt` 的 `shortDurationLabel`。 */
private fun shortDurationLabel(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = totalSeconds % 3600 / 60
    val seconds = totalSeconds % 60
    return when {
        hours > 0 -> "${numberWithUnit(hours, "小時")}\u00A0${numberWithUnit(minutes, "分")}"
        minutes > 0 -> numberWithUnit(minutes, "分")
        else -> numberWithUnit(seconds, "秒")
    }
}

/** 「更新狀況」點開看當時套用的項目；只能看。 */
@Composable
internal fun UpdateRecordSheet(record: UpdateRecordView, actions: T1Actions) {
    MissyBottomSheet(title = "更新狀況", onDismissRequest = actions::dismissUpdateRecord) {
        Column(
            Modifier.fillMaxWidth().testTag("update-record"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Meta(record.timeLabel)
            record.items.forEach { item ->
                Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    T1Text(item.kind.recordLabel(), MissyType.label, MissyColors.textSecondary)
                    item.lines.forEach { Body(it) }
                }
            }
        }
    }
}

private fun DealUpdateItemKindUi.recordLabel(): String = when (this) {
    DealUpdateItemKindUi.ADD_FACT -> "新增事實"
    DealUpdateItemKindUi.REPLACE_FACT -> "取代事實"
    DealUpdateItemKindUi.CLOSE_TODO -> "收掉待辦"
    DealUpdateItemKindUi.ADD_TODO -> "新增待辦"
    DealUpdateItemKindUi.ANSWER_PENDING -> "回答待查"
    DealUpdateItemKindUi.UPDATE_TODO -> "改待辦"
    DealUpdateItemKindUi.REVISE_LETTER -> "改信稿"
    DealUpdateItemKindUi.RENAME_BRAND -> "改品牌名稱"
    DealUpdateItemKindUi.SET_EXPECTED_CLOSE -> "改預期成交日"
    DealUpdateItemKindUi.SET_PROGRESS -> "推進清單"
}

/**
 * 票 #396：新增或編輯一筆往來紀錄。欄位、按鈕順序、刪除確認與放棄確認整段照 V0
 * `ui/NoteEditorScreen.kt`；V2 的紀錄沒有聯絡人欄，沒搬。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NoteEditorScreen(ui: T1Ui, actions: T1Actions, editor: NoteEditorView) {
    var text by rememberSaveable(editor.token) { mutableStateOf(editor.initialText) }
    // 空字串＝匯入時看不出哪一天；不改日期就照舊沒有。
    var date by rememberSaveable(editor.token) { mutableStateOf(editor.initialDate?.toString().orEmpty()) }
    var showDatePicker by rememberSaveable(editor.token) { mutableStateOf(false) }
    var showDiscard by rememberSaveable(editor.token) { mutableStateOf(false) }
    var confirmDelete by rememberSaveable(editor.token) { mutableStateOf(false) }
    val dirty = text != editor.initialText || date != editor.initialDate?.toString().orEmpty()
    fun chosen(): LocalDate? = date.takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
    val goneElsewhere = editor.conflict != null && editor.conflict.latest == null

    fun leave() {
        if (dirty) showDiscard = true else actions.closeNote()
    }
    BackHandler { leave() }

    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = if (editor.noteId == null) "新增紀錄" else "編輯紀錄",
                recording = ui.home.recording != null,
                onBack = ::leave,
                sub = true,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(bottom = MissySpacing.x28),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                if (editor.brandName.isNotBlank()) {
                    T1Text(editor.brandName, MissyType.titleRow, MissyColors.textSecondary)
                }
                T1Text("紀錄內容", MissyType.label, MissyColors.textSecondary)
                T1Input(
                    value = text,
                    onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth().testTag("note-input"),
                    readOnly = editor.busy,
                )
                T1Text("日期", MissyType.label, MissyColors.textSecondary, Modifier.padding(top = MissySpacing.x4))
                NoteDateRow(chosen(), enabled = !editor.busy) { showDatePicker = true }
                editor.conflict?.let { conflict ->
                    Body(
                        conflict.latest?.let { "這筆紀錄剛在別處改成「$it」。" } ?: "這筆紀錄已經在別處刪掉了。",
                        modifier = Modifier.testTag("note-conflict"),
                    )
                }
                editor.error?.let { Body(it, modifier = Modifier.testTag("note-error")) }
                if (!editor.online) Meta("沒有網路，連上後再試", modifier = Modifier.testTag("note-offline"))
                PrimaryPillButton(
                    text = if (editor.busy) "保存中" else "保存紀錄",
                    onClick = { actions.submitNote(text, chosen()) },
                    enabled = !editor.busy && editor.online && !goneElsewhere && text.isNotBlank(),
                    fill = true,
                    modifier = Modifier.fillMaxWidth().padding(top = MissySpacing.x8).testTag("note-save"),
                )
                if (editor.noteId != null && !goneElsewhere) {
                    SmallPillButton(
                        "刪除紀錄",
                        onClick = { confirmDelete = true },
                        enabled = !editor.busy && editor.online,
                        fill = true,
                        modifier = Modifier.fillMaxWidth().testTag("note-delete"),
                    )
                }
                SmallPillButton(
                    "取消",
                    onClick = ::leave,
                    enabled = !editor.busy,
                    fill = true,
                    modifier = Modifier.fillMaxWidth().testTag("note-cancel"),
                )
            }
        }
    }

    if (showDatePicker) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = (chosen() ?: editor.today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = upToToday(editor.today),
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                SmallPillButton("確定", filled = true, onClick = {
                    state.selectedDateMillis?.let {
                        date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString()
                    }
                    showDatePicker = false
                })
            },
            dismissButton = { SmallPillButton("取消", onClick = { showDatePicker = false }) },
        ) { DatePicker(state = state) }
    }
    if (confirmDelete) {
        MissyAlertDialog(
            title = "刪除這筆紀錄？",
            text = "只刪除這一筆紀錄；會議、錄音與其他品牌紀錄不變",
            confirmLabel = "刪除",
            onConfirm = {
                confirmDelete = false
                actions.deleteNote()
            },
            dismissLabel = "取消",
            onDismissRequest = { confirmDelete = false },
        )
    }
    if (showDiscard) {
        DiscardChangesDialog(
            onDiscard = {
                showDiscard = false
                actions.closeNote()
            },
            onKeep = { showDiscard = false },
        )
    }
}

/** 紀錄是已經發生的事：照 V0 不能選未來日期（DatePicker 給的是 UTC 午夜）。 */
@OptIn(ExperimentalMaterial3Api::class)
internal fun upToToday(today: LocalDate): SelectableDates = object : SelectableDates {
    private val last = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= last
}

@Composable
private fun NoteDateRow(date: LocalDate?, enabled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.row)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "改日期", onClick = onClick)
            .testTag("note-date")
            .padding(horizontal = MissySpacing.x16),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(date?.let(T1Format::date) ?: UNDATED_LABEL, MissyType.body, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

/** 票 #396：品牌名稱下的備註；票 #538：沒有備註不顯示「加備註」，已有備註照舊顯示、可改。 */
@Composable
internal fun BrandNoteEntry(note: String, actions: T1Actions) {
    if (note.isBlank()) return
    val shape = RoundedCornerShape(MissyRadii.card)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .clickable(role = Role.Button, onClickLabel = "改備註", onClick = actions::openBrandNote)
            .testTag("brand-note")
            .padding(MissySpacing.x16),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        verticalAlignment = Alignment.Top,
    ) {
        Body(note, modifier = Modifier.weight(1f))
        Icon(Icons.Rounded.Edit, contentDescription = "改備註", tint = MissyColors.textPrimary)
    }
}

@Composable
internal fun BrandNoteSheet(panel: BrandNotePanelView, actions: T1Actions) {
    var text by rememberSaveable(panel.token) { mutableStateOf(panel.initial) }
    val tooLong = text.trim().let { it.codePointCount(0, it.length) > NOTE_MAX_CHARS }
    var showDiscard by rememberSaveable(panel.token) { mutableStateOf(false) }
    MissyBottomSheet(
        title = if (panel.initial.isBlank()) "加備註" else "品牌備註",
        onDismissRequest = actions::dismissBrandNote,
        onBlockedDismiss = if (text.trim() != panel.initial) ({ showDiscard = true }) else null,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Input(
                value = text,
                onValueChange = { text = it },
                placeholder = "這個品牌要記住的事",
                autoFocus = true,
                readOnly = panel.busy,
                error = tooLong,
                modifier = Modifier.fillMaxWidth().testTag("brand-note-input"),
            )
            if (tooLong) Meta("備註最多 ${numberWithUnit(NOTE_MAX_CHARS, "字")}")
            panel.conflict?.let {
                Body(
                    if (it.isBlank()) "備註剛在別處清空了。" else "備註剛在別處改成「$it」。",
                    modifier = Modifier.testTag("brand-note-conflict"),
                )
            }
            panel.error?.let { Body(it, modifier = Modifier.testTag("brand-note-error")) }
            if (!panel.online) Meta("沒有網路，連上後再試", modifier = Modifier.testTag("brand-note-offline"))
            PrimaryPillButton(
                if (panel.busy) "儲存中" else "儲存",
                onClick = { actions.submitBrandNote(text) },
                enabled = !panel.busy && panel.online && !tooLong &&
                    (text.trim() != panel.initial || panel.conflict != null),
                fill = true,
                modifier = Modifier.fillMaxWidth().testTag("brand-note-save"),
            )
        }
    }
    if (showDiscard) {
        DiscardChangesDialog(
            onDiscard = {
                showDiscard = false
                actions.dismissBrandNote()
            },
            onKeep = { showDiscard = false },
        )
    }
}

@Composable
private fun DiscardChangesDialog(onDiscard: () -> Unit, onKeep: () -> Unit) {
    MissyAlertDialog(
        title = "要放棄變更嗎？",
        text = "還沒儲存，離開後不會保留。",
        confirmLabel = "放棄變更",
        onConfirm = onDiscard,
        dismissLabel = "繼續編輯",
        onDismissRequest = onKeep,
    )
}
