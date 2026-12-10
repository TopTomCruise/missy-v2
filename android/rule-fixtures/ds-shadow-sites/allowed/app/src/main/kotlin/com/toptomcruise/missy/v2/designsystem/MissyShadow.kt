package com.toptomcruise.missy.v2.designsystem

fun Modifier.missyShadow(site: MissyShadowSite, shape: Shape): Modifier = shadow(site.elevation, shape)
