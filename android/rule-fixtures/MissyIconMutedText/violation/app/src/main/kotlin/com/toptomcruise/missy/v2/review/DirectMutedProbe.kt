package com.toptomcruise.missy.v2.review

import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun DirectMutedProbe() {
    CompositionLocalProvider(LocalContentColor provides MissyColors.iconMuted) { // expect: MissyIconMutedText
        Text("Muted body text")
    }
}
