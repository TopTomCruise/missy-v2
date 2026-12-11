package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.RecordingColors
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

@Composable
fun RecordingScreen(ui: T1Ui, actions: T1Actions) {
    val recording = ui.recording ?: ui.home.recording ?: RecordingView(
        recordingId = "",
        elapsedLabel = "00:00",
        startedLabel = "",
        autoStopLabel = "",
        segmentsSaved = 0,
        levels = emptyList(),
    )
    val silenced = recording.silencedLabel != null
    Box(Modifier.fillMaxSize().background(RecordingColors.background)) {
        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .padding(start = MissySpacing.x4, end = MissySpacing.x8, top = MissySpacing.x4),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T1IconButton("返回", { actions.backHome() }) {
                    Icon(
                        Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = null,
                        tint = RecordingColors.textPrimary,
                    )
                }
                T1Text("錄音中", MissyType.titleSection, RecordingColors.textPrimary, Modifier.weight(1f))
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(percent = 50))
                        .background(RecordingColors.recordTint)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(8.dp).background(RecordingColors.record, RoundedCornerShape(percent = 50)))
                    T1Text("錄音中", MissyType.label, RecordingColors.textPrimary)
                }
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = MissySpacing.pageGutter),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.fillMaxWidth()) {
                    if (silenced) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(MissySpacing.x16))
                                .background(RecordingColors.secondaryButton)
                                .border(1.dp, RecordingColors.secondaryBorder, RoundedCornerShape(MissySpacing.x16))
                                .padding(MissySpacing.x12),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = RecordingColors.textSecondary)
                            Column {
                                T1Text("收不到聲音", MissyType.titleRow, RecordingColors.textPrimary)
                                T1Text(recording.silencedLabel.orEmpty(), MissyType.meta, RecordingColors.textSecondary)
                            }
                        }
                    }
                    Spacer(Modifier.height(MissySpacing.x8))
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        MissyMark(64.dp, if (silenced) MissyMood.Fix else MissyMood.Listen)
                    }
                    T1Text(
                        recording.startedLabel,
                        MissyType.meta,
                        RecordingColors.textSecondary,
                        Modifier.fillMaxWidth(),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    T1Text(
                        recording.elapsedLabel,
                        MissyType.displayTimer,
                        RecordingColors.textPrimary,
                        Modifier.fillMaxWidth().padding(top = MissySpacing.x8),
                        maxLines = 1,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                    WaveBars(levels = recording.levels, silenced = silenced)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        T1Text(recording.startedLabel, MissyType.micro, RecordingColors.textSecondary)
                        T1Text(recording.autoStopLabel, MissyType.micro, RecordingColors.textSecondary)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .padding(top = MissySpacing.x8)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(RecordingColors.track),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(0.68f)
                                .height(8.dp)
                                .clip(RoundedCornerShape(percent = 50))
                                .background(RecordingColors.record),
                        )
                    }
                    T1Text(
                        "結束後 10${com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE}分鐘、連續 5${com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE}分鐘沒聲音，或滿 3${com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE}小時會自動停止" +
                            com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE + "·" + com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE +
                            "螢幕關閉也會繼續錄",
                        MissyType.meta,
                        RecordingColors.textSecondary,
                        Modifier.padding(top = MissySpacing.x8),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = MissySpacing.x16)
                            .clip(RoundedCornerShape(MissySpacing.x16))
                            .background(RecordingColors.secondaryButton)
                            .border(1.dp, RecordingColors.secondaryBorder, RoundedCornerShape(MissySpacing.x16))
                            .padding(MissySpacing.x12),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        T1Text(
                            "已加密存到這支手機" + com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE + "·" +
                                com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE + "${recording.segmentsSaved} 段",
                            MissyType.meta,
                            RecordingColors.textPrimary,
                        )
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(bottom = MissySpacing.x8),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(RecordingColors.stopButton)
                            .clickable(onClick = { actions.openStopConfirm() }),
                        contentAlignment = Alignment.Center,
                    ) {
                        T1Text("停止", MissyType.titleRow, RecordingColors.background)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(percent = 50))
                            .background(RecordingColors.secondaryButton)
                            .border(1.dp, RecordingColors.secondaryBorder, RoundedCornerShape(percent = 50))
                            .clickable(onClick = { actions.extendRecording() }),
                        contentAlignment = Alignment.Center,
                    ) {
                        T1Text("延長 ${numberWithUnit(30, "分鐘")}", MissyType.titleRow, RecordingColors.textPrimary)
                    }
                }
            }
        }
        if (ui.sheet?.kind == SheetKind.StopConfirm) {
            StopConfirmSheet(recording, ui.sync.online, actions)
        }
    }
}

@Composable
private fun WaveBars(levels: List<Float>, silenced: Boolean) {
    if (silenced) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(vertical = MissySpacing.x24),
        ) {
            Box(Modifier.fillMaxWidth().height(4.dp).background(RecordingColors.track, RoundedCornerShape(percent = 50)))
        }
        return
    }
    val shown = if (levels.isEmpty()) {
        listOf(0.35f, 0.55f, 0.8f, 0.45f, 0.7f, 0.95f, 0.55f, 0.4f, 0.75f, 0.6f, 0.42f, 0.68f, 0.5f, 0.3f)
    } else {
        levels.takeLast(32)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(64.dp)
            .padding(horizontal = MissySpacing.x8, vertical = MissySpacing.x8),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        shown.forEach { level ->
            Box(
                Modifier
                    .weight(1f)
                    .height((8 + 48 * level.coerceIn(0f, 1f)).dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(RecordingColors.textPrimary.copy(alpha = 0.85f)),
            )
        }
    }
}

@Composable
private fun StopConfirmSheet(recording: RecordingView, online: Boolean, actions: T1Actions) {
    MissyBottomSheet(title = "停止錄音？", onDismissRequest = { actions.dismissSheet() }) {
        T1Text(
            metaLine(listOf("已錄", recording.elapsedLabel, "已加密存到手機", numberWithUnit(recording.segmentsSaved, "段"))),
            MissyType.meta,
            MissyColors.textSecondary,
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(MissyRadii.compactMin))
                .background(MissyColors.sunken)
                .padding(MissySpacing.x12),
            verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            T1Text("停止後 Missy 會接著做", MissyType.label)
            StopStep("1. 聲音片段加密送去轉逐字稿", if (online) "自動開始" else "等網路", online)
            StopStep("2. 在手機產出正式逐字稿", "自動開始", true)
            StopStep("3. 整理摘要、信稿與待辦", if (online) "自動開始" else "等網路", online)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton("繼續錄音", onClick = { actions.dismissSheet() })
            PrimaryPillButton("停止", onClick = { actions.stopRecording() })
        }
    }
}

@Composable
private fun StopStep(text: String, chip: String, done: Boolean) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T1Text(text, MissyType.meta, MissyColors.textPrimary, Modifier.weight(1f))
        Chip(chip, if (done) MissyColors.doneTint else MissyColors.sunken, if (done) MissyColors.done else MissyColors.textSecondary)
    }
}
