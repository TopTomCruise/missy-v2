package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.state.SkipReason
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
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

private fun skipVector(name: String, path: String): ImageVector = ImageVector.Builder(
    name = name,
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).addPath(
    PathParser().parsePathString(path).toNodes(),
    fill = SolidColor(MissyColors.textPrimary),
).build()

private val SkipLineIcon: ImageVector by lazy {
    skipVector("SkipLine", "M20 2H4c-1.1 0-2 .9-2 2v18l4-4h14c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zM7 9h10v2H7V9zm0 4h7v2H7v-2z")
}

private val SkipBusinessIcon: ImageVector by lazy {
    skipVector(
        "SkipBusiness",
        "M12 7V3H2v18h20V7H12zM6 19H4v-2h2v2zm0-4H4v-2h2v2zm0-4H4V9h2v2zm0-4H4V5h2v2zm4 12H8v-2h2v2zm0-4H8v-2h2v2zm0-4H8V9h2v2zm0-4H8V5h2v2zm10 12h-8v-2h2v-2h-2v-2h2v-2h-2V9h8v10zm-2-8h-2v2h2v-2zm0 4h-2v2h2v-2z",
    )
}

private val SkipMeetIcon: ImageVector by lazy {
    skipVector("SkipMeet", "M17 10.5V7c0-.55-.45-1-1-1H4c-.55 0-1 .45-1 1v10c0 .55.45 1 1 1h12c.55 0 1-.45 1-1v-3.5l4 4v-11l-4 4z")
}

private val SkipBulbIcon: ImageVector by lazy {
    skipVector(
        "SkipBulb",
        "M9 21c0 .55.45 1 1 1h4c.55 0 1-.45 1-1v-1H9v1zm3-19C8.14 2 5 5.14 5 9c0 2.38 1.19 4.47 3 5.74V17c0 .55.45 1 1 1h6c.55 0 1-.45 1-1v-2.26c1.81-1.27 3-3.36 3-5.74 0-3.86-3.14-7-7-7z",
    )
}

private fun skipSourceIcon(label: String): ImageVector = when (label) {
    "LINE 通話" -> SkipLineIcon
    "公司電話 M+" -> SkipBusinessIcon
    "Google Meet" -> SkipMeetIcon
    else -> Icons.Rounded.Phone
}

/** 通話草稿頁首：對象已存成聯絡人。 */
@Composable
internal fun SavedContactChip() {
    Chip("已存成聯絡人", MissyColors.sunken, MissyColors.textPrimary, icon = Icons.Rounded.Check)
}

/** 首頁最下面那一列；沒有略過中的通話時呼叫端整列不畫。 */
@Composable
internal fun SkipEntryRow(count: Int, onClick: () -> Unit) {
    val label = "略過 ${numberWithUnit(count, "通")}未整理的通話"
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

private data class SkipLabelSheet(val recordingId: String, val baseName: String, val existingLabel: String)

@Composable
fun SkippedCallsScreen(ui: T1Ui, actions: T1Actions) {
    val view = ui.skipped
    var labelSheet by remember { mutableStateOf<SkipLabelSheet?>(null) }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "略過的通話",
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
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = MissySizes.entryClearance),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
            ) {
                if (view.calls.isEmpty()) SkipEmptyCard("目前沒有略過的通話")
                view.calls.forEach { call ->
                    SkippedCallCard(call, view.online, actions) {
                        val duplicate = view.rules.firstOrNull {
                            it.kind == SkipIdentityKind.NAME && it.baseName == call.name
                        }
                        if (call.kind == SkipIdentityKind.NAME && duplicate != null) {
                            labelSheet = SkipLabelSheet(call.recordingId, call.name, duplicate.label)
                        } else {
                            actions.addSkipRuleFromSkippedCall(call.recordingId)
                        }
                    }
                }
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
    labelSheet?.let { sheet ->
        SkipLabelSheetView(sheet, view.rules, actions) { labelSheet = null }
    }
}

