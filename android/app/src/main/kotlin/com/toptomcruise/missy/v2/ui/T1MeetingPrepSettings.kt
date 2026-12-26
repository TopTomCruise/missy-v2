package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton

/**
 * 票 #435：沿用 V0 `PreMeetingBriefSettingsScreen`（`CalendarSetupScreens.kt:215`）。
 * 固定提前時間選項（0／10／15／30／60 分鐘，預設 30），既有非常規值保留可見。
 */
@Composable
internal fun PreMeetingBriefSettingsScreen(
    savedLeadMinutes: Int,
    recording: Boolean,
    onSave: (Int) -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    var selected by rememberSaveable(savedLeadMinutes) { mutableIntStateOf(savedLeadMinutes) }
    var savedNotice by rememberSaveable { mutableStateOf(false) }
    val dirty = selected != savedLeadMinutes
    val options = remember(savedLeadMinutes) {
        if (savedLeadMinutes in MeetingPrepNotice.LEAD_OPTIONS) {
            MeetingPrepNotice.LEAD_OPTIONS
        } else {
            MeetingPrepNotice.LEAD_OPTIONS + savedLeadMinutes
        }
    }

    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "會前簡報",
                recording = recording,
                onBack = onBack,
                sub = true,
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                Meta("只在這場會議有答應過還沒做的事時才提醒；都準備好了就不吵。")
                Spacer(Modifier.height(MissySpacing.x4))
                for (minutes in options) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .selectable(
                                selected = selected == minutes,
                                role = Role.RadioButton,
                                onClick = {
                                    selected = minutes
                                    savedNotice = false
                                },
                            )
                            .testTag("prep-lead-option:$minutes"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        RadioButton(selected = selected == minutes, onClick = null)
                        T1Text(MeetingPrepNotice.leadLabel(minutes), MissyType.body)
                    }
                }
                if (savedNotice) {
                    Meta("會議設定已儲存", Modifier.testTag("prep-lead-saved"))
                }
                Spacer(Modifier.height(MissySpacing.x16))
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
                        if (dirty) "儲存" else "完成",
                        onClick = {
                            if (dirty) {
                                onSave(selected)
                                savedNotice = true
                            } else {
                                onBack()
                            }
                        },
                        fill = true,
                        modifier = Modifier.fillMaxWidth().testTag("prep-lead-primary"),
                    )
                }
            }
        }
    }
}
