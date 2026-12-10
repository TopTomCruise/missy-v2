package com.toptomcruise.missy.v2.feature

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun BadMutedText(enabled: Boolean, base: TextStyle) {
    Text("已收掉", color = MissyColors.iconMuted) // expect: MissyIconMutedText
    Text( // expect: MissyIconMutedText
        text = "稍後",
        color = if (enabled) MissyColors.textPrimary else MissyColors.iconMuted,
    )
    val style = TextStyle(fontSize = 14.sp, color = MissyColors.iconMuted) // expect: MissyIconMutedText
    val copied = base.copy(color = MissyColors.iconMuted) // expect: MissyIconMutedText
}