/** 「以後都略過」的對象清單；略過清單頁與通話自動錄音頁共用。規則列只有身分與取消鍵。 */
@Composable
internal fun SkipRulesCard(rules: List<SkipRuleView>, actions: T1Actions) {
    var pendingCancel by remember { mutableStateOf<String?>(null) }
    Column(
        skipCardModifier()
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4)
            .testTag("skip-rules"),
    ) {
        rules.forEachIndexed { index, rule ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
            }
            SkipRuleRow(rule) { pendingCancel = rule.ruleId }
        }
    }
    val pending = pendingCancel?.let { id -> rules.firstOrNull { it.ruleId == id } }
    if (pending != null) {
        CancelSkipRuleSheet(pending, rules, actions) { pendingCancel = null }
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
private fun SourceCircle(icon: ImageVector = Icons.Rounded.Phone) {
    Box(Modifier.size(36.dp).background(MissyColors.sunken, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkippedCallCard(call: SkippedCallView, online: Boolean, actions: T1Actions, onAlwaysSkip: () -> Unit) {
    val waiting = call.rescuing && !online
    val busy = call.rescuing && online
    Column(
        skipCardModifier().padding(MissySpacing.x16).testTag("skipped-card:${call.recordingId}"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            SourceCircle(skipSourceIcon(call.sourceLabel))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x4),
                ) {
                    Chip(call.sourceLabel, MissyColors.sunken, MissyColors.textPrimary, icon = skipSourceIcon(call.sourceLabel))
                    if (call.savedContact) SavedContactChip()
                }
                T1Text(call.name, MissyType.titleCard)
                Meta(call.timeLabel)
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMin))
                .padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x8),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalAlignment = Alignment.Top,
        ) {
            when (call.reason) {
                SkipReason.SHORT -> Icon(TodoClockIcon, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(18.dp))
                SkipReason.MODEL_PRIVATE -> Icon(SkipBulbIcon, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(18.dp))
                SkipReason.UNKNOWN -> Icon(Icons.Rounded.Info, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(18.dp))
            }
            T1Text(call.reasonLabel, MissyType.meta, MissyColors.textPrimary, Modifier.weight(1f))
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                TodoClockIcon,
                contentDescription = null,
                tint = if (call.audio == SkippedAudio.TODAY) MissyColors.textPrimary else MissyColors.iconMuted,
                modifier = Modifier.size(18.dp),
            )
            T1Text(
                call.retentionLabel,
                MissyType.meta,
                if (call.audio == SkippedAudio.TODAY) MissyColors.textPrimary else MissyColors.textSecondary,
                Modifier.weight(1f),
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stack = maxWidth < 320.dp
            if (call.audio == SkippedAudio.EXPIRED) {
                if (stack) {
                    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                        Chip("只剩紀錄", MissyColors.sunken, MissyColors.textPrimary)
                        if (call.canAlwaysSkip) {
                            SecondaryPillButton(
                                "以後都略過",
                                onClick = onAlwaysSkip,
                                enabled = !busy,
                                modifier = Modifier.fillMaxWidth().testTag("skip-always:${call.recordingId}"),
                                fill = true,
                            )
                        }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Chip("只剩紀錄", MissyColors.sunken, MissyColors.textPrimary)
                        if (call.canAlwaysSkip) {
                            SecondaryPillButton(
                                "以後都略過",
                                onClick = onAlwaysSkip,
                                enabled = !busy,
                                modifier = Modifier.weight(1f).testTag("skip-always:${call.recordingId}"),
                                fill = true,
                            )
                        }
                    }
                }
            } else if (stack) {
                Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                    SecondaryPillButton(
                        if (busy) "正在救回…" else "這是業務通話",
                        onClick = { actions.rescueSkippedCall(call.recordingId) },
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth().testTag("skip-rescue:${call.recordingId}"),
                        fill = true,
                    )
                    if (call.canAlwaysSkip) {
                        SecondaryPillButton(
                            "以後都略過",
                            onClick = onAlwaysSkip,
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().testTag("skip-always:${call.recordingId}"),
                            fill = true,
                        )
                    }
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SecondaryPillButton(
                        if (busy) "正在救回…" else "這是業務通話",
                        onClick = { actions.rescueSkippedCall(call.recordingId) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f).testTag("skip-rescue:${call.recordingId}"),
                        fill = true,
                    )
                    if (call.canAlwaysSkip) {
                        SecondaryPillButton(
                            "以後都略過",
                            onClick = onAlwaysSkip,
                            enabled = !busy,
                            modifier = Modifier.weight(1f).testTag("skip-always:${call.recordingId}"),
                            fill = true,
                        )
                    }
                }
            }
        }
        if (!call.canAlwaysSkip) {
            Row(
                Modifier.padding(horizontal = MissySpacing.x4),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    if (call.savedContact) Icons.Rounded.Lock else Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MissyColors.iconMuted,
                    modifier = Modifier.size(18.dp),
                )
                Meta(
                    if (call.savedContact) "已存成聯絡人，不會略過" else "這個來源不能核實身分，只能單次略過",
                    Modifier.weight(1f),
                )
            }
        }
        if (waiting) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMin))
                    .padding(MissySpacing.x12),
            ) {
                T1Text("沒有網路，先留著；連上網就會開始處理", MissyType.meta, MissyColors.textPrimary)
            }
        }
    }
}

