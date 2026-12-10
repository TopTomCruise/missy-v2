package com.toptomcruise.missy.v2.review

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush.Companion.linearGradient as gradient
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun AnimatedSkeleton() {
    val x by rememberInfiniteTransition().animateFloat( // expect: MissyNoShimmer
        initialValue = -100f,
        targetValue = 500f,
        animationSpec = infiniteRepeatable(tween(700)),
    )
    Box(Modifier.size(120.dp).background(gradient(
        listOf(MissyColors.sunken, MissyColors.raised, MissyColors.sunken),
        start = Offset(x, 0f), end = Offset(x + 60f, 0f),
    )))
}
