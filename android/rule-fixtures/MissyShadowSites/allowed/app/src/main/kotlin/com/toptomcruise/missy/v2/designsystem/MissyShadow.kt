package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

fun Modifier.missyShadow(shape: Shape): Modifier = shadow(8.dp, shape)
