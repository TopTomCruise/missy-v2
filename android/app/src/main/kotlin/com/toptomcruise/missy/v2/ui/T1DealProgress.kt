package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DealPaymentMethodOption
import com.toptomcruise.missy.v2.DealPaymentTerms
import com.toptomcruise.missy.v2.DealPaymentTermsOption
import com.toptomcruise.missy.v2.DealProgressCandidate
import com.toptomcruise.missy.v2.DealProgressCandidateState
import com.toptomcruise.missy.v2.DealProgressDecision
import com.toptomcruise.missy.v2.DealProgressEntry
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.PROGRESS_NOTE_MAX
import com.toptomcruise.missy.v2.data.domain.PROGRESS_STAGES
import com.toptomcruise.missy.v2.data.domain.ProgressItem
import com.toptomcruise.missy.v2.data.domain.ProgressKind
import com.toptomcruise.missy.v2.data.domain.ProgressTerm
import com.toptomcruise.missy.v2.data.domain.StageSuggestion
import com.toptomcruise.missy.v2.data.domain.TERM_TEXT_MAX
import com.toptomcruise.missy.v2.data.domain.paymentMethodLabel
import com.toptomcruise.missy.v2.data.domain.paymentTermsNeedsDays
import com.toptomcruise.missy.v2.data.domain.paymentTermsOptionLabel
import com.toptomcruise.missy.v2.data.domain.paymentTermsProblem
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/*
 * 票 #413：商機頁的「推進」，搬自 V0 `ui/ProgressSection.kt`。
 * 痛點、指標、支持者、決策者照 V0 只在小蛇卡顯示，這裡不重複列。
 */

private fun itemsOf(stage: com.toptomcruise.missy.v2.data.deal.DealPhase): List<ProgressItem> =
    PROGRESS_ITEMS.filter { it.stage == stage && it.kind != ProgressKind.MEDDIC }

/** 一次只開一個填寫區；版本變了（存好了、或別處改過）就收起來，露出最新的值。 */
private fun editorKey(item: ProgressItem, entry: DealProgressEntry?): String = "${item.id}:${entry?.revision ?: 0}"

private data class ProgressAutoEvent(
    val action: DraftAutoAction? = null,
    val candidate: DealProgressCandidate? = null,
    val seconds: Long = 0,
    val nanos: Int = 0,
)

/** 同一項只留目前有效的自動項目或還在等他決定的最新那場建議。 */
private fun progressEventFor(deal: DealSummaryView, progress: DealProgressUi, itemId: String): ProgressAutoEvent? {
    val applied = deal.autoActions
        .filter {
            it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS &&
                it.itemId == itemId &&
                it.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED
        }
        .map {
            ProgressAutoEvent(
                action = it,
                seconds = it.occurredAt?.seconds ?: 0L,
                nanos = it.occurredAt?.nanos ?: 0,
            )
        }
        .maxWithOrNull(compareBy<ProgressAutoEvent>({ it.seconds }, { it.nanos }))
    val newestCandidate = progress.candidates
        .filter { it.itemId == itemId }
        .maxWithOrNull(compareBy<DealProgressCandidate>({ it.occurredAt?.seconds ?: 0L }, { it.occurredAt?.nanos ?: 0 }))
    val pending = newestCandidate
        ?.takeIf {
            it.state == DealProgressCandidateState.DEAL_PROGRESS_CANDIDATE_STATE_PENDING &&
                (it.autoState == DraftAutoState.DRAFT_AUTO_STATE_UNSPECIFIED ||
                    it.autoState == DraftAutoState.DRAFT_AUTO_STATE_PENDING)
        }
        ?.let {
            ProgressAutoEvent(
                candidate = it,
                seconds = it.occurredAt?.seconds ?: 0L,
                nanos = it.occurredAt?.nanos ?: 0,
            )
        }
    if (pending == null) return applied
    if (applied == null) return pending
    val pendingNewer = pending.seconds > applied.seconds ||
        (pending.seconds == applied.seconds && pending.nanos >= applied.nanos)
    return if (pendingNewer) pending else applied
}

/** 清單上列出的項目（MEDDIC 那幾項只在小蛇卡）。 */
private val LISTED_ITEMS = PROGRESS_ITEMS.filter { it.kind != ProgressKind.MEDDIC }

