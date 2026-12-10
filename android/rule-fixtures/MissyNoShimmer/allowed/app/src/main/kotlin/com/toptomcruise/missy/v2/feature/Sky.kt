package com.toptomcruise.missy.v2.feature

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun Sky() { Box(Modifier.background(Brush.verticalGradient(listOf(MissyColors.skyDayStart, MissyColors.canvas)))) }
