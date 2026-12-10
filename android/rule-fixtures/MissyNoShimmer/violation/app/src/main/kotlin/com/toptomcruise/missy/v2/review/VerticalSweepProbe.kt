package com.toptomcruise.missy.v2.review

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun VerticalSweepProbe() {
    val transition = rememberInfiniteTransition(label = "loading") // expect: MissyNoShimmer
    val offset by transition.animateFloat(-80f, 240f, infiniteRepeatable(tween(900), RepeatMode.Restart), label = "offset")
    val brush = Brush.verticalGradient(
        listOf(MissyColors.sunken, MissyColors.raisedGlass, MissyColors.sunken),
        startY = offset,
        endY = offset + 80f,
    )
    Box(Modifier.size(160.dp, 96.dp).background(brush))
}
