package com.toptomcruise.missy.v2.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.missyImeRoom

/** 票 #224：更新狀況的輸入面板、整理中卡片與建議預覽卡（逐項處理在 B）。 */

@Composable
internal fun StatusUpdateComposeScreen(ui: T1Ui, actions: T1Actions) {
    val compose = ui.statusCompose ?: return
    BackHandler(enabled = !compose.leaveConfirm) { actions.requestLeaveStatusUpdate() }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar("更新狀況", ui.home.recording != null, onBack = actions::requestLeaveStatusUpdate, sub = true)
            Column(Modifier.fillMaxSize().missyImeRoom()) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = MissySpacing.pageGutter, vertical = MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        SmallPillButton("貼上", onClick = actions::pasteStatusUpdate, modifier = Modifier.testTag("status-paste"))
                    }
                    if (compose.alert != StatusUpdateAlertUi.NONE) StatusUpdateAlertBanner(compose.alert)
                    StatusUpdateTextField(compose.text, actions::setStatusUpdateText, Modifier.fillMaxWidth().weight(1f))
                }
                Box(Modifier.fillMaxWidth().background(MissyColors.canvas).padding(MissySpacing.pageGutter)) {
                    val retry = compose.alert == StatusUpdateAlertUi.OFFLINE ||
                        compose.alert == StatusUpdateAlertUi.FAILED || compose.alert == StatusUpdateAlertUi.EXPIRED
                    PrimaryPillButton(
                        text = if (retry) "重試" else "送出",
                        onClick = actions::submitStatusUpdate,
                        enabled = compose.text.isNotBlank(),
                        fill = true,
                        modifier = Modifier.fillMaxWidth().testTag("status-submit"),
                    )
                }
            }
        }
        if (compose.leaveConfirm) {
            MissyBottomSheet(
                title = "要放棄這段內容嗎？",
                onDismissRequest = actions::keepEditingStatusUpdate,
                actions = {
                    SmallPillButton("放棄內容", onClick = actions::discardStatusUpdate, modifier = Modifier.testTag("status-discard"))
                    PrimaryPillButton("繼續編輯", onClick = actions::keepEditingStatusUpdate, modifier = Modifier.testTag("status-keep"))
                },
            ) { Body("內容還沒送出，離開後不會保留。") }
        }
    }
}

@Composable
private fun StatusUpdateTextField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val focusRequester = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { runCatching { focusRequester.requestFocus() } }
    val shape = RoundedCornerShape(MissyRadii.card)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .heightIn(min = 120.dp)
            .clip(shape)
            .background(MissyColors.raised)
            .border(MissyBorders.emphasis, if (focused) MissyColors.textPrimary else MissyColors.borderStrong, shape)
            .padding(MissySpacing.x16)
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "更新狀況內容" }
            .testTag("status-input"),
        textStyle = MissyType.body.copy(color = MissyColors.textPrimary),
        cursorBrush = SolidColor(MissyColors.textPrimary),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) T1Text("貼上 LINE、Email，或打一句", MissyType.body, MissyColors.textSecondary)
                inner()
            }
        },
    )
}

@Composable
private fun StatusUpdateAlertBanner(alert: StatusUpdateAlertUi) {
    val text = when (alert) {
        StatusUpdateAlertUi.UNCLEAR -> "看不出要更新什麼"
        StatusUpdateAlertUi.OFFLINE -> "沒有網路，內容還在"
        StatusUpdateAlertUi.FAILED -> "整理沒有成功，內容還在"
        StatusUpdateAlertUi.EXPIRED -> "已過期，請重新送出"
        StatusUpdateAlertUi.TOO_LONG -> "內容最多 4000 字，請縮短再送"
        StatusUpdateAlertUi.NONE -> return
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(MissyRadii.compactMax)).background(MissyColors.sunken)
            .padding(MissySpacing.x12).semantics { liveRegion = LiveRegionMode.Polite }.testTag("status-alert"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(MissyColors.raised), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MissyColors.textSecondary, modifier = Modifier.size(18.dp))
        }
        T1Text(text, MissyType.titleRow, MissyColors.textPrimary, Modifier.weight(1f))
    }
}

