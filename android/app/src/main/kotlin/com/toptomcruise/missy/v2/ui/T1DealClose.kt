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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowRight
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.DraftAutoActionKind
import com.toptomcruise.missy.v2.DraftAutoState
import com.toptomcruise.missy.v2.ExpectedClose
import com.toptomcruise.missy.v2.ExpectedCloseBasis
import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyFoldContainer
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.noOrphan
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

/*
 * 票 #412：預期成交日的列、建議區與面板，搬自 V0 `ui/BrandExpectedClose.kt`。
 * V0 的依據原文頁（人工紀錄、Gmail）V2 沒有對應來源；依據句子直接寫在日期下面，會後草稿的點開就是那一場。
 */

private fun closeLabel(date: String): String = if (date.isEmpty()) "未填" else T1Format.date(LocalDate.parse(date))

/** 「Missy 估」「Missy 建議」：Missy 自己的判斷放灰底；日期旁沒有標＝你定的。 */
@Composable
private fun CloseTag(text: String) = Chip(text, MissyColors.sunken, MissyColors.textSecondary)

/** 和 V0 `closeDateGap` 同一句：建議比目前早或晚幾天。 */
private fun closeDateGap(current: LocalDate, suggested: LocalDate): String {
    val days = ChronoUnit.DAYS.between(current, suggested)
    return if (days > 0) "晚 ${numberWithUnit(days, "天")}" else "早 ${numberWithUnit(-days, "天")}"
}

