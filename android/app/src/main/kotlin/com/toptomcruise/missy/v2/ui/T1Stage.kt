package com.toptomcruise.missy.v2.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DraftAutoAction
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.stageBarHeightDp
import com.toptomcruise.missy.v2.designsystem.LocalMissyReducedMotion
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyMotion
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.TimeSpineRow
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.missyMillis
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.delay

/*
 * 票 #395：階段進度條、階段紀錄、品牌清單的階段長條與進度點，整段搬自 V0
 * `ui/BrandDetailV6.kt`、`ui/BrandV6.kt`、`ui/BrandScreens.kt`。
 */

/** 念出來與寫在句子裡的階段名。 */
internal fun DealPhase.label(): String = when (this) {
    DealPhase.PROSPECT -> "潛在"
    DealPhase.PROPOSAL -> "提案\u2060／報價"
    DealPhase.NEGOTIATION -> "議價"
    DealPhase.WON -> "成交"
    DealPhase.LOST -> "未成交"
}

/** V0 `formatStageLabel`：「提案／報價」只能在「／」後換行，其他詞不拆字。 */
internal fun formatStageLabel(stage: DealPhase): String = when (stage) {
    DealPhase.PROSPECT -> "潛\u2060在"
    DealPhase.PROPOSAL -> "提\u2060案\u2060／報\u2060價"
    DealPhase.NEGOTIATION -> "議\u2060價"
    DealPhase.WON -> "成\u2060交"
    DealPhase.LOST -> "未\u2060成\u2060交"
}

/** 階段名只准在「／」後換行。截字或拆詞就記進版面探針，版面測試直接轉紅。 */
@Composable
private fun StageName(stage: DealPhase, bold: Boolean, color: Color, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Center) {
    val probe = LocalTextOverflowProbe.current
    val text = formatStageLabel(stage)
    Text(
        text,
        style = MissyType.micro.copy(fontWeight = if (bold) FontWeight.Bold else MissyType.micro.fontWeight),
        color = color,
        textAlign = align,
        modifier = modifier,
        onTextLayout = { layout ->
            val splits = (0 until layout.lineCount - 1).any { text[layout.getLineEnd(it) - 1] != '／' }
            if (probe != null && (splits || layout.hasVisualOverflow)) probe.add(stage.label())
        },
    )
}

/** 進度梯的四階；未成交一階都不點亮。 */
private val LADDER = listOf(DealPhase.PROSPECT, DealPhase.PROPOSAL, DealPhase.NEGOTIATION, DealPhase.WON)

/** V0 `stageLadderIndex`。 */
internal fun stageLadderIndex(stage: DealPhase): Int = LADDER.indexOf(stage)

/** V0 `MissyMotion.STAGE_DOT_STAGGER_MS`。 */
private const val STAGE_DOT_STAGGER_MS = 200L

/**
 * V0 `BrandStageLadder`：走過與目前的點填墨色、目前那一階的名字加粗；未成交多一行。
 * 升階時一點一點亮（每點 200ms）；移除動畫時直接到位。
 */
@Composable
internal fun BrandStageLadder(stage: DealPhase, onClick: () -> Unit) {
    val motion = !LocalMissyReducedMotion.current
    val target = stageLadderIndex(stage)
    var lit by remember { mutableIntStateOf(target) }
    LaunchedEffect(target) {
        if (!motion || target <= lit) {
            lit = target
        } else {
            while (lit < target) {
                delay(STAGE_DOT_STAGGER_MS)
                lit += 1
            }
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                testTag = "stage-ladder"
                contentDescription = "階段：${stage.label()}"
                role = Role.Button
                onClick(label = "看階段紀錄") { onClick(); true }
            }
            .padding(vertical = 8.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            LADDER.forEachIndexed { index, step ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                        val cy = size.height / 2f
                        val cx = size.width / 2f
                        val r = 7.dp.toPx()
                        if (index > 0) {
                            drawLine(
                                if (index <= lit) MissyColors.textPrimary else MissyColors.borderStrong,
                                Offset(0f, cy), Offset(cx - r, cy), strokeWidth = 2.dp.toPx(),
                            )
                        }
                        if (index < LADDER.lastIndex) {
                            drawLine(
                                if (index + 1 <= lit) MissyColors.textPrimary else MissyColors.borderStrong,
                                Offset(cx + r, cy), Offset(size.width, cy), strokeWidth = 2.dp.toPx(),
                            )
                        }
                        if (index <= lit) {
                            drawCircle(MissyColors.textPrimary, r, Offset(cx, cy))
                        } else {
                            drawCircle(MissyColors.canvas, r, Offset(cx, cy))
                            drawCircle(MissyColors.borderStrong, r - 1.dp.toPx(), Offset(cx, cy), style = Stroke(2.dp.toPx()))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    StageName(
                        step,
                        bold = step == stage,
                        color = if (step == stage) MissyColors.textPrimary else MissyColors.textSecondary,
                    )
                }
            }
        }
        if (stage == DealPhase.LOST) {
            Spacer(Modifier.height(8.dp))
            Text("未成交", style = MissyType.label, color = MissyColors.textPrimary)
        }
    }
}

