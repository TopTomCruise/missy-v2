package com.toptomcruise.missy.v2.feature

@Composable
fun BadSweep() {
    val transition = rememberInfiniteTransition(label = "sweep") // expect: ds-no-shimmer
    val x by transition.animateFloat(0f, 1000f, infiniteRepeatable(tween(1200)), label = "x")
    val brush = Brush.linearGradient(listOf(MissyColors.sunken, MissyColors.raised), start = Offset(x, 0f))
    Box(Modifier.background(brush))
}
