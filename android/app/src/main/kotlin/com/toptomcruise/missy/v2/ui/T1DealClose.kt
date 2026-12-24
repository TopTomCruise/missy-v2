package com.toptomcruise.missy.v2.ui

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
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.noOrphan
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/*
 * 票 #412：預期成交日的列與面板，搬自 V0 `ui/BrandExpectedClose.kt`。
 * V0 的依據原文頁（人工紀錄、Gmail、逐字稿）V2 這一版沒有對應來源，依據句子直接寫在列下面。
 */

private fun closeLabel(date: String): String = if (date.isEmpty()) "未填" else T1Format.date(LocalDate.parse(date))

/** 依據那句話和它從哪來；Missy 沒有證實是客戶說的，不用藍色。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CloseBasis(quote: String) {
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = MissySpacing.x8).semantics(mergeDescendants = true) {}.testTag("close-basis"),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(noOrphan("「$quote」"), MissyType.meta)
        Chip("更新狀況", MissyColors.sunken, MissyColors.textSecondary)
    }
}

/** 階段進度條下面那一列。成交或未成交而且沒填過就不出現。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExpectedCloseRow(deal: DealSummaryView, onClick: () -> Unit) {
    val close = deal.expectedClose ?: return
    if (close.date.isEmpty() && (deal.stage == DealPhase.WON || deal.stage == DealPhase.LOST)) return
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "改預期成交日", onClick = onClick)
                .testTag("expected-close"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text("預期成交日", MissyType.meta, MissyColors.textSecondary)
                T1Text(
                    closeLabel(close.date),
                    MissyType.titleRow,
                    if (close.date.isEmpty()) MissyColors.textSecondary else MissyColors.textPrimary,
                )
            }
            Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
        if (close.date.isNotEmpty() && close.basis.quote.isNotBlank()) CloseBasis(close.basis.quote)
    }
}

/** V0 `ExpectedCloseSheet`：選日期、儲存或清除。要連網。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ExpectedCloseSheet(panel: ExpectedClosePanelView, actions: T1Actions) {
    var picked by rememberSaveable(panel.token) { mutableStateOf<String?>(null) }
    var picking by rememberSaveable(panel.token) { mutableStateOf(false) }
    val date = picked ?: panel.current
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
                T1Text(
                    if (date.isEmpty()) "選日期" else closeLabel(date),
                    MissyType.titleRow,
                    if (date.isEmpty()) MissyColors.textSecondary else MissyColors.textPrimary,
                    Modifier.weight(1f),
                )
                Icon(Icons.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
            }
            if (date == panel.current && date.isNotEmpty() && panel.quote.isNotBlank()) {
                T1Text("依據", MissyType.label, MissyColors.textSecondary)
                CloseBasis(panel.quote)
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
                    if (panel.busy) "儲存中…" else "儲存",
                    onClick = { actions.saveExpectedClose(date) },
                    modifier = Modifier.weight(1f).testTag("close-save"),
                    enabled = panel.online && !panel.busy && date != panel.current,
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
