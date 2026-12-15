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
import com.toptomcruise.missy.v2.designsystem.MissyType
import com.toptomcruise.missy.v2.designsystem.PrimaryPillButton
import com.toptomcruise.missy.v2.designsystem.SecondaryPillButton

@Composable
fun SettingsScreen(ui: T1Ui, actions: T1Actions) {
    Box(Modifier.fillMaxSize().background(MissyColors.canvas)) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = "設定",
                recording = ui.home.recording != null,
                onBack = actions::closeSettings,
            )
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(start = MissySpacing.pageGutter, end = MissySpacing.pageGutter, bottom = 112.dp),
            ) {
                T1Text(
                    "帳號與裝置",
                    MissyType.label,
                    MissyColors.textSecondary,
                    Modifier.padding(top = MissySpacing.x20, bottom = MissySpacing.x8),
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
    }
}

@Composable
private fun LogoutAllSheet(settings: SettingsView, actions: T1Actions) {
    MissyBottomSheet(
        title = "登出所有裝置？",
        onDismissRequest = actions::cancelLogoutAll,
        dismissEnabled = !settings.loggingOutAll,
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
        Spacer(Modifier.height(MissySpacing.x16))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MissySpacing.x8, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SecondaryPillButton("取消", onClick = actions::cancelLogoutAll, enabled = !settings.loggingOutAll)
            PrimaryPillButton(
                if (settings.logoutAllError != null) "再試一次" else "登出所有裝置",
                onClick = actions::confirmLogoutAll,
                enabled = !settings.loggingOutAll,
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