@Composable
private fun SkipRuleRow(rule: SkipRuleView, onCancel: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .padding(vertical = MissySpacing.x8)
            .testTag("skip-rule:${rule.ruleId}"),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(rule.label, MissyType.titleRow, modifier = Modifier.weight(1f))
        SecondaryPillButton(
            "取消略過",
            onClick = onCancel,
            modifier = Modifier
                .semantics { contentDescription = "取消以後都略過 ${rule.label}" }
                .testTag("skip-rule-cancel:${rule.ruleId}"),
        )
    }
}

@Composable
private fun CancelSkipRuleSheet(
    rule: SkipRuleView,
    rules: List<SkipRuleView>,
    actions: T1Actions,
    onDismiss: () -> Unit,
) {
    val sameName = if (rule.kind == SkipIdentityKind.NAME && rule.baseName != null) {
        rules.filter { it.ruleId != rule.ruleId && it.kind == SkipIdentityKind.NAME && it.baseName == rule.baseName }
    } else {
        emptyList()
    }
    val duplicate = rule.kind == SkipIdentityKind.NAME && (rule.alias != null || sameName.isNotEmpty())
    val otherPhones = if (rule.kind == SkipIdentityKind.PHONE) {
        rules.filter { it.ruleId != rule.ruleId && it.kind == SkipIdentityKind.PHONE }
    } else {
        emptyList()
    }
    val chip: String?
    val mainText: String
    val metaText: String
    when {
        duplicate -> {
            chip = "同名"
            mainText = sameName.firstOrNull()?.let { "只會取消你選的這一個；同名對象「${it.label}」不受影響。" }
                ?: "只會取消你選的這一個。"
            metaText = "取消後，先前的略過卡會回到清單，${numberWithUnit(4, "秒")}內可以復原。"
        }
        rule.kind == SkipIdentityKind.PHONE -> {
            chip = "電話號碼"
            mainText = otherPhones.firstOrNull()?.let { "只會取消你選的這一個；${it.label} 不受影響。" }
                ?: "只會取消你選的這一個；不會影響其他對象。"
            metaText = "取消後，先前的略過卡會回到清單，${numberWithUnit(4, "秒")}內可以復原。"
        }
        rule.kind == SkipIdentityKind.UNKNOWN -> {
            chip = null
            mainText = "只會取消你選的這一個；不會影響其他對象。"
            metaText = "取消後，${numberWithUnit(4, "秒")}內可以復原。"
        }
        else -> {
            chip = null
            mainText = "取消後，這位對象就不再自動略過；先前的略過卡會回到清單。"
            metaText = "${numberWithUnit(4, "秒")}內可以復原。"
        }
    }
    MissyBottomSheet(
        title = "取消以後都略過？",
        onDismissRequest = onDismiss,
        actions = {
            SecondaryPillButton("先不要", onClick = onDismiss, modifier = Modifier.weight(1f), fill = true)
            PrimaryPillButton(
                "取消略過",
                onClick = {
                    actions.removeSkipRule(rule.ruleId)
                    onDismiss()
                },
                modifier = Modifier.weight(1f).testTag("skip-cancel-confirm"),
                fill = true,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMax))
                    .padding(MissySpacing.x12)
                    .semantics(mergeDescendants = true) {}
                    .testTag("skip-cancel-preview"),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text(rule.label, MissyType.titleRow, modifier = Modifier.weight(1f))
                chip?.let { Chip(it, MissyColors.sunken, MissyColors.textPrimary) }
            }
            T1Text(mainText, MissyType.body)
            Meta(metaText)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SkipLabelSheetView(
    sheet: SkipLabelSheet,
    rules: List<SkipRuleView>,
    actions: T1Actions,
    onDismiss: () -> Unit,
) {
    var value by remember(sheet.recordingId, sheet.existingLabel) { mutableStateOf("") }
    var duplicateError by remember(sheet.recordingId, sheet.existingLabel) { mutableStateOf(false) }
    val alias = value.trim()
    val taken = rules.map { it.label }.toSet()
    fun submit() {
        if (alias.isEmpty()) return
        val label = "${sheet.baseName}（$alias）"
        if (label in taken) {
            duplicateError = true
            return
        }
        actions.addSkipRuleFromSkippedCall(sheet.recordingId, alias)
        onDismiss()
    }
    MissyBottomSheet(
        title = "已經有一個「${sheet.baseName}」",
        onDismissRequest = onDismiss,
        actions = {
            SecondaryPillButton("先不要", onClick = onDismiss, modifier = Modifier.weight(1f), fill = true)
            PrimaryPillButton(
                "以後都略過",
                onClick = ::submit,
                enabled = alias.isNotEmpty(),
                modifier = Modifier.weight(1f).testTag("skip-label-confirm"),
                fill = true,
            )
        },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            T1Text("為了之後不會取消錯，幫這個對象留個只有你看得到的稱呼。", MissyType.body)
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMax))
                    .padding(MissySpacing.x12)
                    .semantics(mergeDescendants = true) {}
                    .testTag("skip-label-existing"),
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1Text(sheet.existingLabel, MissyType.titleRow, modifier = Modifier.weight(1f))
                Chip("原本的", MissyColors.sunken, MissyColors.textPrimary)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
            ) {
                listOf("工作", "私人", "客戶").forEach { suggestion ->
                    SmallPillButton(
                        suggestion,
                        onClick = {
                            value = suggestion
                            duplicateError = false
                        },
                        modifier = Modifier.testTag("skip-label-suggest:$suggestion"),
                    )
                }
            }
            T1Text("只有你看得到的稱呼", MissyType.label, MissyColors.textSecondary)
            T1Input(
                value = value,
                onValueChange = {
                    value = it
                    duplicateError = false
                },
                singleLine = true,
                placeholder = "例如：工作、私人",
                modifier = Modifier.fillMaxWidth().testTag("skip-label-input"),
                error = duplicateError,
            )
            if (duplicateError) {
                T1Text(
                    "這個稱呼已經有人用了，換一個。",
                    MissyType.meta,
                    MissyColors.highlighterText,
                    Modifier.testTag("skip-label-error"),
                )
            }
            Meta("只存在這支手機，不會上傳。")
        }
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
