package com.toptomcruise.missy.v2.feature

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ModalBottomSheet as Panel
import androidx.compose.runtime.Composable

@Composable
fun BadSheets() {
    Panel(onDismissRequest = {}) { } // expect: MissyWrappedSheetDialog
    AlertDialog( // expect: MissyWrappedSheetDialog
        onDismissRequest = {},
        confirmButton = {},
    )
    BasicAlertDialog(onDismissRequest = {}) { } // expect: MissyWrappedSheetDialog
}
