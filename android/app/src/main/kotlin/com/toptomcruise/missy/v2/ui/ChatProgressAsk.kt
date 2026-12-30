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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskStatus
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan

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
    /** 對不到逐字稿的依據文字（會議整理寫的），不當原話顯示。 */
    val sourceSummary: String = "",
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
    val askedAtMs: Long = 0L,
    /** 台北日期 YYYY-MM-DD；未答（含復原後）是空字串。 */
    val answeredDate: String = "",
)

/** 首頁「要你回答」那一段要畫的東西。 */
data class HomeProgressAsks(
    val cards: List<ProgressAskView> = emptyList(),
    val canAct: Boolean = false,
    val notice: String? = null,
)

private val STAGE_LABEL_BY_NUM = mapOf(
    1 to "潛在",
    2 to "提案\u2060／報價",
    3 to "議價",
    4 to "成交",
    5 to "未成交",
)

internal fun stageLabelOf(code: Int): String = STAGE_LABEL_BY_NUM[code].orEmpty()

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
 *
 * [onHome]：首頁「要你回答」用同一張卡；不畫使用者泡泡（示意稿早報），「標成成交」改小膠囊。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatProgressAskCard(
    ask: ProgressAskView,
    canAct: Boolean,
    actions: T1Actions,
    onHome: Boolean = false,
) {
    val tag = if (onHome) "home-progress-ask" else "progress-ask"
    val isAsked = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED
    val isDone = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED
    val isTodo = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_TODO_CREATED
    val isSkip = ask.status == ProgressAskStatus.PROGRESS_ASK_STATUS_SUPPRESSED

    Column(
        Modifier.fillMaxWidth().testTag("$tag:${ask.questionId}"),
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
                    Text(if (onHome && isAsked) "Missy 想問你" else "Missy 問你", style = MissyType.label, color = MissyColors.textSecondary)
                    if (!isAsked && ask.answerText.isNotBlank()) {
                        Text(
                            "已回答・${ask.answerText}",
                            style = MissyType.label,
                            color = MissyColors.textPrimary,
                            modifier = Modifier.testTag("$tag-answered:${ask.questionId}"),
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
                            .testTag("$tag-source:${ask.questionId}")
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
                                modifier = Modifier.testTag("$tag-opt:${ask.questionId}:${option.intent.name}"),
                            )
                        }
                    }
                }
            }
        }

        if (!onHome && !isAsked && ask.answerText.isNotBlank()) {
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
                        .testTag("$tag-result:${ask.questionId}"),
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
                                    modifier = Modifier.testTag("$tag-won-gate:${ask.questionId}"),
                                )
                                val confirm = { actions.confirmDealWonFromAsk(ask.dealId) }
                                val confirmTag = Modifier.testTag("$tag-won-confirm:${ask.questionId}")
                                // 首頁已經有自己的實心主鈕，一個畫面不放兩顆。
                                if (onHome) SmallPillButton(text = "標成成交", onClick = confirm, enabled = canAct, modifier = confirmTag)
                                else PrimaryPillButton(text = "標成成交", onClick = confirm, enabled = canAct, modifier = confirmTag)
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
                            modifier = Modifier.testTag("$tag-undo:${ask.questionId}"),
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
                        .testTag("$tag-undone:${ask.questionId}"),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    Text("已復原", style = MissyType.label, color = MissyColors.textSecondary)
                    Text(noOrphan(ask.resultSummary), style = MissyType.body, color = MissyColors.textPrimary)
                }
            }
        }
    }
}

/** 點依據開「問題依據」面板；對話框與首頁共用。 */
@Composable
internal fun ProgressAskSourceHost(
    asks: List<ProgressAskView>,
    actions: T1Actions,
    onOpenDraft: (String) -> Unit,
    content: @Composable (T1Actions) -> Unit,
) {
    var openId by rememberSaveable { mutableStateOf<String?>(null) }
    val wrapped = remember(actions) {
        object : T1Actions by actions {
            override fun openProgressAskSource(questionId: String) {
                openId = questionId
                actions.openProgressAskSource(questionId)
            }
        }
    }
    content(wrapped)
    asks.firstOrNull { it.questionId == openId }?.let { ask ->
        ProgressAskSourceSheet(ask = ask, onDismiss = { openId = null }, onOpenDraft = onOpenDraft)
    }
}

/** 首頁「要你回答」（示意稿早報那一段）；沒有可顯示的題目整段不出現。 */
@Composable
internal fun HomeProgressAskSection(asks: HomeProgressAsks, actions: T1Actions) {
    if (asks.cards.isEmpty()) return
    ProgressAskSourceHost(asks.cards, actions, onOpenDraft = { actions.openDraftById(it, DraftTab.Summary) }) { wrapped ->
        HomeSection(title = "要你回答")
        asks.cards.forEach { ask ->
            key("home-ask:${ask.questionId}") { ChatProgressAskCard(ask, asks.canAct, wrapped, onHome = true) }
        }
        asks.notice?.let {
            Text(it, style = MissyType.meta, color = MissyColors.textSecondary, modifier = Modifier.testTag("home-progress-ask-notice"))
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
            } else if (ask.sourceSummary.isNotBlank()) {
                Text("會議整理", style = MissyType.label, color = MissyColors.textSecondary)
                Text(noOrphan(ask.sourceSummary), style = MissyType.body, color = MissyColors.textPrimary)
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
