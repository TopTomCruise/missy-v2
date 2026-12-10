package com.toptomcruise.missy.v2.review

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow as castShadow
import androidx.compose.ui.unit.dp

fun shadowOnAnyCard() = Modifier.castShadow(8.dp) // expect: MissyShadowSites
