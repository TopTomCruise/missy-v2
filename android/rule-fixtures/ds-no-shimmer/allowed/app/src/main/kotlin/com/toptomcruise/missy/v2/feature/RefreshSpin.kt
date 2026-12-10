package com.toptomcruise.missy.v2.feature

@Composable
fun RefreshSpin() {
    val turn by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(700)), label = "r")
    Icon(Icons.Rounded.Refresh, null, Modifier.graphicsLayer { rotationZ = turn })
}