/** V0 `BrandStageHistoryList`：新的在上。V2 沒有「第幾輪採購」，不分組。 */
@Composable
internal fun BrandStageHistoryList(history: List<DealStageChangeView>) {
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Column(Modifier.testTag("stage-history")) {
        history.forEachIndexed { index, change ->
            val date = Instant.ofEpochMilli(change.atMs).atZone(ZoneId.systemDefault()).toLocalDate()
            val from = change.from.label()
            val to = change.to.label()
            TimeSpineRow(
                label = if (largeText) T1Format.date(date) else "${date.monthValue}/${date.dayOfMonth}",
                first = index == 0,
                last = index == history.lastIndex,
                labelWidth = 72.dp,
            ) {
                Text(
                    "$from → $to",
                    style = MissyType.titleRow,
                    color = MissyColors.textPrimary,
                    modifier = Modifier.semantics { contentDescription = "從${from}改為$to" },
                )
            }
        }
    }
}

/** V0 `StageChoiceRow`。 */
@Composable
internal fun StageChoiceRow(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MissyType.body, color = MissyColors.textPrimary)
    }
}

/** V0 `BrandStageSheet`「階段紀錄」：上面階段切換（照核准示意稿 #543），中間以前記過的事，下面是紀錄。改階段要連網。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BrandStageSheet(
    panel: DealStagePanelView,
    history: List<DealStageChangeView>,
    actions: T1Actions,
    autoAction: DraftAutoAction? = null,
    progress: com.toptomcruise.missy.v2.data.state.DealProgressUi? = null,
    autoActions: List<DraftAutoAction> = emptyList(),
    busyProgress: Boolean = false,
) {
    var choice by rememberSaveable(panel.token) { mutableStateOf(panel.current) }
    MissyBottomSheet(title = "階段紀錄", onDismissRequest = actions::dismissDealStage) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            if (autoAction?.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED) {
                T1Text("Missy 記的", MissyType.label, MissyColors.textSecondary)
                AutoBasisDetail(
                    autoAction,
                    online = panel.online,
                    busy = panel.busy,
                    actions = actions,
                    testTag = "stage",
                    openDraft = { actions.openDraftById(it, DraftTab.Summary) },
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                DealPhase.entries.forEach { option ->
                    val selected = option == choice
                    Box(
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(if (selected) MissyColors.textPrimary else MissyColors.raised)
                            .selectable(selected = selected, role = Role.Tab, onClick = { choice = option })
                            .testTag("stage-choice:${option.name}")
                            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            option.label(),
                            style = MissyType.label,
                            color = if (selected) MissyColors.textInverse else MissyColors.textPrimary,
                        )
                    }
                }
            }
            StageRecordedItems(
                stage = choice,
                progress = progress,
                autoActions = autoActions,
                online = panel.online,
                busy = busyProgress,
                actions = actions,
            )
            Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                panel.conflict?.let {
                    Body("這個商機剛在別處改成「${it.label()}」。", modifier = Modifier.testTag("stage-conflict"))
                }
                panel.error?.let { Body(it, modifier = Modifier.testTag("stage-error")) }
                if (!panel.online) Meta("沒有網路，連上後再試", modifier = Modifier.testTag("stage-offline"))
                PrimaryPillButton(
                    if (panel.busy) "儲存中…" else "確認",
                    onClick = { actions.submitDealStage(choice) },
                    modifier = Modifier.fillMaxWidth().testTag("stage-submit"),
                    enabled = panel.online && !panel.busy && choice != panel.current,
                    fill = true,
                )
            }
            if (history.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    Text("階段歷史", style = MissyType.label, color = MissyColors.textSecondary)
                    BrandStageHistoryList(history)
                }
            }
        }
    }
}

/**
 * V0 `BrandStageBar`：一階一條，上面家數、下面階段名；點一條只看它，再點一次看全部。
 * 清單捲動後（[collapsed]）收成 4 高的線、字淡出，可點範圍留著。
 */
