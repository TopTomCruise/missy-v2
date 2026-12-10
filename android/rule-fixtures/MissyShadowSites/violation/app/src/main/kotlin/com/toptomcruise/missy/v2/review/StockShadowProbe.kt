package com.toptomcruise.missy.v2.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.unit.dp
import com.toptomcruise.missy.v2.designsystem.MissyColors

@Composable
fun StockShadowProbe() {
    ElevatedCard(elevation = CardDefaults.elevatedCardElevation(defaultElevation = 8.dp)) { // expect: MissyShadowSites
        Text("Ordinary feature card")
    }
    Box(Modifier.dropShadow(RoundedCornerShape(12.dp), Shadow(radius = 8.dp, color = MissyColors.textPrimary))) // expect: MissyShadowSites
    Box(Modifier.graphicsLayer { this.shadowElevation = 8.dp.toPx() }) // expect: MissyShadowSites
}
