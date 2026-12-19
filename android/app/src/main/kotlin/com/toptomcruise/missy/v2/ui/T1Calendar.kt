package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/**
 * 票 #185「讀取的行事曆」：未允許（C11）／已允許勾選（C12）／讀取失敗保留上次（C13）。
 * 沿用既有 TopBar、狀態卡、膠囊主鈕、chip 與勾選列；每列 ≥64dp、整列可點，沒有新手勢。
 */
@Composable
internal fun CalendarSettingsScreen(ui: T1Ui, actions: T1Actions) {
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "讀取的行事曆",
                recording = ui.home.recording != null,
                onBack = actions::closeCalendarSettings,
                sub = true,
            )
            when (ui.calendarPage) {
                CalendarPage.NOT_ALLOWED -> CalendarNotAllowed(actions)
                CalendarPage.SELECTION -> CalendarSelection(ui.calendar, actions)
                CalendarPage.READ_FAILED -> CalendarReadFailed(ui.calendar, actions)
                CalendarPage.NONE -> Unit
            }
        }
    }
}

@Composable
private fun CalendarNotAllowed(actions: T1Actions) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
    ) {
        StatusCard {
            T1Text(
                "未允許",
                MissyType.titleEntity,
                modifier = Modifier.testTag("calendar-not-allowed"),
            )
            Body("Missy 只能讀這支手機上已同步的行事曆，只讀不寫，也不連到 Google 行事曆。")
            PrimaryPillButton(
                "允許讀取",
                onClick = actions::askCalendarPermission,
                fill = true,
                modifier = Modifier.fillMaxWidth().testTag("calendar-allow"),
            )
        }
    }
}

@Composable
private fun CalendarSelection(calendar: CalendarView, actions: T1Actions) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x4),
        ) {
            Meta("只讀這支手機上已同步的行事曆，不會寫回。")
            CalendarListHeader(
                title = "手機上的行事曆",
                selectedCount = calendar.selectedCount,
                modifier = Modifier.padding(top = MissySpacing.x12, bottom = MissySpacing.x8),
            )
            when {
                calendar.calendars.isNotEmpty() -> CalendarRowsCard(calendar.calendars, actions)
                !calendar.catalogLoaded -> Meta("正在讀取手機上的行事曆…", Modifier.padding(top = MissySpacing.x16))
                else -> Meta("這支手機上沒有可讀的行事曆。", Modifier.padding(top = MissySpacing.x16))
            }
            Spacer(Modifier.height(MissySpacing.x24))
        }
        Column(Modifier.fillMaxWidth().background(MissyColors.canvas)) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(top = MissySpacing.x12, bottom = MissySpacing.x20),
            ) {
                PrimaryPillButton(
                    "完成",
                    onClick = actions::finishCalendarSelection,
                    fill = true,
                    modifier = Modifier.fillMaxWidth().testTag("calendar-done"),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalendarReadFailed(calendar: CalendarView, actions: T1Actions) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
    ) {
        StatusCard {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
            ) {
                Chip("讀取失敗", MissyColors.highlighterTint, MissyColors.highlighterText)
                calendar.lastSuccessLabel?.let { Meta("上次成功 $it") }
            }
            T1Text(
                "這次沒有讀成功",
                MissyType.titleEntity,
                modifier = Modifier.testTag("calendar-failed"),
            )
            Body(
                if (calendar.calendars.isNotEmpty()) {
                    "手機的行事曆暫時沒有回應。下面是上次成功讀到的行事曆，沒有清除。"
                } else {
                    "手機的行事曆暫時沒有回應，這次沒有讀到。"
                },
            )
            PrimaryPillButton(
                "重新整理",
                onClick = actions::retryCalendar,
                fill = true,
                modifier = Modifier.fillMaxWidth().testTag("calendar-retry"),
            )
        }
        if (calendar.calendars.isNotEmpty()) {
            CalendarListHeader(
                title = "上次讀到的行事曆",
                selectedCount = calendar.selectedCount,
                modifier = Modifier.padding(top = MissySpacing.x16, bottom = MissySpacing.x8),
            )
            CalendarRowsCard(calendar.calendars, actions)
        }
        Spacer(Modifier.height(MissySpacing.x32))
    }
}

@Composable
private fun StatusCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .background(MissyColors.raised, shape)
            .padding(MissySpacing.x16),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        content = content,
    )
}

@Composable
private fun CalendarListHeader(title: String, selectedCount: Int, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text(title, MissyType.label, MissyColors.textPrimary, Modifier.weight(1f))
        T1Text("已選 ${numberWithUnit(selectedCount, "個")}", MissyType.label, MissyColors.textPrimary)
    }
}

@Composable
private fun CalendarRowsCard(calendars: List<CalendarRowView>, actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .background(MissyColors.raised, shape),
    ) {
        calendars.forEachIndexed { index, calendar ->
            if (index > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MissySpacing.x16)
                        .height(1.dp)
                        .background(MissyColors.borderSubtle),
                )
            }
            CalendarRow(calendar, actions)
        }
    }
}

@Composable
private fun CalendarRow(calendar: CalendarRowView, actions: T1Actions) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(
                value = calendar.selected,
                role = Role.Checkbox,
                onValueChange = { selected -> actions.setCalendarSelected(calendar.id, selected) },
            )
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12)
            .testTag("calendar-row:${calendar.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        CalendarCheckbox(calendar.selected)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T1Text(calendar.displayName, MissyType.titleRow)
            T1Text(calendar.accountName, MissyType.meta, MissyColors.textSecondary)
        }
    }
}

@Composable
private fun CalendarCheckbox(checked: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(shape)
            .background(if (checked) MissyColors.textPrimary else MissyColors.raised)
            .border(
                MissyBorders.emphasis,
                if (checked) MissyColors.textPrimary else MissyColors.borderUi,
                shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) {
            Icon(
                Icons.Rounded.Check,
                contentDescription = null,
                tint = MissyColors.textInverse,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
