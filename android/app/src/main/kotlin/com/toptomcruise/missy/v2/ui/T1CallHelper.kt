package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.data.handoff.LastHandoffReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperProblem
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReading
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperReport
import com.toptomcruise.missy.v2.data.handoff.RecorderHelperState
import com.toptomcruise.missy.v2.data.handoff.RecorderSourceKind
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.ZoneId

/**
 * 票 #183 通話自動錄音的唯一投影：示意稿 E1–E12 的文字、是否可用、按鈕種類都在這裡決定。
 * 尚未回報（CHECKING）絕不投影成 0 段或未開啟；沒有真實回報的狀態不填假數字。
 */
object CallHelperProjection {
    private val sourceRows = listOf(
        RecorderSourceKind.PHONE to "電話",
        RecorderSourceKind.LINE_CALL to "LINE 通話",
        RecorderSourceKind.CLOUD_PBX to "雲端分機",
        RecorderSourceKind.GOOGLE_MEET to "Google Meet",
    )

    fun view(
        reading: RecorderHelperReading?,
        checking: Boolean,
        last: LastHandoffReading,
        nowMs: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): CallHelperView {
        if (checking || reading == null) return checkingView()
        return when (reading) {
            RecorderHelperReading.NotInstalled -> notInstalledView(last, nowMs, zone)
            RecorderHelperReading.UpdateRequired -> updateRequiredView(last, nowMs, zone)
            RecorderHelperReading.Untrusted -> untrustedView(last, nowMs, zone)
            RecorderHelperReading.Unreadable -> readFailureView(last, nowMs, zone)
            is RecorderHelperReading.Report -> reportedView(reading.report, last, nowMs, zone)
        }
    }

    private fun checkingView(): CallHelperView = CallHelperView(
        kind = CallHelperKind.CHECKING,
        title = "正在確認",
        body = "正在確認手機上的通話錄音助手，請稍等。",
        actionKind = CallHelperActionKind.RECHECK,
        actionLabel = "重新確認",
        actionPrimary = false,
        tone = CallHelperTone.NORMAL,
        topbarRecheck = false,
        pendingLabel = "正在確認",
        pendingDetail = null,
        pendingWarn = false,
        lastLabel = "正在確認",
        sources = sourceRows.map { (kind, name) -> CallHelperSourceView(kind, name, "正在確認", false) },
        summaryLabel = "正在確認",
        summaryTone = CallHelperTone.NORMAL,
    )

    private fun notInstalledView(last: LastHandoffReading, nowMs: Long, zone: ZoneId): CallHelperView =
        CallHelperView(
            kind = CallHelperKind.NOT_INSTALLED,
            title = "還沒安裝助手",
            body = "安裝 Missy 通話錄音助手後，通話結束會自動交給 Missy。",
            actionKind = CallHelperActionKind.DOWNLOAD_NOTICE,
            actionLabel = "下載助手",
            actionPrimary = true,
            tone = CallHelperTone.NORMAL,
            topbarRecheck = true,
            pendingLabel = "尚未開始",
            pendingDetail = null,
            pendingWarn = false,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = constantSources("尚未安裝"),
            summaryLabel = "未安裝",
            summaryTone = CallHelperTone.NORMAL,
        )

    private fun updateRequiredView(last: LastHandoffReading, nowMs: Long, zone: ZoneId): CallHelperView =
        CallHelperView(
            kind = CallHelperKind.UPDATE_REQUIRED,
            title = "要更新助手",
            body = "助手版本太舊，沒辦法把通話交給 Missy。更新後就能繼續。",
            actionKind = CallHelperActionKind.UPDATE_NOTICE,
            actionLabel = "更新助手",
            actionPrimary = true,
            tone = CallHelperTone.WARN,
            topbarRecheck = true,
            pendingLabel = "更新後顯示",
            pendingDetail = null,
            pendingWarn = false,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = constantSources("更新後顯示"),
            summaryLabel = "要更新",
            summaryTone = CallHelperTone.WARN,
        )

    private fun untrustedView(last: LastHandoffReading, nowMs: Long, zone: ZoneId): CallHelperView =
        CallHelperView(
            kind = CallHelperKind.UNAVAILABLE_UNTRUSTED,
            title = "助手目前無法使用",
            body = "無法確認助手來源，請確認安裝的是 V2 版錄音助手。",
            actionKind = CallHelperActionKind.RECHECK,
            actionLabel = "重新確認",
            actionPrimary = true,
            tone = CallHelperTone.WARN,
            topbarRecheck = false,
            pendingLabel = "無法確認",
            pendingDetail = null,
            pendingWarn = false,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = constantSources("無法確認"),
            summaryLabel = "不可用",
            summaryTone = CallHelperTone.WARN,
        )

