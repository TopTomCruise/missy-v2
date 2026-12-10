package com.toptomcruise.missy.v2.feature

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

@Composable
fun BadShadow(shape: Shape) {
    Box(Modifier.shadow(8.dp, shape)) // expect: MissyShadowSites
    Surface(shadowElevation = 4.dp) { } // expect: MissyShadowSites
    Box(Modifier.graphicsLayer { shadowElevation = 8f }) // expect: MissyShadowSites
}