/** 票 #538：清單收合時，階段建議與「留目前／用這次」放在頁面上方。 */
@Composable
internal fun DealProgressDecisions(deal: DealSummaryView, online: Boolean, busy: Boolean, actions: T1Actions) {
    val progress = deal.progress ?: return
    val pending = LISTED_ITEMS.mapNotNull { item ->
        progressEventFor(deal, progress, item.id)?.candidate?.let { item to it }
    }
    if (progress.suggestion == null && pending.isEmpty()) return
    Column(Modifier.fillMaxWidth()) {
        progress.suggestion?.let { SuggestionCard(it, online && !busy, actions) }
        pending.forEach { (item, candidate) ->
            key(deal.dealId, item.id) {
                val entry = progress.entries[item.id]
                // 離開了那一項，要寫出是哪一項、現在記的是什麼。
                Meta(item.label)
                Meta(
                    noOrphan(
                        "目前：" + if (item.kind == ProgressKind.TERM) {
                            progressTermDisplay(entry?.takeIf { it.hasValue() }?.value) { T1Format.date(it) }
                        } else if (entry?.done == true) {
                            "完成"
                        } else {
                            "未完成"
                        },
                    ),
                )
                ProgressPendingDecision(item, candidate, deal.dealId, entry?.revision ?: 0, online && !busy, actions)
            }
        }
        if (!online) Meta("沒有網路，連上後才能改")
    }
}

@Composable
internal fun DealProgressSection(
    deal: DealSummaryView,
    online: Boolean,
    busy: Boolean,
    actions: T1Actions,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val progress = deal.progress ?: return
    var showAll by rememberSaveable(deal.dealId) { mutableStateOf(false) }
    var openStage by rememberSaveable(deal.dealId) { mutableStateOf<String?>(null) }
    var editor by rememberSaveable(deal.dealId) { mutableStateOf<String?>(null) }
    var autoOpen by rememberSaveable(deal.dealId) { mutableStateOf<String?>(null) }
    // 未成交不是一階：只從「看全部階段」看。
    val current = deal.stage.takeIf { it in PROGRESS_STAGES }
    // 跟各項身上的「Missy 記的」用同一個判斷，數字才對得起來。
    val autoCount = LISTED_ITEMS.count {
        progressEventFor(deal, progress, it.id)?.action?.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED
    }
    val items: @Composable (List<ProgressItem>) -> Unit = { list ->
        list.forEach { item ->
            key(deal.dealId, item.id) {
                val entry = progress.entries[item.id]
                val event = progressEventFor(deal, progress, item.id)
                val autoAction = event?.action?.takeIf { it.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED }
                val pending = event?.candidate
                when (item.kind) {
                    ProgressKind.MEETING -> MeetingItem(item, item.id in progress.done)
                    ProgressKind.ACTION -> ActionItem(
                        item, entry, online && !busy, actions,
                        autoAction = autoAction,
                        pending = pending,
                        dealId = deal.dealId,
                        baseRevision = entry?.revision ?: 0,
                        autoOpen = autoOpen == item.id,
                        onToggleAuto = { autoOpen = item.id.takeIf { autoOpen != item.id } },
                        online = online,
                        busy = busy,
                    )
                    ProgressKind.TERM -> TermItem(
                        item,
                        entry,
                        today = progress.today,
                        expanded = editor == editorKey(item, entry),
                        online = online,
                        busy = busy,
                        onToggle = { editor = editorKey(item, entry).takeIf { it != editor } },
                        actions = actions,
                        autoAction = autoAction,
                        pending = pending,
                        dealId = deal.dealId,
                        baseRevision = entry?.revision ?: 0,
                        autoOpen = autoOpen == item.id,
                        onToggleAuto = { autoOpen = item.id.takeIf { autoOpen != item.id } },
                    )
                    ProgressKind.MEDDIC -> Unit
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().testTag("deal-progress")) {
        // 票 #538：推進清單先收成一行放在最後，不重畫。
        DisclosureRow(
            label = "推進",
            expanded = expanded,
            tag = "progress-section-toggle",
            count = if (autoCount > 0) "Missy 記了 ${numberWithUnit(autoCount, "項")}" else null,
            onToggle = onToggle,
        )
        MissyFoldContainer(expanded = expanded) {
            progress.suggestion?.let { SuggestionCard(it, online && !busy, actions) }
            current?.let { items(itemsOf(it)) }
            if (!online) Meta("沒有網路，連上後才能改", modifier = Modifier.testTag("progress-offline"))
            DisclosureRow(
                if (showAll) "收起其他階段" else "看全部階段",
                expanded = showAll,
                tag = "progress-all",
            ) {
                showAll = !showAll
                if (!showAll) openStage = null
            }
            if (showAll) {
                PROGRESS_STAGES.filter { it != current }.forEach { stage ->
                    val list = itemsOf(stage)
                    val count = "${list.count { it.id in progress.done }}／${list.size}"
                    DisclosureRow(
                        stage.label(),
                        expanded = openStage == stage.name,
                        tag = "progress-stage-${stage.name}",
                        count = count,
                    ) { openStage = stage.name.takeIf { it != openStage } }
                    if (openStage == stage.name) items(list)
                }
            }
        }
    }
}

/** 「看全部階段」與其他階段那幾列。 */
@Composable
private fun DisclosureRow(label: String, expanded: Boolean, tag: String, count: String? = null, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { stateDescription = if (expanded) "已展開" else "已收合" }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        T1Text(label, MissyType.titleRow, modifier = Modifier.weight(1f))
        count?.let { T1Text(it, MissyType.label, MissyColors.textSecondary) }
        Chevron(expanded)
    }
}

@Composable
private fun Chevron(expanded: Boolean) = Icon(
    if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowRight,
    contentDescription = null,
    tint = MissyColors.iconMuted,
)

/** V0 的「Missy 建議　建議進入：…」：按「確認」才改階段。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SuggestionCard(suggestion: StageSuggestion, enabled: Boolean, actions: T1Actions) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = MissySpacing.x8)
            .background(MissyColors.sunken, RoundedCornerShape(16.dp))
            .padding(MissySpacing.x16)
            .testTag("progress-suggestion"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            T1Text("Missy 建議", MissyType.micro, MissyColors.textSecondary)
            T1Text(noOrphan("建議進入：${suggestion.target.label()}"), MissyType.titleRow)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                "確認",
                onClick = actions::confirmStageSuggestion,
                modifier = Modifier.testTag("progress-confirm"),
                filled = true,
                enabled = enabled,
            )
            SmallPillButton(
                "忽略",
                onClick = actions::dismissStageSuggestion,
                modifier = Modifier.testTag("progress-dismiss"),
                enabled = enabled,
            )
        }
    }
}

/** 有會議就自己完成，沒有可按的東西。 */
@Composable
private fun MeetingItem(item: ProgressItem, done: Boolean) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(vertical = MissySpacing.x8)
            .semantics(mergeDescendants = true) {}
            .testTag("progress-${item.id}"),
    ) {
        T1Text(item.label, MissyType.titleRow)
        Meta(if (done) "已完成" else "未完成")
    }
}

