package com.toptomcruise.missy.v2.review

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun UnreadableText() {
    Text("label", color = // expect: MissyIconMutedText
        MissyColors.iconMuted)
}
