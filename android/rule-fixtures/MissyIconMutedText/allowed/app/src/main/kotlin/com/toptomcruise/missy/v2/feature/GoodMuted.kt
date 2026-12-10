package com.toptomcruise.missy.v2.feature

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun GoodMuted(chevronTint: (Any) -> Unit) {
    chevronTint(MissyColors.iconMuted)
    Text("次要說明", color = MissyColors.textSecondary)
    // Text(color = MissyColors.iconMuted) is what not to do.
}
