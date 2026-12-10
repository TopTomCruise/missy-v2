package com.toptomcruise.missy.v2.feature

@Composable
fun BadShadow(shape: Shape) {
    Box(Modifier.shadow(8.dp, shape)) // expect: ds-shadow-sites
    Surface(shadowElevation = 4.dp) { } // expect: ds-shadow-sites
}
