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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan

/** 票 #543：三顆鈕對應的既有待辦動作：完成、改日期或稍後、移除。 */
enum class TodoAskAnswer { DONE, NOT_YET, SKIP }

/** 對話框裡的一張提問待辦；每一格都是從那件待辦讀出來的。 */
data class TodoAskView(
    val todoId: String,
    val dealId: String,
    val brandName: String = "",
    val dealName: String = "",
    val text: String,
    val reason: String,
    val dueLabel: String = "",
    val draftId: String = "",
    /** 空白＝沒有來源可看。 */
    val sourceChip: String = "",
    val quote: String = "",
    /** 原句在這支手機的逐字稿找得到：才可以標「」原話。 */
    val quoteSaid: Boolean = false,
    val sourceDateLabel: String = "",
    val doneLabel: String,
    val notYetLabel: String,
    val skipLabel: String,
    val answered: TodoAskAnswer? = null,
    val resultText: String = "",
    val needsWonConfirm: Boolean = false,
    val canAct: Boolean = false,
    val canUndo: Boolean = false,
    /** 打字回答的：他那句就是回答，結果接在他那句話下面。 */
    val typedAnswer: Boolean = false,
    /** 這個回答是在提問卡上按出來的：才補一顆按鈕字的泡泡。 */
    val pressed: Boolean = false,
) {
    fun labelOf(answer: TodoAskAnswer): String = when (answer) {
        TodoAskAnswer.DONE -> doneLabel
        TodoAskAnswer.NOT_YET -> notYetLabel
        TodoAskAnswer.SKIP -> skipLabel
    }
}

@Composable
internal fun PenChip(label: String, onClick: (() -> Unit)? = null, modifier: Modifier = Modifier) {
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

/**
 * 對話框裡的提問卡（樣式沿用核准示意稿 `design/progress-ask-543/` 的提問卡）：
 * 未回答是霧灰泡泡加三顆鈕；回答後下方接使用者泡泡與白底結果卡（附「復原」）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatTodoAskCard(ask: TodoAskView, receipt: Boolean, canAct: Boolean, actions: T1Actions) {
    val answered = ask.answered
    Column(
        Modifier.fillMaxWidth().testTag(if (receipt) "todo-ask-receipt:${ask.todoId}" else "todo-ask:${ask.todoId}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        if (!receipt) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Box(
                Modifier.padding(top = 4.dp).size(28.dp).clip(CircleShape)
                    .background(MissyColors.canvas, CircleShape)
                    .border(1.dp, MissyColors.borderStrong, CircleShape),
                contentAlignment = Alignment.Center,
            ) { MissyMark(25.dp, MissyMood.Idle) }
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(MissyRadii.card))
                    .background(MissyColors.sunken).padding(MissySpacing.x16),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                val where = listOf(ask.brandName, ask.dealName).filter { it.isNotBlank() }.joinToString("・")
                if (where.isNotBlank()) Text(noOrphan(where), style = MissyType.meta, color = MissyColors.textSecondary)
                Text(
                    noOrphan(ask.text),
                    style = MissyType.titleRow.copy(fontWeight = FontWeight.Bold),
                    color = MissyColors.textPrimary,
                )
                if (ask.reason.isNotBlank()) Text(noOrphan(ask.reason), style = MissyType.meta, color = MissyColors.textSecondary)
                // 到期與來源同一排讓卡片矮一點；放不下（放大字級）就換行。
                if (ask.dueLabel.isNotBlank() || ask.sourceChip.isNotBlank()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (ask.dueLabel.isNotBlank()) Text(ask.dueLabel, style = MissyType.meta, color = MissyColors.textPrimary)
                        if (ask.sourceChip.isNotBlank()) {
                            PenChip(
                                label = ask.sourceChip,
                                onClick = { actions.openTodoAskSource(ask.todoId) },
                                modifier = Modifier.testTag("todo-ask-source:${ask.todoId}")
                                    .semantics { contentDescription = "查看來源：${ask.sourceChip}" },
                            )
                        }
                    }
                }
                if (answered == null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    ) {
                        TodoAskAnswer.entries.forEach { answer ->
                            SmallPillButton(
                                text = ask.labelOf(answer),
                                onClick = { actions.answerTodoAsk(ask.todoId, answer) },
                                enabled = canAct && ask.canAct,
                                modifier = Modifier.testTag("todo-ask-${answer.name.lowercase()}:${ask.todoId}"),
                            )
                        }
                    }
                }
            }
        }

        }

        if (answered != null && ask.pressed) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box(
                    Modifier.clip(RoundedCornerShape(20.dp, 20.dp, 8.dp, 20.dp))
                        .background(MissyColors.textPrimary)
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                ) {
                    Text(noOrphan(ask.labelOf(answered)), style = MissyType.body, color = MissyColors.textInverse)
                }
            }
        }

        if (receipt || !ask.typedAnswer && (answered != null || ask.resultText.isNotBlank())) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                Spacer(Modifier.size(28.dp))
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(MissyRadii.card))
                        .background(MissyColors.raised)
                        .border(1.dp, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
                        .padding(MissySpacing.x16).testTag("todo-ask-result:${ask.todoId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    // 打字回答的結果卡離提問卡有一段：講清楚是哪一件。
                    if (receipt) Text(noOrphan(ask.text), style = MissyType.meta, color = MissyColors.textSecondary)
                    if (ask.resultText.isNotBlank()) {
                        Text(noOrphan(ask.resultText), style = MissyType.body, color = MissyColors.textPrimary)
                    }
                    if (ask.needsWonConfirm) {
                        PrimaryPillButton(
                            text = "標成成交",
                            onClick = { actions.confirmDealWonFromAsk(ask.dealId) },
                            enabled = canAct,
                            modifier = Modifier.testTag("todo-ask-won:${ask.todoId}"),
                        )
                    }
                    if (answered != null) {
                        SmallPillButton(
                            text = "復原",
                            onClick = { actions.undoTodoAsk(ask.todoId) },
                            enabled = canAct && ask.canUndo,
                            modifier = Modifier.testTag("todo-ask-undo:${ask.todoId}"),
                        )
                    }
                }
            }
        }
    }
}

/** 來源面板：找得到的原句才用藍字加「」；找不到只給「看那場會議」。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TodoAskSourceSheet(ask: TodoAskView, onDismiss: () -> Unit, onOpenDraft: (String) -> Unit) {
    MissyBottomSheet(title = "問題依據", onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().testTag("todo-ask-source-sheet"),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            if (ask.sourceDateLabel.isNotBlank()) {
                Text(ask.sourceDateLabel, style = MissyType.meta, color = MissyColors.textSecondary)
            }
            if (ask.quoteSaid) {
                Text(noOrphan("「${ask.quote}」"), style = MissyType.body, color = MissyColors.pen)
            }
            if (ask.draftId.isNotBlank()) {
                SmallPillButton(
                    text = "看那場會議",
                    onClick = {
                        onDismiss()
                        onOpenDraft(ask.draftId)
                    },
                    modifier = Modifier.testTag("todo-ask-open-draft"),
                )
            }
        }
    }
}
