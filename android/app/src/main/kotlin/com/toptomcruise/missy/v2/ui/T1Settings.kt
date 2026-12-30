package com.toptomcruise.missy.v2.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyBorders
import com.toptomcruise.missy.v2.designsystem.MissyBottomSheet
import com.toptomcruise.missy.v2.designsystem.MissyColors
import com.toptomcruise.missy.v2.designsystem.MissyRadii
import com.toptomcruise.missy.v2.designsystem.MissySizes
import com.toptomcruise.missy.v2.designsystem.MissySpacing
import com.toptomcruise.missy.v2.data.state.GmailConnectionStateUi
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton

@Composable
fun SettingsScreen(
    ui: T1Ui,
    actions: T1Actions,
    meetingPrepLeadMinutes: Int = com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.DEFAULT_LEAD_MINUTES,
    onSaveMeetingPrepLeadMinutes: (Int) -> Unit = {},
    onLoadMeetingPrepLeadMinutes: () -> Unit = {},
) {
    androidx.compose.runtime.LaunchedEffect(Unit) { onLoadMeetingPrepLeadMinutes() }
    if (ui.calendarPage != CalendarPage.NONE) {
        CalendarSettingsScreen(ui, actions)
        return
    }
    val showPrepSettings = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (showPrepSettings.value) {
        PreMeetingBriefSettingsScreen(
            savedLeadMinutes = meetingPrepLeadMinutes,
            recording = ui.home.recording != null,
            onSave = onSaveMeetingPrepLeadMinutes,
            onBack = { showPrepSettings.value = false },
        )
        return
    }
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "設定",
                recording = ui.home.recording != null,
                onBack = actions::closeSettings,
                armed = ui.armed.enabled, onArmed = actions::openArmedPage,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
            ) {
                Spacer(Modifier.height(MissySpacing.x12))
                CompanyInfoSettingsRow(ui.companyInfo, actions)
                T1Text(
                    "錄音",
                    MissyType.label,
                    MissyColors.textSecondary,
                    Modifier.padding(top = MissySpacing.x20, bottom = MissySpacing.x8),
                )
                ArmedSettingsRow(ui.armed.enabled, actions)
                Spacer(Modifier.height(MissySpacing.x8))
                CallHelperSettingsRow(ui.callHelper, actions)
                T1Text(
                    "Google 與 Gmail",
                    MissyType.label,
                    MissyColors.textSecondary,
                    Modifier.padding(top = MissySpacing.x28, bottom = MissySpacing.x8),
                )
                GmailSettingsCard(ui, actions)
                T1Text(
                    "行事曆",
                    MissyType.label,
                    MissyColors.textSecondary,
                    Modifier.padding(top = MissySpacing.x28, bottom = MissySpacing.x8),
                )
                val cardShape = RoundedCornerShape(MissyRadii.card)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(MissyBorders.glass, MissyColors.borderSubtle, cardShape)
                        .background(MissyColors.raised, cardShape)
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clickable(role = Role.Button, onClick = actions::openCalendarSettings)
                            .padding(vertical = MissySpacing.x12)
                            .testTag("settings-calendar"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        Box(
                            Modifier.size(36.dp).background(MissyColors.sunken, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.DateRange, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp)) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T1Text("讀取的行事曆", MissyType.titleRow)
                            Meta(ui.calendar.summaryLabel)
                        }
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                        )
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(MissyColors.borderSubtle),
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clickable(role = Role.Button, onClick = { showPrepSettings.value = true })
                            .padding(vertical = MissySpacing.x12)
                            .testTag("settings-meeting-prep"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        Box(
                            Modifier.size(36.dp).background(MissyColors.sunken, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { Icon(Icons.Rounded.DateRange, contentDescription = null, tint = MissyColors.textPrimary, modifier = Modifier.size(20.dp)) }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            T1Text("會前簡報", MissyType.titleRow)
                            Meta(com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice.leadLabel(meetingPrepLeadMinutes))
                        }
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                        )
                    }
                }
                T1Text(
                    "帳號與裝置",
                    MissyType.label,
                    MissyColors.textSecondary,
                    Modifier.padding(top = MissySpacing.x28, bottom = MissySpacing.x8),
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .border(MissyBorders.glass, MissyColors.borderSubtle, cardShape)
                        .background(MissyColors.raised, cardShape)
                        .padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MissySizes.rowMinHeight)
                            .clickable(role = Role.Button, onClick = actions::askLogoutAll)
                            .padding(vertical = MissySpacing.x12)
                            .testTag("settings-logout-all"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
                    ) {
                        Box(
                            Modifier.size(36.dp).background(MissyColors.sunken, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { LogoutIcon(20.dp) }
                        T1Text("登出所有裝置", MissyType.titleRow, modifier = Modifier.weight(1f))
                        Icon(
                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MissyColors.iconMuted,
                        )
                    }
                }
            }
        }
        if (ui.settings.logoutAllConfirmVisible) LogoutAllSheet(ui.settings, actions)
        if (ui.gmail.disconnectConfirmVisible) GmailDisconnectSheet(ui, actions)
    }
}

