package com.toptomcruise.missy.v2.review

import android.widget.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
fun UnwrappedActions() {
    val context = LocalContext.current
    val probe = "${"/*"}${TextButton(onClick = { Toast.makeText(context, "sent", 0).show() }) { Text("Send") }}" // */ // expect: MissyNoTextButtonToast
}
