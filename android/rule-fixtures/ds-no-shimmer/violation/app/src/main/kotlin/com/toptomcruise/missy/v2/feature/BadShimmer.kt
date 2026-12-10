package com.toptomcruise.missy.v2.feature

import com.valentinilk.shimmer.shimmer // expect: ds-no-shimmer

@Composable
fun BadPlaceholder() {
    Box(Modifier.shimmer()) // expect: ds-no-shimmer
}