    private fun readFailureView(last: LastHandoffReading, nowMs: Long, zone: ZoneId): CallHelperView =
        CallHelperView(
            kind = CallHelperKind.UNAVAILABLE_READ_FAILURE,
            title = "助手目前無法使用",
            body = "讀不到助手狀態，請重新確認。",
            actionKind = CallHelperActionKind.RECHECK,
            actionLabel = "重新確認",
            actionPrimary = true,
            tone = CallHelperTone.WARN,
            topbarRecheck = false,
            pendingLabel = "讀不到",
            pendingDetail = null,
            pendingWarn = false,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = constantSources("讀不到"),
            summaryLabel = "不可用",
            summaryTone = CallHelperTone.WARN,
        )

    private fun reportedView(
        report: RecorderHelperReport,
        last: LastHandoffReading,
        nowMs: Long,
        zone: ZoneId,
    ): CallHelperView = when (report.state) {
        RecorderHelperState.SETUP_INCOMPLETE -> CallHelperView(
            kind = CallHelperKind.SETUP_INCOMPLETE,
            title = "還沒完成配對",
            body = "助手已安裝，還沒跟 Missy 配對。開啟助手輸入配對碼，完成後就會開始交接通話。",
            actionKind = CallHelperActionKind.OPEN_PAIR,
            actionLabel = "開啟助手配對",
            actionPrimary = true,
            tone = CallHelperTone.NORMAL,
            topbarRecheck = true,
            pendingLabel = "尚未開始",
            pendingDetail = null,
            pendingWarn = false,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = constantSources("配對後顯示"),
            summaryLabel = "需配對",
            summaryTone = CallHelperTone.NORMAL,
            notificationAccessGranted = report.notificationAccessGranted,
        )

        RecorderHelperState.READY -> CallHelperView(
            kind = CallHelperKind.READY,
            title = "可用",
            body = "通話結束後自動交給 Missy。",
            actionKind = CallHelperActionKind.OPEN_APP,
            actionLabel = "開啟助手",
            actionPrimary = false,
            tone = CallHelperTone.DONE,
            topbarRecheck = true,
            pendingLabel = numberWithUnit(report.pendingHandoffs, "段"),
            pendingDetail = if (report.pendingHandoffs > 0) {
                report.oldestPendingAtMs?.let { "最早 ${T1Format.started(it, nowMs, zone)}" }
            } else {
                null
            },
            pendingWarn = report.pendingHandoffs > 0,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = reportSources(report),
            summaryLabel = "可用",
            summaryTone = CallHelperTone.DONE,
            notificationAccessGranted = report.notificationAccessGranted,
        )

        RecorderHelperState.UNAVAILABLE -> CallHelperView(
            kind = CallHelperKind.UNAVAILABLE_REPORTED,
            title = "助手目前無法使用",
            body = unavailableBody(report.problem),
            actionKind = CallHelperActionKind.OPEN_REPAIR,
            actionLabel = "開啟助手修復",
            actionPrimary = true,
            tone = CallHelperTone.WARN,
            topbarRecheck = true,
            pendingLabel = numberWithUnit(report.pendingHandoffs, "段"),
            pendingDetail = if (report.pendingHandoffs > 0) {
                report.oldestPendingAtMs?.let {
                    metaLine(listOf("最早 ${T1Format.started(it, nowMs, zone)}", "助手恢復後會再補收"))
                } ?: "助手恢復後會再補收"
            } else {
                null
            },
            pendingWarn = report.pendingHandoffs > 0,
            lastLabel = lastLabel(last, nowMs, zone),
            sources = reportSources(report),
            summaryLabel = "不可用",
            summaryTone = CallHelperTone.WARN,
            notificationAccessGranted = report.notificationAccessGranted,
        )

        else -> checkingView()
    }

    private fun unavailableBody(problem: RecorderHelperProblem?): String = when (problem) {
        RecorderHelperProblem.DAEMON_STOPPED -> "助手已停止。開啟助手重新連線後再回來。"
        RecorderHelperProblem.PAIRING_LOST -> "無線偵錯配對已失效。開啟助手重新配對後再回來。"
        RecorderHelperProblem.NOT_RESTORED_AFTER_BOOT -> "手機重新開機後，助手還沒重新連上。開啟助手重新連線後再回來。"
        null -> "助手回報目前無法使用。開啟助手重新連線後再回來。"
    }