/** B0：設定「錄音」組的待錄列。 */
@Composable
private fun ArmedSettingsRow(enabled: Boolean, actions: T1Actions) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(Modifier.fillMaxWidth().border(MissyBorders.glass, MissyColors.borderSubtle, shape).background(MissyColors.raised, shape).padding(horizontal = MissySpacing.x16, vertical = MissySpacing.x4)) {
        Row(Modifier.fillMaxWidth().heightIn(min = MissySizes.rowMinHeight).clickable(role = Role.Button, onClick = actions::openArmedPage).padding(vertical = MissySpacing.x12).testTag("settings-armed"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Box(Modifier.size(36.dp).background(MissyColors.sunken, CircleShape), contentAlignment = Alignment.Center) { ArmedMicIcon(20.dp) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                T1Text("待錄", MissyType.titleRow); T1Text(if (enabled) "今天已啟用" else "未啟用", MissyType.meta, MissyColors.textSecondary, modifier = Modifier.testTag("settings-armed-summary"))
            }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MissyColors.iconMuted)
        }
    }
}

/** S6「Google 與 Gmail」區塊：帳號、已連接／未連接／過期 chip、連接或中斷膠囊。 */
@Composable
private fun GmailSettingsCard(ui: T1Ui, actions: T1Actions) {
    val gmail = ui.gmail
    val online = ui.sync.online
    val cardShape = RoundedCornerShape(MissyRadii.card)
    Column(
        Modifier
            .fillMaxWidth()
            .border(MissyBorders.glass, MissyColors.borderSubtle, cardShape)
            .background(MissyColors.raised, cardShape)
            .padding(MissySpacing.x16)
            .testTag("settings-gmail-card"),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12),
        ) {
            GmailMark()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8),
                ) {
                    T1Text("Gmail", MissyType.titleRow, modifier = Modifier.weight(1f))
                    when (gmail.state) {
                        GmailConnectionStateUi.CONNECTED -> Chip("已連接", MissyColors.sunken, MissyColors.textPrimary)
                        GmailConnectionStateUi.EXPIRED -> Chip("授權已過期", MissyColors.highlighterTint, MissyColors.highlighterText)
                        GmailConnectionStateUi.NOT_CONNECTED -> Chip("未連接", MissyColors.sunken, MissyColors.textPrimary)
                    }
                }
                if (gmail.state != GmailConnectionStateUi.NOT_CONNECTED && gmail.email.isNotBlank()) {
                    Meta(gmail.email)
                }
            }
        }
        Meta("Missy 的 Google 登入")
        Meta(GMAIL_READING_NOTICE)
        GmailStatusMessage(gmail, actions, online = online)
        when (gmail.state) {
            GmailConnectionStateUi.CONNECTED -> GmailDoorbellStatusSection(ui.callHelper, actions)

            GmailConnectionStateUi.EXPIRED -> if (!gmail.retryAvailable) {
                GmailActionButton(
                    text = if (gmail.busy) "重新連接中…" else "重新連接",
                    onClick = actions::connectGmail,
                    modifier = Modifier.testTag("gmail-connect"),
                    primary = true,
                    enabled = !gmail.busy,
                    offline = !online,
                )
            }

            GmailConnectionStateUi.NOT_CONNECTED -> if (!gmail.retryAvailable) {
                GmailActionButton(
                    text = if (gmail.busy) "連接中…" else "連接 Gmail",
                    onClick = actions::connectGmail,
                    modifier = Modifier.testTag("gmail-connect"),
                    primary = true,
                    enabled = !gmail.busy,
                    offline = !online,
                )
            }
        }
        // 授權過期也能中斷（票 #433）：效果一樣，從信讀來的都刪。
        if (gmail.state != GmailConnectionStateUi.NOT_CONNECTED) {
            GmailActionButton(
                text = "中斷連接",
                onClick = actions::askDisconnectGmail,
                modifier = Modifier.testTag("gmail-disconnect"),
                primary = false,
                enabled = !gmail.busy && !gmail.disconnecting,
                offline = !online,
            )
        }
    }
}

