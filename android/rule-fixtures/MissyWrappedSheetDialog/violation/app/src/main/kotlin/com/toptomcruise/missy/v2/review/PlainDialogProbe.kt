package com.toptomcruise.missy.v2.review

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import com.toptomcruise.missy.v2.designsystem.SmallPillButton

@Composable
fun PlainDialogProbe(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) { // expect: MissyWrappedSheetDialog
        Column {
            Text("Confirm")
            SmallPillButton("Back", onClick = onDismiss)
            SmallPillButton("Confirm", onClick = onConfirm)
        }
    }
}
