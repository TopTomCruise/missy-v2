package com.toptomcruise.missy.v2.feature

@Composable
fun BadMutedText(enabled: Boolean) {
    Text("已收掉", color = MissyColors.iconMuted) // expect: ds-icon-muted-text
    Text( // expect: ds-icon-muted-text
        text = "稍後",
        color = if (enabled) MissyColors.textPrimary else MissyColors.iconMuted,
    )
    val style = TextStyle(fontSize = 14.sp, color = MissyColors.iconMuted) // expect: ds-icon-muted-text
    val copied = MissyType.meta.copy(color = MissyColors.iconMuted) // expect: ds-icon-muted-text
}
