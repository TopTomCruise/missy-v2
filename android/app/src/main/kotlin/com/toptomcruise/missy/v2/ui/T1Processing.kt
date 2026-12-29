package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.missyImeRoom
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.SmallPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

@Composable
fun ProcessingScreen(ui: T1Ui, actions: T1Actions) {
    val processing = ui.processing ?: return
    val failedSegment = processing.failedSegments.firstOrNull()
    val emptyTranscript = processing.silent
    val hasTranscript = !ui.transcript?.lines.isNullOrEmpty()
    val transcribed = processing.draftId != null ||
        processing.phase == ProcessingPhases.Drafting ||
        processing.phase == ProcessingPhases.Ready ||
        processing.phase == ProcessingPhases.Quota ||
        (processing.segmentsTotal > 0 && processing.segmentsDone >= processing.segmentsTotal)
    val cloudFailed = processing.phase == ProcessingPhases.Failed && failedSegment == null && !emptyTranscript
    val mark = when {
        emptyTranscript -> MissyMood.Idle
        cloudFailed || failedSegment != null -> MissyMood.Fix
        else -> MissyMood.Think
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(title = "處理進度", recording = false, onBack = actions::goBack, sub = true)
            Column(
                Modifier
                    .fillMaxSize()
                    .missyImeRoom()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = MissySpacing.pageGutter)
                    .padding(bottom = MissySpacing.x24),
            ) {
                if (emptyTranscript) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = MissySpacing.x12),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        SmallPillButton(
                            "刪除這筆",
                            onClick = { actions.deleteSilentRecording(processing.recordingId) },
                            modifier = Modifier.testTag("silent-recording-page-delete:${processing.recordingId}"),
                        )
                    }
                }
                if (processing.meetingTitle != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = MissySpacing.x12)
                            .clip(RoundedCornerShape(MissyRadii.row))
                            .background(MissyColors.raised)
                            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                            .padding(MissySpacing.x12),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        Box(
                            Modifier.size(28.dp).clip(CircleShape).background(MissyColors.sunken),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.DateRange,
                                contentDescription = null,
                                tint = MissyColors.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                            T1Text(processing.meetingTitle, MissyType.titleRow)
                            Meta(
                                metaLine(
                                    listOfNotNull(
                                        processing.startedLabel.takeIf { it.isNotBlank() },
                                        processing.callDurationLabel,
                                    ),
                                ),
                            )
                        }
                    }
                } else {
                    processing.callLabel?.let { label ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = MissySpacing.x12)
                                .clip(RoundedCornerShape(MissyRadii.row))
                                .background(MissyColors.raised)
                                .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.row))
                                .padding(MissySpacing.x12),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                        ) {
                            Box(
                                Modifier.size(28.dp).clip(CircleShape).background(MissyColors.sunken),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    Icons.Rounded.Phone,
                                    contentDescription = null,
                                    tint = MissyColors.textPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x4)) {
                                CallIdentityLine(label)
                                Meta(
                                    metaLine(
                                        listOfNotNull(
                                            processing.startedLabel.takeIf { it.isNotBlank() },
                                            processing.callDurationLabel,
                                        ),
                                    ),
                                )
                            }
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(vertical = MissySpacing.x12),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    MissyMark(72.dp, mark)
                    T1Text(processing.headline, MissyType.titleSection)
                    T1Text(
                        processing.subline,
                        MissyType.meta,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                if (failedSegment != null) {
                    val range = processing.missingRanges.getOrNull(failedSegment)
                    FixCard(
                        title = "第 ${failedSegment + 1} 段" +
                            (range?.let { "（${T1Format.range(it.startMs, it.endMs)}）" } ?: "") + "轉不出來",
                        body = "這段的聲音還在手機裡。",
                        primary = "重試這段",
                        secondary = "略過這段繼續",
                        onPrimary = { actions.retrySegment(processing.recordingId, failedSegment) },
                        onSecondary = { actions.skipSegment(processing.recordingId, failedSegment) },
                    )
                }
                if (cloudFailed) {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = MissySpacing.x16),
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
                    ) {
                        if (hasTranscript) {
                            SecondaryPillButton("看逐字稿", onClick = { actions.openTranscript(processing.recordingId) })
                        }
                        PrimaryPillButton("再試一次", onClick = { actions.retryProcessing(processing.recordingId) })
                    }
                }
                if (processing.phase == ProcessingPhases.Quota && hasTranscript) {
                    Row(Modifier.fillMaxWidth().padding(bottom = MissySpacing.x16)) {
                        SecondaryPillButton("看逐字稿", onClick = { actions.openTranscript(processing.recordingId) })
                    }
                }
                if (!ui.sync.online && !emptyTranscript) {
                    Row(Modifier.fillMaxWidth().padding(bottom = MissySpacing.x16)) {
                        SecondaryPillButton("開啟網路設定", onClick = { actions.notice("到系統設定開啟網路") })
                    }
                }
                StepCard(processing, transcribed, emptyTranscript, ui.sync.online, failedSegment)
                if (processing.phase == ProcessingPhases.Ready && processing.draftId != null) {
                    Spacer(Modifier.height(MissySpacing.x16))
                    PrimaryPillButton(
                        "打開草稿",
                        onClick = { actions.openDraftById(processing.draftId, DraftTab.Summary) },
                        modifier = Modifier.fillMaxWidth(),
                        fill = true,
                    )
                }
                Spacer(Modifier.height(MissySpacing.x16))
                if (!transcribed) PeekCard(ui)
                // 上面已經有「看逐字稿」或「打開草稿」時不再放第二個入口。
                val hasOtherEntry = cloudFailed || processing.phase == ProcessingPhases.Quota ||
                    (processing.phase == ProcessingPhases.Ready && processing.draftId != null)
                if (hasTranscript && !(transcribed && hasOtherEntry)) {
                    // allow-duplicate-button: 待 Tom 決定是否修掉 cloudFailed && hasTranscript && !transcribed 與第 194 行同時出現（票 #552）
                    SecondaryPillButton(
                        if (transcribed) "看逐字稿" else "看已轉好的逐字稿",
                        onClick = { actions.openTranscript(processing.recordingId) },
                        modifier = Modifier.fillMaxWidth(),
                        fill = true,
                    )
                }
            }
        }
    }
}

