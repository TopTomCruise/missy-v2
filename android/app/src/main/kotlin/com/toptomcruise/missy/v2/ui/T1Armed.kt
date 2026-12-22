package com.toptomcruise.missy.v2.ui
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import com.toptomcruise.missy.v2.data.armed.*
import com.toptomcruise.missy.v2.designsystem.*
@Composable
fun ArmedScreen(ui: T1Ui, actions: T1Actions) {
    if (ui.calendarPage != CalendarPage.NONE) { CalendarSettingsScreen(ui, actions); return }
    val armed = ui.armed
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) { Column(Modifier.fillMaxSize()) {
        TopBar("待錄", ui.home.recording != null, onBack = actions::closeArmedPage, armed = armed.enabled, onArmed = actions::openArmedPage)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x4), verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
            if (!armed.enabled && armed.blocker != null) { ArmedStatusCard(false, actions, false); ArmedBlockedCard(armed.blocker, actions) } else {
                ArmedStatusCard(armed.enabled, actions, true)
                armed.warning?.let { ArmedWarningCard(it) }
                if (armed.enabled) Box(Modifier.padding(bottom = MissySpacing.x12)) { Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
                    if (armed.judging) ArmedJudgingCard() else {
                        if (armed.modelOffline) ArmedOfflineNote()
                        if (armed.attention.isNotEmpty()) { ArmedSectionHeader("要你看一下", armed.attention.size); ArmedEventCard(armed.attention, actions) }
                        ArmedSectionHeader("會自動錄", armed.willRecord.size.takeIf { it > 0 })
                        if (armed.willRecord.isEmpty()) ArmedCard { T1Text("今天沒有會自動錄的行程", MissyType.meta, MissyColors.textSecondary, Modifier.padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12).testTag("armed-will-empty")) }
                        else ArmedEventCard(armed.willRecord, actions)
                        if (armed.others.isNotEmpty()) ArmedOthersCard(armed.others, actions)
                    }
                } }
            }
        }
    } }
}
@Composable private fun ArmedStatusCard(enabled: Boolean, actions: T1Actions, withButton: Boolean) {
    ArmedCard { Column(Modifier.padding(MissySpacing.x16), verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
        T1Text(if (enabled) "今天已啟用" else "今天未啟用", MissyType.titleEntity, modifier = Modifier.testTag("armed-status"))
        Body(if (enabled) "今天有效，午夜自動關閉。" else "啟用後，模型會先看今天的行程；勾選的才會在開始時自動錄音。只到今天午夜。")
        if (withButton) if (enabled) PrimaryPillButton("停用待錄", actions::disableArmed, Modifier.fillMaxWidth().testTag("armed-disable"), fill = true)
        else PrimaryPillButton("啟用待錄", actions::enableArmed, Modifier.fillMaxWidth().testTag("armed-enable"), fill = true)
    } }
}
@Composable private fun ArmedOfflineNote() {
    Row(Modifier.fillMaxWidth().padding(vertical = MissySpacing.x4).testTag("armed-offline"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Icon(Icons.Rounded.Warning, null, tint = MissyColors.highlighterText, modifier = Modifier.size(20.dp))
        T1Text("模型連不上，重複行程照上次", MissyType.meta, MissyColors.highlighterText)
    }
}
/** B2：模型判斷中的靜態骨架卡；不先顯示任何結果、不閃爍。 */
@Composable private fun ArmedJudgingCard() {
    Column(Modifier.testTag("armed-judging").semantics { stateDescription = "模型判斷中" }, verticalArrangement = Arrangement.spacedBy(MissySpacing.x16)) {
        ArmedSectionHeader("今天的行程", null)
        ArmedCard {
            Column(Modifier.padding(MissySpacing.x16), verticalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                T1Text("模型正在看今天的行程…", MissyType.titleRow)
                repeat(3) { ArmedSkeletonRow() }
            }
        }
    }
}
@Composable private fun ArmedSkeletonRow() {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = MissySpacing.x12), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 2.dp).size(22.dp).background(MissyColors.sunken, RoundedCornerShape(6.dp)))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Box(Modifier.fillMaxWidth(0.72f).height(16.dp).background(MissyColors.sunken, RoundedCornerShape(MissyRadii.chip)))
            Box(Modifier.fillMaxWidth(0.45f).height(12.dp).background(MissyColors.sunken, RoundedCornerShape(MissyRadii.chip)))
        }
    }
}
@Composable private fun ArmedWarningCard(warning: ArmedWarningUi) {
    val shape = RoundedCornerShape(MissyRadii.card)
    val body = when (warning.reason) {
        ArmedUnrecordedReason.READ_FAILED -> "行事曆沒有重新讀到，沒有用舊資料開錄。"
        ArmedUnrecordedReason.LATE -> "已經超過開始 ${numberWithUnit(2, "分鐘")}，沒有開錄。"
        ArmedUnrecordedReason.RESTRICTED -> "手機目前不允許背景開麥克風，待錄已關閉。"
    }
    Column(Modifier.fillMaxWidth().clip(shape).background(MissyColors.highlighterTint, shape).padding(MissySpacing.x16).testTag("armed-warning"), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Icon(Icons.Rounded.Warning, null, tint = MissyColors.highlighterText, modifier = Modifier.size(20.dp))
            T1Text("${warning.startClock} 這場沒有錄音", MissyType.titleRow, modifier = Modifier.testTag("armed-warning-title"))
        }
        Body(body)
    }
}
@Composable private fun ArmedBlockedCard(blocker: ArmedBlocker, actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.card)
    val (title, body, label, tag, action) = when (blocker) {
        ArmedBlocker.MICROPHONE -> Blocked("沒有麥克風權限", "開啟麥克風後才能啟用待錄。", "開啟麥克風", "armed-permission-mic", actions::askArmedMicrophone)
        ArmedBlocker.NOTIFICATIONS -> Blocked("通知未允許", "待命與未錄通知需要通知權限。", "開啟通知", "armed-permission-notifications", actions::askArmedNotifications)
        ArmedBlocker.CALENDAR -> Blocked("未允許讀取行事曆", "要有勾選的行事曆才能看今天的行程。", "允許讀取", "armed-permission-calendar", actions::askCalendarPermission)
        ArmedBlocker.CALENDAR_SELECTION -> Blocked("還沒有勾選行事曆", "勾選至少一個行事曆才能啟用待錄。", "選取行事曆", "armed-permission-calendar-selection", actions::openCalendarSettings)
    }
    Column(Modifier.fillMaxWidth().clip(shape).background(MissyColors.highlighterTint, shape).padding(MissySpacing.x16), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Icon(Icons.Rounded.Warning, null, tint = MissyColors.highlighterText, modifier = Modifier.size(20.dp))
            T1Text(title, MissyType.titleRow, modifier = Modifier.testTag("armed-blocked-title"))
        }
        Body(body)
        PrimaryPillButton(label, action, Modifier.fillMaxWidth().testTag(tag), fill = true)
    }
}
private data class Blocked(val title: String, val body: String, val label: String, val tag: String, val action: () -> Unit)
@Composable private fun ArmedSectionHeader(title: String, count: Int?) {
    Row(Modifier.fillMaxWidth().padding(top = MissySpacing.x4), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        T1Text(title, MissyType.titleSection, modifier = Modifier.weight(1f)); if (count != null) T1Text(numberWithUnit(count, "場"), MissyType.meta, MissyColors.textSecondary)
    }
}
@Composable private fun ArmedCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(modifier.fillMaxWidth().border(MissyBorders.glass, MissyColors.borderSubtle, shape).background(MissyColors.raised, shape), content = content)
}
@Composable private fun ArmedEventCard(rows: List<ArmedRowUi>, actions: T1Actions) {
    ArmedCard { Column(Modifier.padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x4)) { rows.forEachIndexed { i, row ->
        if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle)); ArmedEventRow(row, actions)
    } } }
}
@Composable private fun ArmedEventRow(row: ArmedRowUi, actions: T1Actions) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).toggleable(row.checked, role = Role.Checkbox) { actions.toggleArmedEvent(row.occurrenceKey, it) }
        .padding(vertical = MissySpacing.x12).testTag("armed-row:${row.occurrenceKey}"), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12), verticalAlignment = Alignment.Top) {
        ArmedCheckbox(row.checked)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { T1Text(row.title, MissyType.titleRow); T1Text(row.meta, MissyType.meta, MissyColors.textSecondary) }
    }
}
@Composable private fun ArmedCheckbox(checked: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(Modifier.padding(top = 2.dp).size(22.dp).clip(shape).background(if (checked) MissyColors.textPrimary else MissyColors.raised)
        .border(MissyBorders.emphasis, if (checked) MissyColors.textPrimary else MissyColors.borderUi, shape), contentAlignment = Alignment.Center) {
        if (checked) Icon(Icons.Rounded.Check, null, tint = MissyColors.textInverse, modifier = Modifier.size(16.dp))
    }
}
@Composable private fun ArmedOthersCard(rows: List<ArmedRowUi>, actions: T1Actions) {
    var open by rememberSaveable { mutableStateOf(false) }; val reduced = LocalMissyReducedMotion.current
    val rotation by animateFloatAsState(if (open && !reduced) 180f else 0f, tween(if (reduced) 0 else MissyMotion.EXPAND_MILLIS), label = "armedOthersArrow")
    ArmedCard {
        Row(Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight).clickable(role = Role.Button) { open = !open }
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x12).semantics { stateDescription = if (open) "已展開" else "已收起" }.testTag("armed-others-toggle"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            T1Text("其他 ${numberWithUnit(rows.size, "場")}不錄", MissyType.titleRow, modifier = Modifier.weight(1f))
            Icon(Icons.Rounded.KeyboardArrowDown, null, tint = MissyColors.iconMuted, modifier = Modifier.graphicsLayer { rotationZ = rotation })
        }
        MissyFoldContainer(open) { Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
            Column(Modifier.padding(horizontal = MissySpacing.x12, vertical = MissySpacing.x4)) { rows.forEachIndexed { i, row -> if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle)); ArmedEventRow(row, actions) } } }
    }
}
@Composable fun ArmedMicIcon(size: Dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f; val stroke = Stroke(1.8f * s, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val body = Path().apply { moveTo(9f * s, 5f * s); cubicTo(9f * s, 2.5f * s, 15f * s, 2.5f * s, 15f * s, 5f * s); lineTo(15f * s, 12f * s); cubicTo(15f * s, 15f * s, 9f * s, 15f * s, 9f * s, 12f * s); close() }
        val stand = Path().apply { moveTo(5.5f * s, 11f * s); cubicTo(5.5f * s, 18f * s, 18.5f * s, 18f * s, 18.5f * s, 11f * s); moveTo(12f * s, 18f * s); lineTo(12f * s, 21f * s) }
        drawPath(body, MissyColors.textPrimary, style = stroke); drawPath(stand, MissyColors.textPrimary, style = stroke)
    }
}
