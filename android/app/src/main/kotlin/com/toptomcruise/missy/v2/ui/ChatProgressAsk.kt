package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskStatus
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.ProgressKind
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.data.state.DealProgressUi
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import java.time.Instant
import java.time.ZoneId

/**
 * 票 #543：對話框裡的一題（照核准示意稿 `design/progress-ask-543/`）與階段紀錄面板裡的「以前記過的事」。
 */
data class ProgressAskOptionView(
    val intent: ProgressAskIntent,
    val label: String,
)

data class ProgressAskView(
    val questionId: String,
    val dealId: String,
    val brandName: String = "",
    val dealName: String = "",
    val draftId: String = "",
    val question: String,
    val reason: String,
    val options: List<ProgressAskOptionView>,
    val sourceTimecode: String = "",
    val sourceQuote: String = "",
    val sourceDateLabel: String = "",
    val status: ProgressAskStatus = ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED,
    val answerIntent: ProgressAskIntent = ProgressAskIntent.PROGRESS_ASK_INTENT_UNSPECIFIED,
    val answerText: String = "",
    val todoText: String = "",
    val todoDueLabel: String = "",
    val recordedText: String = "",
    val stageChangeLabel: String = "",
    val needsWonConfirm: Boolean = false,
    val dateLabel: String = "",
    val resultSummary: String = "",
    val canUndo: Boolean = false,
    val revision: Long = 1L,
)

private val STAGE_LABEL_BY_NUM = mapOf(
    1 to "潛在",
    2 to "提案／報價",
    3 to "議價",
    4 to "成交",
    5 to "未成交",
)

internal fun stageLabelOf(code: Int): String = STAGE_LABEL_BY_NUM[code].orEmpty()

@Composable
private fun PenChip(label: String, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    val clickable = if (onClick != null) {
        Modifier
            .heightIn(min = MissySizes.minTouch)
            .clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier
    }
    Box(
        modifier = modifier
            .then(clickable),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .clip(RoundedCornerShape(MissyRadii.chip))
                .background(MissyColors.penTint)
                .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x4),
        ) {
            Text(
                label,
                style = MissyType.micro.copy(fontFeatureSettings = "tnum"),
                color = MissyColors.pen,
            )
        }
    }
}

@Composable
private fun DoneBadge(label: String) {
    Box(
        Modifier
            .clip(RoundedCornerShape(MissyRadii.chip))
            .background(MissyColors.doneTint)
            .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x4),
    ) {
        Text(label, style = MissyType.micro, color = MissyColors.done)
    }
}

