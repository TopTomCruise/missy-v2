package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog

@Composable
fun PlainDialogProbe(onDismiss: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        Column {
            Text("Confirm")
            SmallPillButton("Back", onClick = onDismiss)
            SmallPillButton("Confirm", onClick = onConfirm)
        }
    }
}
