package com.toptomcruise.missy.v2.feature

import androidx.compose.material3.AlertDialog // expect: ds-wrapped-sheet-dialog
import androidx.compose.material3.ModalBottomSheet // expect: ds-wrapped-sheet-dialog

@Composable
fun BadSheets() {
    ModalBottomSheet(onDismissRequest = {}) { } // expect: ds-wrapped-sheet-dialog
    AlertDialog(onDismissRequest = {}, confirmButton = {}) // expect: ds-wrapped-sheet-dialog
    BasicAlertDialog(onDismissRequest = {}) { } // expect: ds-wrapped-sheet-dialog
}