object ProcessingPhases {
    const val Judging = "JUDGING"
    const val Uploading = "UPLOADING"
    const val Drafting = "DRAFTING"
    const val Ready = "READY"
    const val Quota = "QUOTA"
    const val Failed = "SEGMENT_STATE_FAILED"
    const val EmptyTranscript = "empty_transcript"
}

@Composable
private fun FixCard(
    title: String,
    body: String,
    primary: String,
    secondary: String,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = MissySpacing.x16)
            .clip(RoundedCornerShape(MissyRadii.row))
            .background(MissyColors.highlighterTint)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MissyColors.highlighterText)
            T1Text(title, MissyType.titleRow)
        }
        T1Text(body, MissyType.meta, MissyColors.textPrimary)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End)) {
            SecondaryPillButton(secondary, onClick = onSecondary)
            PrimaryPillButton(primary, onClick = onPrimary)
        }
    }
}

@Composable
private fun StepCard(processing: ProcessingView, transcribed: Boolean, emptyTranscript: Boolean, online: Boolean, failedSegment: Int?) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.card))
            .background(MissyColors.raised)
            .border(MissyBorders.glass, MissyColors.borderSubtle, RoundedCornerShape(MissyRadii.card))
            .padding(MissySpacing.cardPadding),
    ) {
        StepRow(
            title = "錄音已加密存到手機",
            meta = metaLine(
                listOf(
                    processing.durationLabel ?: numberWithUnit(processing.segmentsSaved, "段"),
                    numberWithUnit(processing.segmentsTotal, "段"),
                ),
            ),
            state = StepState.Done,
            last = false,
        )
        StepRow(
            title = "逐段轉成逐字稿",
            meta = when {
                emptyTranscript -> "${processing.segmentsTotal}／${processing.segmentsTotal} 段${NO_BREAK_SPACE}·${NO_BREAK_SPACE}沒有聽到說話"
                !online -> "等網路中"
                transcribed -> "${processing.segmentsDone}／${processing.segmentsTotal} 段${NO_BREAK_SPACE}·${NO_BREAK_SPACE}轉完不留"
                failedSegment != null ->
                    "第 ${failedSegment + 1}／${processing.segmentsTotal} 段${NO_BREAK_SPACE}·${NO_BREAK_SPACE}有一段失敗"
                else -> "第 ${(processing.segmentsDone + 1).coerceAtMost(processing.segmentsTotal)}／${processing.segmentsTotal} 段"
            },
            state = when {
                emptyTranscript -> StepState.Done
                !online -> StepState.Wait
                transcribed -> StepState.Done
                failedSegment != null -> StepState.Fix
                else -> StepState.Active
            },
            last = emptyTranscript,
            segments = if (transcribed || emptyTranscript || processing.segmentsDone <= 0) null else {
                { SegmentCells(processing, online) }
            },
        )
        // 票 #535：沒聽到說話沒有後面兩步；直接停在結果，不再顯示等待中的步驟。
        if (emptyTranscript) return
        StepRow(
            title = "在手機產出正式逐字稿",
            meta = when {
                transcribed -> "已存好"
                else -> "轉完才開始"
            },
            state = when {
                transcribed -> StepState.Done
                else -> StepState.Wait
            },
            last = false,
        )
        StepRow(
            title = "整理摘要、信稿與待辦",
            meta = when {
                processing.phase == ProcessingPhases.Failed -> "沒有完成"
                processing.phase == ProcessingPhases.Quota -> "明天 00:00 後會自動整理"
                processing.phase == ProcessingPhases.Drafting -> "雲端整理中"
                processing.phase == ProcessingPhases.Ready -> "已整理好"
                else -> "等逐字稿"
            },
            state = when {
                processing.phase == ProcessingPhases.Failed || processing.phase == ProcessingPhases.Quota -> StepState.Fix
                processing.phase == ProcessingPhases.Ready -> StepState.Done
                processing.phase == ProcessingPhases.Drafting -> StepState.Active
                else -> StepState.Wait
            },
            last = true,
        )
    }
}