@Composable
internal fun BrandStageBar(
    counts: List<Pair<DealPhase, Int>>,
    selected: DealPhase?,
    collapsed: Boolean,
    onSelect: (DealPhase?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalMissyReducedMotion.current
    val max = counts.maxOfOrNull { it.second } ?: 0
    val labelAlpha by animateFloatAsState(
        targetValue = if (collapsed) 0f else 1f,
        animationSpec = tween(missyMillis(200, reduced)),
        label = "stageLabelAlpha",
    )
    Row(
        modifier = modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        counts.forEach { (stage, count) ->
            val isSelected = stage == selected
            val barHeight by animateDpAsState(
                targetValue = if (collapsed) 4.dp else stageBarHeightDp(count, max).dp,
                animationSpec = if (reduced) snap() else tween(MissyMotion.SHARED_MILLIS, easing = MissyMotion.Easing),
                label = "stageBarHeight",
            )
            val barColor by animateColorAsState(
                targetValue = if (isSelected) MissyColors.textPrimary else MissyColors.borderStrong,
                animationSpec = tween(missyMillis(200, reduced)),
                label = "stageBarColor",
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .selectable(
                        selected = isSelected,
                        role = Role.Tab,
                        onClick = { onSelect(if (isSelected) null else stage) },
                    )
                    .semantics { contentDescription = "${stage.label()} ${numberWithUnit(count, "家")}" }
                    .testTag("stage-bar:${stage.name}")
                    .alpha(if (selected != null && !isSelected) 0.55f else 1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom),
            ) {
                if (!collapsed || labelAlpha > 0f) {
                    Text(
                        text = count.toString(),
                        style = MissyType.label.copy(fontFeatureSettings = "tnum"),
                        color = MissyColors.textPrimary,
                        modifier = Modifier.alpha(labelAlpha),
                    )
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(barHeight)
                        .background(barColor, RoundedCornerShape(7.dp)),
                )
                if (!collapsed || labelAlpha > 0f) {
                    StageName(
                        stage,
                        bold = isSelected,
                        color = if (isSelected) MissyColors.textPrimary else MissyColors.textSecondary,
                        modifier = Modifier.alpha(labelAlpha),
                    )
                }
            }
        }
    }
}

/** V0 `BrandStageFilterChip`：「提案／報價 · 2 家 ✕」，整顆是 48 高的清除鈕。 */
@Composable
internal fun BrandStageFilterChip(stage: DealPhase, count: Int, onClear: () -> Unit) {
    Row(
        modifier = Modifier
            .padding(top = 8.dp)
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(MissyColors.textPrimary)
            .clickable(role = Role.Button, onClick = onClear)
            .semantics { contentDescription = "清除篩選：${stage.label()} ${numberWithUnit(count, "家")}" }
            .testTag("stage-filter-chip")
            .padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(metaLine(listOf(formatStageLabel(stage), numberWithUnit(count, "家"))), style = MissyType.label, color = MissyColors.textInverse)
        Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.textInverse, modifier = Modifier.size(20.dp))
    }
}

/** V0 `BrandStageDots`：列尾四個進度點（潛在 → 成交）加階段名；成交用完成綠。 */
@Composable
internal fun BrandStageDots(stage: DealPhase, modifier: Modifier = Modifier) {
    val filled = stageLadderIndex(stage) + 1
    val fill = if (stage == DealPhase.WON) MissyColors.done else MissyColors.textPrimary
    Column(modifier, horizontalAlignment = Alignment.End) {
        Canvas(Modifier.width(40.dp).height(7.dp)) {
            val r = 3.5.dp.toPx()
            val gap = 4.dp.toPx()
            repeat(LADDER.size) { i ->
                val cx = r + i * (2 * r + gap)
                drawCircle(if (i < filled) fill else MissyColors.borderStrong, r, Offset(cx, size.height / 2f))
            }
        }
        Spacer(Modifier.height(8.dp))
        StageName(stage, bold = false, color = MissyColors.textSecondary, align = TextAlign.End)
    }
}
