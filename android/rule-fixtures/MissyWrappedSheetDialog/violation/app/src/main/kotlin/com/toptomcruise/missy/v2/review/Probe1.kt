package com.toptomcruise.missy.v2.review

import androidx.compose.material3.*
import androidx.compose.runtime.Composable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnwrappedPanels() {
    val probe = "${"/*"}${ModalBottomSheet(onDismissRequest = {}) { }}${AlertDialog(onDismissRequest = {}, confirmButton = {})}" // */ // expect: MissyWrappedSheetDialog
}