private enum class StepState { Done, Active, Fix, Wait }

@Composable
private fun SegmentCells(processing: ProcessingView, online: Boolean) {
    Row(
        Modifier.fillMaxWidth().padding(top = MissySpacing.x4),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        repeat(processing.segmentsTotal.coerceAtLeast(1)) { index ->
            val tone = when {
                processing.failedSegments.contains(index) -> MissyColors.highlighter
                index < processing.segmentsDone -> MissyColors.textPrimary
                online && index == processing.segmentsDone && processing.failedSegments.isEmpty() -> MissyColors.missy
                else -> MissyColors.borderStrong
            }
            Box(
                Modifier
                    .weight(1f)
                    .height(8.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(tone),
            )
        }
    }
}

@Composable
private fun StepRow(
    title: String,
    meta: String,
    state: StepState,
    last: Boolean,
    segments: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth()) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(18.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(
                        when (state) {
                            StepState.Done -> MissyColors.done
                            StepState.Active -> MissyColors.missy
                            StepState.Fix -> MissyColors.highlighter
                            StepState.Wait -> MissyColors.canvas
                        },
                    )
                    .border(
                        if (state == StepState.Wait) 2.dp else if (state == StepState.Fix) MissyBorders.emphasis else 0.dp,
                        when (state) {
                            StepState.Wait -> MissyColors.borderStrong
                            StepState.Fix -> MissyColors.highlighterText
                            else -> Color.Transparent
                        },
                        RoundedCornerShape(percent = 50),
                    )
                    .clearAndSetSemantics {
                        contentDescription = when (state) {
                            StepState.Done -> "已完成"
                            StepState.Active -> "進行中"
                            StepState.Fix -> "需要處理"
                            StepState.Wait -> "等待中"
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (state == StepState.Done) {
                    Canvas(Modifier.size(10.dp)) {
                        drawLine(
                            MissyColors.textInverse,
                            start = androidx.compose.ui.geometry.Offset(0f, size.height * 0.55f),
                            end = androidx.compose.ui.geometry.Offset(size.width * 0.4f, size.height),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                        drawLine(
                            MissyColors.textInverse,
                            start = androidx.compose.ui.geometry.Offset(size.width * 0.4f, size.height),
                            end = androidx.compose.ui.geometry.Offset(size.width, size.height * 0.2f),
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round,
                        )
                    }
                }
            }
            if (!last) StepWave(done = state == StepState.Done)
        }
        Column(Modifier.weight(1f).padding(start = 10.dp, bottom = MissySpacing.x16)) {
            RowText(title)
            Meta(meta)
            segments?.invoke()
        }
    }
}

@Composable
private fun StepWave(done: Boolean) {
    Canvas(Modifier.size(width = 12.dp, height = 28.dp)) {
        val color = if (done) MissyColors.textPrimary else MissyColors.borderStrong
        val path = Path().apply {
            moveTo(size.width / 2, 0f)
            cubicTo(size.width, size.height * 0.25f, size.width, size.height * 0.35f, size.width / 2, size.height * 0.5f)
            cubicTo(0f, size.height * 0.65f, 0f, size.height * 0.75f, size.width / 2, size.height)
        }
        drawPath(path, color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
    }
}

@Composable
private fun PeekCard(ui: T1Ui) {
    val transcript = ui.transcript
    if (transcript == null || transcript.lines.isEmpty()) return
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(MissyRadii.compactMin))
            .background(MissyColors.sunken)
            .padding(MissySpacing.x12),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x8),
    ) {
        T1Text("已轉好的逐字稿", MissyType.label)
        transcript.lines.take(3).forEach { line ->
            Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                T1Text(line.timecode, MissyType.meta, MissyColors.pen)
                Body(line.text)
            }
        }
    }
}


