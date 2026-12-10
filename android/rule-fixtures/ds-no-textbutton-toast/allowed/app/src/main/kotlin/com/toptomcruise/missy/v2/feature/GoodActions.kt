package com.toptomcruise.missy.v2.feature

// A TextButton or Toast is never used; this comment must not trip the rule.
@Composable
fun GoodActions(host: SnackbarHostState) {
    SmallPillButton("復原", onClick = {})
    LaunchedEffect(Unit) { host.showMissySnackbar("已寄出") }
}