/**
 * 對話框裡的提問卡：
 * - 未回答（`ASKED`）：霧灰泡泡（`sunken`）＋「Missy 問你」＋題目＋原因＋藍字時間碼＋三顆可換行選項按鈕。
 * - 已回答：泡泡標「已回答・…」並拿掉選項；下方接使用者泡泡與白底結果卡（附「復原」）。
 * - 復原後：題目回到可回答狀態，下方附「已復原，可以重新回答。」卡。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatProgressAskCard(
    ask: ProgressAskView,
    canAct: Boolean,
    actions: T1Actions,
) {
    val isAsked = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED
    val isDone = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED
    val isTodo = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_TODO_CREATED
    val isSkip = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED

    Column(
        Modifier.fillMaxWidth().testTag("progress-ask:${ask.questionId}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Box(
                Modifier.padding(top = 4.dp).size(28.dp).clip(CircleShape)
                    .background(MissyColors.canvas, CircleShape)
                    .border(1.dp, MissyColors.borderStrong, CircleShape),
                contentAlignment = Alignment.Center,
            ) { MissyMark(25.dp, MissyMood.Idle) }
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.sunken)
                    .padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    Text("Missy 問你", style = MissyType.label, color = MissyColors.textSecondary)
                    if (!isAsked && ask.answerText.isNotBlank()) {
                        Text(
                            "已回答・${ask.answerText}",
                            style = MissyType.label,
                            color = MissyColors.textPrimary,
                            modifier = Modifier.testTag("progress-ask-answered:${ask.questionId}"),
                        )
                    }
                }
                Text(
                    noOrphan(ask.question),
                    style = MissyType.titleRow.copy(fontWeight = FontWeight.Bold),
                    color = MissyColors.textPrimary,
                )
                if (ask.reason.isNotBlank()) {
                    Text(
                        noOrphan(ask.reason),
                        style = MissyType.meta,
                        color = MissyColors.textSecondary,
                    )
                }
                if (ask.sourceTimecode.isNotBlank()) {
                    PenChip(
                        label = ask.sourceTimecode,
                        onClick = { actions.openProgressAskSource(ask.questionId) },
                        modifier = Modifier
                            .testTag("progress-ask-source:${ask.questionId}")
                            .semantics { contentDescription = "查看來源：${ask.sourceTimecode}" },
                    )
                }
                if (isAsked) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        ask.options.forEach { option ->
                            SmallPillButton(
                                text = option.label,
                                onClick = { actions.answerProgressAsk(ask.questionId, option.intent, option.label) },
                                enabled = canAct,
                                modifier = Modifier.testTag("progress-ask-opt:${ask.questionId}:${option.intent.name}"),
                            )
                        }
                    }
                }
            }
        }

        if (!isAsked && ask.answerText.isNotBlank()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(20.dp, 20.dp, 8.dp, 20.dp))
                        .background(MissyColors.textPrimary)
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                ) {
                    Text(noOrphan(ask.answerText), style = MissyType.body, color = MissyColors.textInverse)
                }
            }
        }

        if (isDone || isTodo || isSkip) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Spacer(Modifier.size(28.dp))
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                        .padding(MissySpacing.x16)
                        .testTag("progress-ask-result:${ask.questionId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    when {
                        isDone -> {
                            Text("記下來了", style = MissyType.label, color = MissyColors.textSecondary)
                            if (ask.recordedText.isNotBlank()) {
                                Text(noOrphan(ask.recordedText), style = MissyType.body, color = MissyColors.textPrimary)
                            }
                            if (ask.stageChangeLabel.isNotBlank()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    DoneBadge("已更新")
                                    Text(ask.stageChangeLabel, style = MissyType.body.copy(fontWeight = FontWeight.SemiBold), color = MissyColors.textPrimary)
                                }
                            }
                            if (ask.needsWonConfirm) {
                                Text(
                                    noOrphan("要標成成交嗎？我還沒幫你改。"),
                                    style = MissyType.body,
                                    color = MissyColors.textPrimary,
                                    modifier = Modifier.testTag("progress-ask-won-gate:${ask.questionId}"),
                                )
                                PrimaryPillButton(
                                    text = "標成成交",
                                    onClick = { actions.confirmDealWonFromAsk(ask.dealId) },
                                    enabled = canAct,
                                    modifier = Modifier.testTag("progress-ask-won-confirm:${ask.questionId}"),
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (ask.dateLabel.isNotBlank()) {
                                    Text(ask.dateLabel, style = MissyType.meta, color = MissyColors.textPrimary)
                                }
                                PenChip("你說的")
                            }
                        }
                        isTodo -> {
                            Text("已加入待辦", style = MissyType.label, color = MissyColors.textSecondary)
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                            ) {
                                Box(
                                    Modifier.size(20.dp)
                                        .border(1.5.dp, MissyColors.borderUi, RoundedCornerShape(6.dp)),
                                )
                                Text(
                                    noOrphan(ask.todoText.ifBlank { ask.question }),
                                    style = MissyType.body,
                                    color = MissyColors.textPrimary,
                                )
                            }
                            if (ask.todoDueLabel.isNotBlank()) {
                                Text(ask.todoDueLabel, style = MissyType.titleRow.copy(fontWeight = FontWeight.Bold), color = MissyColors.textPrimary)
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (ask.sourceTimecode.isNotBlank()) {
                                    PenChip("看來源", onClick = { actions.openProgressAskSource(ask.questionId) })
                                }
                                if (ask.dateLabel.isNotBlank()) {
                                    Text(ask.dateLabel, style = MissyType.meta, color = MissyColors.textSecondary)
                                }
                            }
                        }
                        isSkip -> {
                            Text("記下來了", style = MissyType.label, color = MissyColors.textSecondary)
                            Text("好，以後不再問這件事", style = MissyType.titleRow, color = MissyColors.textPrimary)
                            Text("這個問題不會再出現", style = MissyType.meta, color = MissyColors.textSecondary)
                            PenChip("你說的")
                        }
                    }
                    if (ask.canUndo) {
                        SmallPillButton(
                            text = "復原",
                            onClick = { actions.undoProgressAsk(ask.questionId) },
                            enabled = canAct,
                            modifier = Modifier.testTag("progress-ask-undo:${ask.questionId}"),
                        )
                    }
                }
            }
        } else if (ask.resultSummary.isNotBlank()) {
            // 復原後回到可重新回答的狀態，底下顯示清楚說明。
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Spacer(Modifier.size(28.dp))
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                        .padding(MissySpacing.x16)
                        .testTag("progress-ask-undone:${ask.questionId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    Text("已復原", style = MissyType.label, color = MissyColors.textSecondary)
                    Text(noOrphan(ask.resultSummary), style = MissyType.body, color = MissyColors.textPrimary)
                }
            }
        }
    }
}

/** 來源說明面板（對應示意稿 `01b-source-sheet.png`）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProgressAskSourceSheet(
    ask: ProgressAskView,
    onDismiss: () -> Unit,
    onOpenDraft: (String) -> Unit,
) {
    MissyBottomSheet(title = "問題依據", onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().testTag("progress-ask-source-sheet"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            if (ask.sourceDateLabel.isNotBlank() || ask.sourceTimecode.isNotBlank()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    if (ask.sourceDateLabel.isNotBlank()) Text(ask.sourceDateLabel, style = MissyType.meta, color = MissyColors.textSecondary)
                    if (ask.sourceTimecode.isNotBlank()) PenChip(ask.sourceTimecode)
                }
            }
            if (ask.sourceQuote.isNotBlank()) {
                Text(
                    noOrphan("「${ask.sourceQuote}」"),
                    style = MissyType.body,
                    color = MissyColors.pen,
                )
            } else {
                Text("原始摘錄已到期或移除。", style = MissyType.meta, color = MissyColors.textSecondary)
            }
            if (ask.draftId.isNotBlank()) {
                SmallPillButton(
                    text = "看那場會議",
                    onClick = {
                        onDismiss()
                        onOpenDraft(ask.draftId)
                    },
                    modifier = Modifier.testTag("progress-ask-open-draft"),
                )
            }
        }
    }
}

/**
 * 票 #543：階段紀錄面板裡的「以前記過的事」（對應示意稿 `09b-stage-sheet.png`）。
 * 商機頁拿掉推進清單後，過去填過的所有勾選、條件值、備註、Missy 自動記錄與復原入口都留在這裡。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StageRecordedItems(
    stage: DealPhase,
    progress: DealProgressUi?,
    autoActions: List<DraftAutoAction>,
    online: Boolean,
    busy: Boolean,
    actions: T1Actions,
) {
    var openAutoId by remember(stage) { mutableStateOf<String?>(null) }
    val recorded = remember(stage, progress, autoActions) {
        if (progress == null) return@remember emptyList<StageRecordedRow>()
        PROGRESS_ITEMS
            .filter { it.stage == stage && it.kind != ProgressKind.MEDDIC }
            .mapNotNull { item ->
                val entry = progress.entries[item.id]
                val auto = autoActions
                    .filter {
                        it.kind == DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_PROGRESS &&
                            it.itemId == item.id &&
                            it.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED
                    }
                    .maxByOrNull { it.occurredAt?.seconds ?: 0L }
                when (item.kind) {
                    ProgressKind.MEETING -> if (item.id in progress.done) {
                        StageRecordedRow(item.id, item.label, "", null, auto)
                    } else null
                    ProgressKind.ACTION -> if (entry?.done == true) {
                        val title = if (entry.note.isNotBlank()) "${item.label}：${entry.note}" else item.label
                        val date = entry.takeIf { it.hasRecordedAt() }?.recordedAt?.let {
                            T1Format.date(Instant.ofEpochSecond(it.seconds).atZone(ZoneId.systemDefault()).toLocalDate())
                        }
                        StageRecordedRow(item.id, title, "", date, auto)
                    } else null
                    ProgressKind.TERM -> if (entry?.hasValue() == true) {
                        val display = progressTermDisplay(entry.value) { T1Format.date(it) }
                        val date = entry.takeIf { it.hasRecordedAt() }?.recordedAt?.let {
                            T1Format.date(Instant.ofEpochSecond(it.seconds).atZone(ZoneId.systemDefault()).toLocalDate())
                        }
                        StageRecordedRow(item.id, "${item.label}：$display", "", date, auto)
                    } else null
                    ProgressKind.MEDDIC -> null
                }
            }
    }
    Column(
        Modifier.fillMaxWidth().testTag("stage-recorded-items"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Text("以前記過的事", style = MissyType.label, color = MissyColors.textSecondary)
        if (recorded.isEmpty()) {
            Text(
                "這個階段目前沒有記下的事。",
                style = MissyType.meta,
                color = MissyColors.textSecondary,
                modifier = Modifier.testTag("stage-recorded-empty"),
            )
            return@Column
        }
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.card))
                .background(MissyColors.raised)
                .border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card)),
        ) {
            recorded.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider(color = MissyColors.borderSubtle)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(MissySpacing.x16)
                        .testTag("stage-recorded:${row.itemId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    Text(noOrphan(row.title), style = MissyType.titleRow, color = MissyColors.textPrimary)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        row.dateLabel?.let {
                            Text(it, style = MissyType.meta, color = MissyColors.textPrimary)
                        }
                        val auto = row.autoAction
                        if (auto != null) {
                            SmallPillButton(
                                text = "Missy 記的",
                                onClick = { openAutoId = row.itemId.takeIf { openAutoId != row.itemId } },
                                modifier = Modifier.testTag("stage-recorded-auto:${row.itemId}"),
                            )
                        } else {
                            PenChip("已記錄")
                        }
                    }
                    if (openAutoId == row.itemId && row.autoAction != null) {
                        AutoBasisDetail(
                            row.autoAction,
                            online = online,
                            busy = busy,
                            actions = actions,
                            testTag = "stage-recorded:${row.itemId}",
                            openDraft = { actions.openDraftById(it, DraftTab.Summary) },
                        )
                    }
                }
            }
        }
    }
}

private data class StageRecordedRow(
    val itemId: String,
    val title: String,
    val detail: String,
    val dateLabel: String?,
    val autoAction: DraftAutoAction?,
)
