package com.toptomcruise.missy.v2.feature

import com.valentinilk.shimmer.shimmer // expect: MissyNoShimmer
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Composable
fun BadPlaceholder() {
    Box(Modifier.shimmer()) // expect: MissyNoShimmer
}
