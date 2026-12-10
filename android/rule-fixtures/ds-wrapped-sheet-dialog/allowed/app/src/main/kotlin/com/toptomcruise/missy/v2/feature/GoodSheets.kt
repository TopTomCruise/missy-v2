package com.toptomcruise.missy.v2.feature

/** Never call ModalBottomSheet or AlertDialog here; the wrappers below are the only entry. */
@Composable
fun GoodSheets() {
    MissyBottomSheet(title = "選擇品牌", onDismissRequest = {}) { } // not ModalBottomSheet
    MissyAlertDialog(title = "放棄變更？", confirmLabel = "放棄變更", onConfirm = {}, onDismissRequest = {})
}