    private fun reportSources(report: RecorderHelperReport): List<CallHelperSourceView> {
        val byKind = report.sources.associateBy { it.kind }
        return sourceRows.map { (kind, name) ->
            val enabled = byKind[kind]?.enabled == true
            CallHelperSourceView(
                kind = kind,
                name = name,
                value = if (byKind[kind] == null) "讀不到" else if (enabled) "已開啟" else "未開啟",
                enabled = enabled,
            )
        }
    }

    private fun constantSources(text: String): List<CallHelperSourceView> =
        sourceRows.map { (kind, name) -> CallHelperSourceView(kind, name, text, false) }

    private fun lastLabel(last: LastHandoffReading, nowMs: Long, zone: ZoneId): String = when (last) {
        is LastHandoffReading.Stored -> if (last.atMs <= 0) "還沒有交接" else T1Format.started(last.atMs, nowMs, zone)
        LastHandoffReading.None -> "還沒有交接"
        LastHandoffReading.Unreadable -> "讀不到上次交接"
    }
}

/** 設定頁「錄音」組的唯一一列：摘要字與色調由同一份 CallHelperView 推導。 */
@Composable
fun CallHelperSettingsRow(helper: CallHelperView, actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .background(MissyColors.raised, shape)
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = MissySizes.rowMinHeight)
                .clickable(role = Role.Button, onClick = actions::openCallHelperPage)
                .padding(vertical = MissySpacing.x12)
                .testTag("settings-call-helper"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            Box(
                Modifier.size(36.dp).background(MissyColors.sunken, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Phone,
                    contentDescription = null,
                    tint = MissyColors.textPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T1Text("通話自動錄音", MissyType.titleRow)
                T1Text(
                    helper.summaryLabel,
                    if (helper.summaryTone != CallHelperTone.NORMAL) {
                        MissyType.meta.copy(fontWeight = FontWeight.Bold)
                    } else {
                        MissyType.meta
                    },
                    when (helper.summaryTone) {
                        CallHelperTone.DONE -> MissyColors.done
                        CallHelperTone.WARN -> MissyColors.highlighterText
                        CallHelperTone.NORMAL -> MissyColors.textSecondary
                    },
                    modifier = Modifier.testTag("settings-call-helper-summary"),
                )
            }
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MissyColors.iconMuted,
            )
        }
    }
}

@Composable
fun CallHelperScreen(ui: T1Ui, actions: T1Actions) {
    val helper = ui.callHelper
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "通話自動錄音",
                recording = ui.home.recording != null,
                onBack = actions::closeCallHelperPage,
                sub = true,
                onRecheck = if (helper.topbarRecheck) actions::recheckCallHelper else null,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(
                        start = MissySpacing.pageGutter,
                        end = MissySpacing.pageGutter,
                        top = MissySpacing.x4,
                        bottom = MissySpacing.x32,
                    ),
            ) {
                CallHelperStatusCard(helper, actions)
                CallHelperSection("交接")
                CallHelperInfoCard {
                    CallHelperValueRow(
                        title = "待交接",
                        detail = helper.pendingDetail,
                        value = helper.pendingLabel,
                        warnChip = helper.pendingWarn,
                        valueTag = "call-helper-pending",
                    )
                    RoleSeparator()
                    CallHelperValueRow(
                        title = "上次交接",
                        value = helper.lastLabel,
                        valueTag = "call-helper-last",
                    )
                }
                CallHelperSection("通話來源")
                CallHelperInfoCard {
                    helper.sources.forEachIndexed { index, source ->
                        if (index > 0) RoleSeparator()
                        CallHelperValueRow(
                            title = source.name,
                            value = source.value,
                            enabled = source.enabled,
                            valueTag = "call-helper-source-${source.kind.name}",
                        )
                    }
                }
                Meta(
                    "唯讀；要改來源，請到助手裡設定。",
                    modifier = Modifier.padding(top = MissySpacing.x8, start = MissySpacing.x4, end = MissySpacing.x4),
                )
                CallHelperSection("略過")
                CallHelperInfoCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clickable(role = Role.Button, onClick = actions::openSkippedCalls)
                            .padding(vertical = MissySpacing.x12)
                            .testTag("call-helper-skipped"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        T1Text("已略過的通話", MissyType.titleRow, modifier = Modifier.weight(1f))
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                        )
                    }
                }
                // 票 #350：沒有可救回的通話時首頁沒有入口；只要還有略過對象，這裡一定看得到、取消得掉。
                if (ui.skipped.rules.isNotEmpty()) {
                    CallHelperSection("以後都略過")
                    SkipRulesCard(ui.skipped.rules, actions)
                }
            }
        }
        ui.callHelperSheet?.let { sheet -> CallHelperNoticeSheet(sheet, actions) }
    }
}

