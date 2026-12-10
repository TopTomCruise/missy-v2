package com.toptomcruise.missy.v2.feature

@Composable
fun GoodShadow(shape: Shape) {
    Box(Modifier.missyShadow(MissyShadowSite.NextMeetingCard, shape))
}