@Composable
private fun GmailDisconnectSheet(ui: T1Ui, actions: T1Actions) {
    val gmail = ui.gmail
    val online = ui.sync.online
    MissyBottomSheet(
        title = "中斷 Gmail 連接？",
        onDismissRequest = actions::cancelDisconnectGmail,
        dismissEnabled = !gmail.disconnecting,
        actions = {
            SecondaryPillButton(
                "取消",
                onClick = actions::cancelDisconnectGmail,
                enabled = !gmail.disconnecting,
                modifier = Modifier.testTag("gmail-disconnect-cancel"),
            )
            GmailActionButton(
                text = if (gmail.disconnecting) "中斷連接中…" else "中斷連接",
                onClick = actions::confirmDisconnectGmail,
                modifier = Modifier.testTag("gmail-disconnect-confirm"),
                primary = true,
                enabled = !gmail.disconnecting && !gmail.busy,
                offline = !online,
                fill = false,
            )
        },
    ) {
        Body("Missy 不再讀取你的 Gmail 信件。")
        Body("從信裡記下的來信（寄件人、日期和一句重點）會一起刪掉。")
        Meta("案情、事實與待辦都會留著。")
        gmail.disconnectError?.let { error ->
            Spacer(Modifier.height(MissySpacing.x12))
            T1Text(
                error,
                MissyType.body,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMax))
                    .padding(MissySpacing.x12)
                    .testTag("gmail-disconnect-error"),
            )
        }
    }
}

@Composable
private fun LogoutAllSheet(settings: SettingsView, actions: T1Actions) {
    MissyBottomSheet(
        title = "登出所有裝置？",
        onDismissRequest = actions::cancelLogoutAll,
        dismissEnabled = !settings.loggingOutAll,
        actions = {
            SecondaryPillButton("取消", onClick = actions::cancelLogoutAll, enabled = !settings.loggingOutAll)
            PrimaryPillButton(
                if (settings.logoutAllError != null) "再試一次" else "登出所有裝置",
                onClick = actions::confirmLogoutAll,
                enabled = !settings.loggingOutAll,
            )
        },
    ) {
        Body("所有登入過的裝置（包含這台）都會登出，下次要重新登入，無法復原。")
        settings.logoutAllError?.let { error ->
            Spacer(Modifier.height(MissySpacing.x12))
            T1Text(
                error,
                MissyType.body,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.compactMax))
                    .padding(MissySpacing.x12),
            )
        }
    }
}

@Composable
private fun LogoutIcon(size: Dp) {
    Canvas(Modifier.size(size)) {
        val s = this.size.minDimension / 24f
        fun path(block: Path.() -> Unit) = Path().apply(block)
        val stroke = Stroke(
            width = 1.8f * s,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        val box = path {
            moveTo(10f * s, 4f * s)
            lineTo(7f * s, 4f * s)
            lineTo(4f * s, 7f * s)
            lineTo(4f * s, 17f * s)
            lineTo(7f * s, 20f * s)
            lineTo(10f * s, 20f * s)
        }
        val arrow = path {
            moveTo(14.5f * s, 8f * s)
            lineTo(18.5f * s, 12f * s)
            lineTo(14.5f * s, 16f * s)
            moveTo(18.5f * s, 12f * s)
            lineTo(9.5f * s, 12f * s)
        }
        drawPath(box, MissyColors.textPrimary, style = stroke)
        drawPath(arrow, MissyColors.textPrimary, style = stroke)
    }
}
