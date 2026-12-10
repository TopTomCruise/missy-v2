package com.toptomcruise.missy.v2.designsystem

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider

@Composable
fun DirectMutedProbe() {
    CompositionLocalProvider(LocalContentColor provides MissyColors.iconMuted) {
        Text("Muted body text")
    }
}
