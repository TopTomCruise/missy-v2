package com.toptomcruise.missy.v2.feature

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton as Link
import androidx.compose.runtime.Composable

@Composable
fun BadActions(context: Context) {
    Link(onClick = {}) { Text("復原") } // expect: MissyNoTextButtonToast
    Toast.makeText(context, "已寄出", Toast.LENGTH_SHORT) // expect: MissyNoTextButtonToast
}
