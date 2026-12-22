package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material3.Icon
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
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.state.SkippedAudio
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/** 通話草稿頁首：對象已存成聯絡人。 */
@Composable
internal fun SavedContactChip() {
    Chip("已存成聯絡人", MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.Check)
}

/** 首頁最下面那一列；沒有略過中的通話時呼叫端整列不畫。 */
@Composable
internal fun SkipEntryRow(count: Int, onClick: () -> Unit) {
    val label = "略過 ${numberWithUnit(count, "通")}私人通話"
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("skipped-entry")
            .padding(horizontal = MissySpacing.x4, vertical = MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Icon(Icons.Rounded.Lock, contentDescription = null, tint = MissyColors.iconMuted, modifier = Modifier.size(20.dp))
        T1Text(label, MissyType.body, MissyColors.textSecondary, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
    }
}

@Composable
fun SkippedCallsScreen(ui: T1Ui, actions: T1Actions) {
    val view = ui.skipped
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "略過的私人通話",
                recording = ui.home.recording != null,
                onBack = actions::closeSkippedCalls,
                sub = true,
                armed = ui.armed.enabled,
                onArmed = actions::openArmedPage,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                if (view.calls.isEmpty()) SkipEmptyCard("目前沒有略過的私人通話")
                view.calls.forEach { call -> SkippedCallCard(call, view.online, actions) }
                Row(
                    Modifier.fillMaxWidth().padding(top = MissySpacing.x16),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T1Text("以後都略過", MissyType.titleSection, modifier = Modifier.weight(1f))
                    T1Text(numberWithUnit(view.rules.size, "人"), MissyType.label, MissyColors.textSecondary)
                }
                if (view.rules.isEmpty()) SkipEmptyCard("目前沒有以後都略過的人") else SkipRulesCard(view.rules, actions)
            }
        }
    }
}

/** 「以後都略過」的對象清單；略過清單頁與通話自動錄音頁共用。 */
@Composable
internal fun SkipRulesCard(rules: List<SkipRuleView>, actions: T1Actions) {
    Column(
        skipCardModifier()
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4)
            .testTag("skip-rules"),
    ) {
        rules.forEach { rule -> SkipRuleRow(rule, actions) }
    }
}

private fun skipCardModifier(): Modifier {
    val shape = RoundedCornerShape(MissyRadii.card)
    return Modifier
        .fillMaxWidth()
        .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
        .background(MissyColors.raised, shape)
}

@Composable
private fun SkipEmptyCard(text: String) {
    Box(skipCardModifier().padding(MissySpacing.x16)) { T1Text(text, MissyType.body) }
}

@Composable
private fun SourceCircle() {
    Box(Modifier.size(36.dp).background(MissyColors.sunken, CircleShape), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Phone, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkippedCallCard(call: SkippedCallView, online: Boolean, actions: T1Actions) {
    val waiting = call.rescuing && !online
    val busy = call.rescuing && online
    Column(
        skipCardModifier().padding(MissySpacing.x16).testTag("skipped-card:${call.recordingId}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            SourceCircle()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                Chip(call.sourceLabel, MissyColors.sunken, MissyColors.textPrimary)
                T1Text(call.name, MissyType.titleCard)
                Meta(call.timeLabel)
            }
        }
        // 窄寬與大字時按鈕自己換行，不擠壓保留期限那一句。
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            Meta(
                call.retentionLabel,
                Modifier.align(Alignment.CenterVertically),
                color = if (call.audio == SkippedAudio.TODAY) MissyColors.textPrimary else MissyColors.textSecondary,
            )
            if (call.audio == SkippedAudio.EXPIRED) {
                Chip("只剩紀錄", MissyColors.sunken, MissyColors.textPrimary)
            } else {
                SecondaryPillButton(
                    if (busy) "正在救回…" else "這是業務通話",
                    enabled = !busy,
                    onClick = { actions.rescueSkippedCall(call.recordingId) },
                )
            }
        }
        if (waiting) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.chip))
                    .padding(MissySpacing.x12),
            ) {
                T1Text("沒有網路，先留著；連上網就會開始處理", MissyType.meta)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkipRuleRow(rule: SkipRuleView, actions: T1Actions) {
    FlowRow(
        Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight).padding(vertical = MissySpacing.x8),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(
            Modifier.align(Alignment.CenterVertically),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SourceCircle()
            Column {
                T1Text(rule.name, MissyType.titleRow)
                Meta(rule.sourceLabel)
            }
        }
        SecondaryPillButton(
            "取消略過",
            onClick = { actions.removeSkipRule(rule.ruleId) },
            modifier = Modifier.semantics { contentDescription = "取消以後都略過 ${rule.name}" },
        )
    }
}

/** 標成私人前的提示；首頁與草稿頁的更多動作共用。 */
@Composable
fun PrivateCallSheet(prompt: PrivatePromptView, actions: T1Actions) {
    val allowed = !prompt.savedContact && prompt.canBeRule
    var always by remember(prompt) { mutableStateOf(prompt.alwaysSkip && allowed) }
    MissyBottomSheet(
        title = "這是私人通話？",
        onDismissRequest = actions::dismissCallPrivate,
        actions = {
            SecondaryPillButton("先不要", onClick = actions::dismissCallPrivate)
            PrimaryPillButton("標成私人", onClick = { actions.markCallPrivate(prompt.draftId, always) })
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Meta("草稿與逐字稿會刪掉")
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.row))
                    .padding(MissySpacing.x12),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SourceCircle()
                Column(Modifier.weight(1f)) {
                    T1Text(prompt.name, MissyType.titleRow)
                    Meta(prompt.detail)
                }
            }
            val shape = RoundedCornerShape(MissyRadii.row)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = MissySizes.rowMinHeight)
                    .clip(shape)
                    .background(if (allowed) MissyColors.raised else MissyColors.canvas)
                    .border(MissyBorders.emphasis, if (always) MissyColors.textPrimary else MissyColors.borderSubtle, shape)
                    .then(
                        if (allowed) {
                            Modifier.toggleable(value = always, role = Role.Checkbox, onValueChange = { always = it })
                        } else {
                            Modifier
                        },
                    )
                    .testTag("always-skip")
                    .padding(MissySpacing.x12),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val box = RoundedCornerShape(MissyRadii.chip)
                Box(
                    Modifier
                        .size(24.dp)
                        .background(
                            when {
                                always -> MissyColors.textPrimary
                                allowed -> MissyColors.raised
                                else -> MissyColors.sunken
                            },
                            box,
                        )
                        .border(MissyBorders.emphasis, if (always) MissyColors.textPrimary else MissyColors.borderUi, box),
                    contentAlignment = Alignment.Center,
                ) {
                    if (always) {
                        Icon(Icons.Rounded.Check, contentDescription = null, tint = MissyColors.textInverse, modifier = Modifier.size(16.dp))
                    }
                }
                Column(Modifier.weight(1f)) {
                    T1Text(
                        "以後都略過這個人",
                        MissyType.titleRow,
                        color = if (allowed) MissyColors.textPrimary else MissyColors.textSecondary,
                    )
                    Meta(
                        when {
                            prompt.savedContact -> "已存成聯絡人，不會略過"
                            !prompt.canBeRule -> "沒有核對過的號碼和名稱，不能略過"
                            else -> "只存在這支手機"
                        },
                    )
                }
            }
        }
    }
}
