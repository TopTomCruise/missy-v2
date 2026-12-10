package com.toptomcruise.missy.v2.feature

@Composable
fun GoodMuted() {
    Icon(Icons.Rounded.Close, contentDescription = null, tint = MissyColors.iconMuted)
    Text("次要說明", color = MissyColors.textSecondary)
    // Text(color = MissyColors.iconMuted) is what not to do.
}