@Composable
internal fun DealUpdateProcessingCard(view: StatusUpdateProcessingView, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        modifier.fillMaxWidth().clip(shape).background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .padding(MissySpacing.x16).testTag("status-processing"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(MissyColors.sunken), contentAlignment = Alignment.Center) { NoteGlyph() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Meta("狀況更新")
                T1Text("整理中…", MissyType.titleRow, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
        StatusNoteBlock(listOf(view.text), view.timeLabel)
        Column(
            Modifier.fillMaxWidth().semantics { contentDescription = "整理中" },
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            listOf(0.74f, 0.52f, 0.34f).forEach { fraction ->
                Box(Modifier.fillMaxWidth(fraction).height(12.dp).clip(RoundedCornerShape(percent = 50)).background(MissyColors.sunken))
            }
        }
    }
}

@Composable
internal fun DealUpdateCard(
    card: DealUpdateCardView,
    primary: Boolean = true,
    onOpen: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxWidth().testTag("deal-update-card:${card.suggestionId}")) {
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = MissySpacing.x16).height(22.dp)
                .clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.stack2),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .padding(start = MissySpacing.x8, end = MissySpacing.x8, bottom = MissySpacing.x8).height(24.dp)
                .clip(RoundedCornerShape(MissyRadii.compactMin)).background(MissyColors.stack1)
                .border(MissyBorders.glass, MissyColors.borderStrong, RoundedCornerShape(MissyRadii.compactMin)),
        )
        val shape = RoundedCornerShape(MissyRadii.hero)
        Column(
            Modifier.fillMaxWidth().padding(bottom = MissySpacing.x20).clip(shape).background(MissyColors.raised)
                .border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x16),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            if (card.items.size > 1) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    T1Text("還有 ${card.items.size - 1}\u00A0件", MissyType.micro, MissyColors.textSecondary)
                }
            }
            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(MissyColors.sunken), contentAlignment = Alignment.Center) { NoteGlyph() }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                    Meta("狀況更新")
                    T1Text(card.previewTitle, MissyType.titleRow)
                    if (card.quotes.isNotEmpty()) T1Text("「${card.quotes.first()}」", MissyType.meta)
                    Meta("你補充的\u00A0·\u00A0${card.timeLabel}")
                }
            }
            if (onOpen != null) {
                val tag = Modifier.testTag("deal-update-open:${card.suggestionId}")
                if (primary) {
                    PrimaryPillButton("逐項處理（2\u00A0項）", onClick = onOpen, fill = true, modifier = tag.semantics { stateDescription = "主要動作" })
                } else {
                    SmallPillButton("逐項處理（2\u00A0項）", onClick = onOpen, modifier = tag)
                }
            }
        }
    }
}

@Composable
internal fun StatusNoteBlock(quotes: List<String>, timeLabel: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(MissyRadii.compactMax)
    Column(
        modifier.fillMaxWidth().clip(shape).background(MissyColors.canvas)
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape).padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        quotes.forEach { if (it.isNotBlank()) T1Text("「$it」", MissyType.body, MissyColors.textPrimary) }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
            Chip("你補充的", MissyColors.sunken, MissyColors.textPrimary)
            Meta(timeLabel)
        }
    }
}

@Composable
internal fun NoteGlyph(modifier: Modifier = Modifier, tint: Color = MissyColors.textPrimary) {
    Canvas(modifier.size(20.dp)) {
        val s = size.minDimension / 24f
        drawRoundRect(
            color = tint,
            topLeft = Offset(5f * s, 4f * s),
            size = androidx.compose.ui.geometry.Size(14f * s, 16f * s),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(2.5f * s, 2.5f * s),
            style = Stroke(width = 1.8f * s, cap = StrokeCap.Round),
        )
        drawLine(tint, Offset(8f * s, 9f * s), Offset(16f * s, 9f * s), 1.8f * s, StrokeCap.Round)
        drawLine(tint, Offset(8f * s, 13f * s), Offset(14f * s, 13f * s), 1.8f * s, StrokeCap.Round)
    }
}
