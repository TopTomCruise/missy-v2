package com.toptomcruise.missy.v2.feature

import androidx.compose.runtime.Composable

// A TextButton or Toast is never used; this comment must not trip the rule.
@Composable
fun GoodActions(onUndo: () -> Unit) {
    val label = "TextButton Toast"
    onUndo()
}
