package com.toptomcruise.missy.v2.feature

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun BadSweep() {
    val transition = rememberInfiniteTransition(label = "sweep") // expect: MissyNoShimmer
    val x by transition.animateFloat(0f, 1000f, infiniteRepeatable(tween(1200)), label = "x")
    Box(Modifier.background(Brush.horizontalGradient(listOf(MissyColors.sunken, MissyColors.raised))))
}