/** 勾選類：勾完成，完成後可以加一句備註（V0 `ActionItem`）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionItem(
    item: ProgressItem,
    entry: DealProgressEntry?,
    enabled: Boolean,
    actions: T1Actions,
    autoAction: DraftAutoAction?,
    pending: DealProgressCandidate?,
    dealId: String,
    baseRevision: Long,
    autoOpen: Boolean,
    onToggleAuto: () -> Unit,
    online: Boolean,
    busy: Boolean,
) {
    val done = entry?.done == true
    val saved = entry?.note.orEmpty()
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .toggleable(value = done, enabled = enabled, role = Role.Checkbox) { actions.checkDealProgress(item.id, it, saved) }
                .padding(vertical = MissySpacing.x8)
                .testTag("progress-${item.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Checkbox(
                checked = done,
                onCheckedChange = null,
                enabled = enabled,
                colors = CheckboxDefaults.colors(checkedColor = MissyColors.done, uncheckedColor = MissyColors.borderUi),
            )
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text(item.label, MissyType.titleRow, modifier = Modifier.weight(1f, fill = false))
                    if (autoAction != null) {
                        SmallPillButton(
                            "Missy 記的",
                            onClick = onToggleAuto,
                            modifier = Modifier.testTag("progress-missy:${item.id}"),
                        )
                    }
                }
                Meta(
                    if (done && entry != null) {
                        metaLine(listOf("完成", T1Format.date(entry.recordedAt.seconds * 1000)))
                    } else {
                        "未完成"
                    },
                )
            }
        }
        if (autoAction != null && autoOpen) {
            AutoBasisDetail(autoAction, online, busy, actions, testTag = "progress:${item.id}")
        }
        pending?.let { ProgressPendingDecision(item, it, dealId, baseRevision, enabled, actions) }
        if (done) {
            var note by rememberSaveable(entry?.revision) { mutableStateOf(saved) }
            val tooLong = note.trim().length > PROGRESS_NOTE_MAX
            Meta("備註")
            T1Input(
                note,
                { note = it },
                Modifier.testTag("progress-note-${item.id}"),
                singleLine = true,
                error = tooLong,
                readOnly = !enabled,
            )
            if (tooLong) {
                Body("備註最多 $PROGRESS_NOTE_MAX 字")
            } else if (note.trim() != saved) {
                SmallPillButton(
                    "儲存",
                    onClick = { actions.checkDealProgress(item.id, true, note.trim()) },
                    modifier = Modifier.testTag("progress-note-save-${item.id}"),
                    enabled = enabled,
                )
            }
            Spacer(Modifier.height(MissySpacing.x8))
        }
    }
}

/** 條件類：點整列開填寫區（V0 `DealTermItem`）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TermItem(
    item: ProgressItem,
    entry: DealProgressEntry?,
    today: LocalDate,
    expanded: Boolean,
    online: Boolean,
    busy: Boolean,
    onToggle: () -> Unit,
    actions: T1Actions,
    autoAction: DraftAutoAction?,
    pending: DealProgressCandidate?,
    dealId: String,
    baseRevision: Long,
    autoOpen: Boolean,
    onToggleAuto: () -> Unit,
) {
    val value = entry?.takeIf { it.hasValue() }?.value
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, enabled = online && !busy, onClick = onToggle)
                .padding(vertical = MissySpacing.x8)
                .testTag("progress-${item.id}"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Column(Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text(item.label, MissyType.titleRow, modifier = Modifier.weight(1f, fill = false))
                    if (autoAction != null) {
                        SmallPillButton(
                            "Missy 記的",
                            onClick = onToggleAuto,
                            modifier = Modifier.testTag("progress-missy:${item.id}"),
                        )
                    }
                }
                Meta(noOrphan(progressTermDisplay(value) { T1Format.date(it) }))
            }
            if (value != null) {
                Icon(Icons.Rounded.Check, contentDescription = "已填", tint = MissyColors.done)
            }
            Chevron(expanded)
        }
        if (autoAction != null && (autoOpen || expanded)) {
            AutoBasisDetail(autoAction, online, busy, actions, testTag = "progress:${item.id}")
        }
        pending?.let { ProgressPendingDecision(item, it, dealId, baseRevision, online && !busy, actions) }
        if (expanded) TermEditor(item, value, today, online && !busy, onCancel = onToggle, actions = actions)
    }
}

/** 票 #509：跟他自己填的不一樣時，直接放在那一項旁邊等他選留目前／用這次。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProgressPendingDecision(
    item: ProgressItem,
    candidate: DealProgressCandidate,
    dealId: String,
    baseRevision: Long,
    enabled: Boolean,
    actions: T1Actions,
) {
    val value = if (candidate.hasValue()) progressTermDisplay(candidate.value) { T1Format.date(it) } else "完成"
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = MissySpacing.x8)
            .background(MissyColors.sunken, RoundedCornerShape(16.dp))
            .padding(MissySpacing.x12)
            .testTag("progress-decision:${item.id}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        T1Text("Missy 建議", MissyType.micro, MissyColors.textSecondary)
        T1Text(noOrphan("這次：$value"), MissyType.titleRow)
        if (candidate.quote.isNotBlank()) {
            T1Text(noOrphan("「${candidate.quote}」"), MissyType.meta, MissyColors.textPrimary)
        }
        candidate.occurredAt?.let { Meta(T1Format.date(it.seconds * 1000)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                "留目前",
                onClick = {
                    actions.decideProgressCandidate(
                        dealId, candidate.draftId, item.id,
                        DealProgressDecision.DEAL_PROGRESS_DECISION_KEEP, baseRevision,
                    )
                },
                modifier = Modifier.testTag("progress-decision-keep:${item.id}"),
                enabled = enabled,
            )
            SmallPillButton(
                "用這次",
                onClick = {
                    actions.decideProgressCandidate(
                        dealId, candidate.draftId, item.id,
                        DealProgressDecision.DEAL_PROGRESS_DECISION_CONFIRM, baseRevision,
                    )
                },
                modifier = Modifier.testTag("progress-decision-use:${item.id}"),
                enabled = enabled,
            )
        }
        if (!enabled) Meta("沒有網路，連上後才能改")
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun TermEditor(
    item: ProgressItem,
    current: DealTermValue?,
    today: LocalDate,
    enabled: Boolean,
    onCancel: () -> Unit,
    actions: T1Actions,
) {
    var text by rememberSaveable(item.id) {
        mutableStateOf(current?.takeIf { it.hasText() }?.text ?: current?.paymentTerms?.other.orEmpty())
    }
    var date by rememberSaveable(item.id) { mutableStateOf(current?.takeIf { it.hasDate() }?.date ?: today.toString()) }
    var picking by rememberSaveable(item.id) { mutableStateOf(false) }
    var terms by rememberSaveable(item.id) {
        mutableStateOf(
            current?.takeIf { it.hasPaymentTerms() }?.paymentTerms?.option
                ?: DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_PREPAID,
        )
    }
    var days by rememberSaveable(item.id) {
        mutableStateOf(current?.paymentTerms?.takeIf { it.hasDays() }?.days?.toString().orEmpty())
    }
    var method by rememberSaveable(item.id) {
        mutableStateOf(
            current?.takeIf { it.hasPaymentMethod() }?.paymentMethod
                ?: DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_BANK_TRANSFER,
        )
    }
    var error by rememberSaveable(item.id) { mutableStateOf<String?>(null) }
    val counted: @Composable (String) -> Unit = { placeholder ->
        T1Input(
            text,
            { if (it.length <= TERM_TEXT_MAX) text = it },
            Modifier.testTag("progress-text"),
            placeholder = placeholder,
            readOnly = !enabled,
        )
        Meta("${text.length}／$TERM_TEXT_MAX")
    }
    Column(
        Modifier.fillMaxWidth().padding(bottom = MissySpacing.x12).testTag("progress-editor"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        when (item.term) {
            ProgressTerm.DATE -> Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.minTouch)
                    .clickable(role = Role.Button, enabled = enabled) { picking = true }
                    .testTag("progress-date"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text(T1Format.date(LocalDate.parse(date)), MissyType.titleRow, modifier = Modifier.weight(1f))
                Chevron(expanded = false)
            }
            ProgressTerm.TEXT -> counted(item.label)
            ProgressTerm.PAYMENT_METHOD -> DealPaymentMethodOption.entries
                .filter { it != DealPaymentMethodOption.DEAL_PAYMENT_METHOD_OPTION_UNSPECIFIED && it != DealPaymentMethodOption.UNRECOGNIZED }
                .forEach { option -> StageChoiceRow(paymentMethodLabel(option), method == option, { method = option }) }
            ProgressTerm.PAYMENT_TERMS -> {
                DealPaymentTermsOption.entries
                    .filter { it != DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_UNSPECIFIED && it != DealPaymentTermsOption.UNRECOGNIZED }
                    .forEach { option ->
                        StageChoiceRow(paymentTermsOptionLabel(option), terms == option, {
                            terms = option
                            error = null
                        })
                    }
                if (paymentTermsNeedsDays(terms)) {
                    Meta("天數")
                    T1Input(
                        days,
                        { typed -> if (typed.length <= 3 && typed.all(Char::isDigit)) days = typed },
                        Modifier.testTag("progress-days"),
                        singleLine = true,
                        readOnly = !enabled,
                        keyboardType = KeyboardType.Number,
                    )
                } else if (terms == DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_OTHER) {
                    counted("付款條件")
                }
            }
            null -> Unit
        }
        error?.let { Body(it, modifier = Modifier.testTag("progress-error")) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                "儲存",
                onClick = {
                    val builder = DealTermValue.newBuilder()
                    error = when (item.term) {
                        ProgressTerm.DATE -> null.also { builder.date = date }
                        ProgressTerm.TEXT -> if (text.isBlank()) "請輸入內容" else null.also { builder.text = text.trim() }
                        ProgressTerm.PAYMENT_METHOD -> null.also { builder.paymentMethod = method }
                        ProgressTerm.PAYMENT_TERMS -> {
                            val filled = DealPaymentTerms.newBuilder().setOption(terms)
                            if (paymentTermsNeedsDays(terms)) days.toIntOrNull()?.let(filled::setDays)
                            if (terms == DealPaymentTermsOption.DEAL_PAYMENT_TERMS_OPTION_OTHER) filled.other = text.trim()
                            builder.setPaymentTerms(filled)
                            paymentTermsProblem(filled.build())
                        }
                        null -> return@SmallPillButton
                    }
                    if (error != null) return@SmallPillButton
                    // 沒改就只是收起來，不送。
                    if (builder.build() == current) onCancel() else actions.saveDealTerm(item.id, builder.build())
                },
                modifier = Modifier.testTag("progress-save"),
                enabled = enabled,
            )
            if (current != null) {
                SmallPillButton(
                    "清除",
                    onClick = { actions.saveDealTerm(item.id, null) },
                    modifier = Modifier.testTag("progress-clear"),
                    enabled = enabled,
                )
            }
            SmallPillButton("取消", onClick = onCancel, modifier = Modifier.testTag("progress-cancel"))
        }
    }
    if (picking) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                SmallPillButton("確定", filled = true, onClick = {
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    picking = false
                })
            },
            dismissButton = { SmallPillButton("取消", onClick = { picking = false }) },
        ) { DatePicker(state = state) }
    }
}