/**
 * 依據那句話和它從哪來；Missy 沒有證實是客戶說的，不用藍色。會後草稿的可以點開那一場；
 * 原文過了 30 天或那通標成私人時只剩日期與來源。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloseBasis(
    basis: ExpectedCloseBasis,
    onOpen: (String) -> Unit,
    onUndo: (() -> Unit)? = null,
    undoEnabled: Boolean = true,
) {
    val draftId = basis.draftId
    val gone = basis.quote.isBlank()
    if (gone && draftId.isEmpty() && onUndo == null) return
    val open = if (gone || draftId.isEmpty()) {
        Modifier
    } else {
        Modifier
            .heightIn(min = MissySizes.minTouch)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = "看原文") { onOpen(draftId) }
    }
    Column(Modifier.fillMaxWidth().padding(bottom = MissySpacing.x8)) {
        FlowRow(
            Modifier.fillMaxWidth().then(open).semantics(mergeDescendants = true) {}.testTag("close-basis"),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (gone) {
                T1Text("原文已刪", MissyType.meta)
                Meta(noOrphan(metaLine(listOf("逐字稿", T1Format.date(basis.occurredAt.seconds * 1000)))))
            } else {
                T1Text(noOrphan("「${basis.quote}」"), MissyType.meta)
                Meta(T1Format.date(basis.occurredAt.seconds * 1000))
                CloseTag(if (draftId.isEmpty()) "更新狀況" else "會後草稿")
            }
        }
        if (onUndo != null) {
            SmallPillButton(
                "復原",
                onClick = onUndo,
                modifier = Modifier.testTag("close-auto-undo"),
                enabled = undoEnabled,
            )
        }
    }
}

/** 你定過日期、Missy 又估另一天：放在下面，原來的日期不動（V0 `CloseSuggestionBody`）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloseSuggestion(close: ExpectedClose, online: Boolean, busy: Boolean, actions: T1Actions) {
    val suggestion = close.suggestion
    val day = LocalDate.parse(suggestion.date)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = MissySpacing.x8)
            .background(MissyColors.raised, RoundedCornerShape(16.dp))
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
            .testTag("close-suggestion"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
    ) {
        FlowRow(
            Modifier.semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            T1Text(T1Format.date(day), MissyType.titleRow)
            CloseTag("Missy 建議")
            if (close.date.isNotEmpty()) Meta(closeDateGap(LocalDate.parse(close.date), day))
        }
        CloseBasis(suggestion.basis, actions::openExpectedCloseSource)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            SmallPillButton(
                "改用 ${T1Format.monthDay(day)}",
                onClick = { actions.decideExpectedClose(true) },
                modifier = Modifier.testTag("close-suggestion-adopt"),
                enabled = online && !busy,
            )
            SmallPillButton(
                "略過",
                onClick = { actions.decideExpectedClose(false) },
                modifier = Modifier.testTag("close-suggestion-dismiss"),
                enabled = online && !busy,
            )
        }
        if (!online) Meta("沒有網路，連上後再試")
    }
}

/** 階段進度條下面那一列。成交或未成交而且沒填過就不出現。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExpectedCloseRow(deal: DealSummaryView, online: Boolean, busy: Boolean, actions: T1Actions) {
    val close = deal.expectedClose ?: return
    if (close.date.isEmpty() && (deal.stage == DealPhase.WON || deal.stage == DealPhase.LOST)) return
    val auto = latestAutoAction(deal.autoActions, DraftAutoActionKind.DRAFT_AUTO_ACTION_KIND_EXPECTED_CLOSE)
    val undoable = auto?.takeIf {
        it.state == DraftAutoState.DRAFT_AUTO_STATE_APPLIED && it.draftId == close.basis.draftId
    }
    val hasBasis = close.date.isNotEmpty() &&
        (!close.basis.quote.isBlank() || close.basis.draftId.isNotEmpty() || undoable != null)
    var basisExpanded by rememberSaveable(deal.dealId, close.date, close.basis.draftId) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "改預期成交日", onClick = actions::openExpectedClose)
                .testTag("expected-close"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text("預期成交日", MissyType.meta, MissyColors.textSecondary)
                T1Text(
                    closeLabel(close.date),
                    MissyType.titleRow,
                    if (close.date.isEmpty()) MissyColors.textSecondary else MissyColors.textPrimary,
                )
                if (close.origin == ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY) CloseTag("Missy 估")
                if (hasBasis) {
                    SmallPillButton(
                        if (undoable != null) "Missy 記的" else "依據",
                        onClick = { basisExpanded = !basisExpanded },
                        modifier = Modifier.testTag("close-basis-toggle"),
                    )
                }
            }
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
        if (hasBasis) {
            MissyFoldContainer(expanded = basisExpanded) {
                CloseBasis(
                    close.basis,
                    actions::openExpectedCloseSource,
                    onUndo = undoable?.let { action -> { actions.undoDraftExpectedClose(action.draftId) } },
                    undoEnabled = online && !busy,
                )
            }
        }
        if (close.hasSuggestion()) CloseSuggestion(close, online, busy, actions)
    }
}

/** V0 `ExpectedCloseSheet`：選日期、儲存或清除。要連網。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpectedCloseSheet(panel: ExpectedClosePanelView, actions: T1Actions) {
    var picked by rememberSaveable(panel.token) { mutableStateOf<String?>(null) }
    var picking by rememberSaveable(panel.token) { mutableStateOf(false) }
    val date = picked ?: panel.current
    // 還停在 Missy 估的那一天：主鈕是「就用這天」。
    val onEstimate = panel.missy && date.isNotEmpty() && date == panel.current
    MissyBottomSheet(title = "預期成交日", onDismissRequest = actions::dismissExpectedClose) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(role = Role.Button, enabled = !panel.busy) { picking = true }
                    .testTag("close-date"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FlowRow(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    T1Text(
                        if (date.isEmpty()) "選日期" else closeLabel(date),
                        MissyType.titleRow,
                        if (date.isEmpty()) MissyColors.textSecondary else MissyColors.textPrimary,
                    )
                    if (onEstimate) CloseTag("Missy 估")
                }
                Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
            }
            if (date == panel.current && date.isNotEmpty() && (panel.basis.quote.isNotBlank() || panel.basis.draftId.isNotEmpty())) {
                T1Text("依據", MissyType.label, MissyColors.textSecondary)
                CloseBasis(panel.basis, actions::openExpectedCloseSource)
            }
            if (panel.conflict) {
                Body("剛在別處改過，現在是 ${closeLabel(panel.current)}。", modifier = Modifier.testTag("close-conflict"))
            }
            panel.error?.let { Body(it, modifier = Modifier.testTag("close-error")) }
            if (!panel.online) Meta("沒有網路，連上後再試", modifier = Modifier.testTag("close-offline"))
            Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                if (panel.current.isNotEmpty()) {
                    SecondaryPillButton(
                        "清除",
                        onClick = { actions.saveExpectedClose("") },
                        modifier = Modifier.weight(1f).testTag("close-clear"),
                        enabled = panel.online && !panel.busy,
                        fill = true,
                    )
                }
                PrimaryPillButton(
                    when {
                        panel.busy -> "儲存中…"
                        onEstimate -> "就用這天"
                        else -> "儲存"
                    },
                    onClick = { actions.saveExpectedClose(date) },
                    modifier = Modifier.weight(1f).testTag(if (onEstimate) "close-adopt" else "close-save"),
                    enabled = panel.online && !panel.busy && (onEstimate || date != panel.current),
                    fill = true,
                )
            }
            Spacer(Modifier.height(4.dp))
        }
    }
    if (picking) {
        val initial = date.takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
        val state = rememberDatePickerState(
            initialSelectedDateMillis = initial?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli(),
            initialDisplayedMonthMillis = (initial ?: panel.today).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                SmallPillButton("確定", filled = true, onClick = {
                    state.selectedDateMillis?.let { picked = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString() }
                    picking = false
                })
            },
            dismissButton = { SmallPillButton("取消", onClick = { picking = false }) },
        ) { DatePicker(state = state) }
    }
}