@Composable
private fun CallHelperStatusCard(helper: CallHelperView, actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.card)
    val warn = helper.tone == CallHelperTone.WARN
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = MissySpacing.x4)
            .then(
                if (warn) {
                    Modifier
                } else {
                    Modifier.border(MissyBorders.glass, MissyColors.borderSubtle, shape)
                },
            )
            .background(if (warn) MissyColors.highlighterTint else MissyColors.raised, shape)
            .padding(MissySpacing.x16)
            .testTag("call-helper-status-card"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
        ) {
            when (helper.tone) {
                CallHelperTone.DONE -> Icon(
                    Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = MissyColors.done,
                    modifier = Modifier.size(24.dp),
                )
                CallHelperTone.WARN -> Icon(
                    Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = MissyColors.highlighterText,
                    modifier = Modifier.size(24.dp),
                )
                CallHelperTone.NORMAL -> Unit
            }
            T1Text(
                helper.title,
                MissyType.titleEntity,
                if (helper.tone == CallHelperTone.DONE) MissyColors.done else MissyColors.textPrimary,
                modifier = Modifier.weight(1f).testTag("call-helper-title"),
            )
        }
        T1Text(helper.body, MissyType.body, modifier = Modifier.testTag("call-helper-body"))
        val onClick: () -> Unit = when (helper.actionKind) {
            CallHelperActionKind.RECHECK -> actions::recheckCallHelper
            CallHelperActionKind.DOWNLOAD_NOTICE -> actions::openCallHelperDownloadNotice
            CallHelperActionKind.UPDATE_NOTICE -> actions::openCallHelperUpdateNotice
            CallHelperActionKind.OPEN_PAIR,
            CallHelperActionKind.OPEN_REPAIR,
            CallHelperActionKind.OPEN_APP,
            -> actions::openCallHelperApp
        }
        val buttonModifier = Modifier.fillMaxWidth().testTag("call-helper-action")
        if (helper.actionPrimary) {
            PrimaryPillButton(helper.actionLabel, onClick, modifier = buttonModifier, fill = true)
        } else {
            SecondaryPillButton(helper.actionLabel, onClick, modifier = buttonModifier, fill = true)
        }
    }
}

@Composable
private fun CallHelperSection(title: String) {
    T1Text(
        title,
        MissyType.titleSection,
        modifier = Modifier
            .padding(top = MissySpacing.x20, bottom = MissySpacing.x8)
            .semantics { heading() },
    )
}

@Composable
private fun CallHelperInfoCard(content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .border(MissyBorders.glass, MissyColors.borderSubtle, shape)
            .background(MissyColors.raised, shape)
            .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4),
    ) { content() }
}

@Composable
private fun CallHelperValueRow(
    title: String,
    value: String,
    valueTag: String,
    detail: String? = null,
    warnChip: Boolean = false,
    enabled: Boolean = false,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = MissySizes.rowMinHeight)
            .padding(vertical = MissySpacing.x12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T1Text(title, MissyType.titleRow)
            detail?.let { T1Text(it, MissyType.meta, MissyColors.textSecondary) }
        }
        if (warnChip) {
            Box(Modifier.testTag(valueTag).semantics(mergeDescendants = true) {}) {
                Chip(value, MissyColors.highlighterTint, MissyColors.highlighterText)
            }
        } else {
            T1Text(
                value,
                if (enabled) MissyType.meta.copy(fontWeight = FontWeight.SemiBold) else MissyType.meta,
                if (enabled) MissyColors.textPrimary else MissyColors.textSecondary,
                Modifier.widthIn(max = 168.dp).testTag(valueTag),
                textAlign = TextAlign.End,
            )
        }
    }
}

@Composable
private fun RoleSeparator() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MissyColors.borderSubtle))
}

@Composable
private fun CallHelperNoticeSheet(sheet: CallHelperSheetKind, actions: T1Actions) {
    val (title, body) = when (sheet) {
        CallHelperSheetKind.DOWNLOAD_NOTICE -> "下載助手" to "V2 版錄音助手尚未開放下載。"
        CallHelperSheetKind.UPDATE_NOTICE -> "更新助手" to "V2 版錄音助手尚未提供更新下載。"
    }
    MissyBottomSheet(
        title = title,
        onDismissRequest = actions::dismissCallHelperSheet,
        actions = {
            PrimaryPillButton(
                "關閉",
                onClick = actions::dismissCallHelperSheet,
                modifier = Modifier.fillMaxWidth().testTag("call-helper-sheet-close"),
                fill = true,
            )
        },
    ) {
        Body(body, modifier = Modifier.testTag("call-helper-sheet-body"))
    }
}
