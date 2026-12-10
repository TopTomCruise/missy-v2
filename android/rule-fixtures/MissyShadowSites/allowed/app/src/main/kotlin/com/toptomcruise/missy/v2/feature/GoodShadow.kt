package com.toptomcruise.missy.v2.feature

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import com.toptomcruise.missy.v2.designsystem.missyShadow

@Composable
fun GoodShadow(shape: Shape) {
    Box(Modifier.missyShadow(shape))
    Surface { }
}
