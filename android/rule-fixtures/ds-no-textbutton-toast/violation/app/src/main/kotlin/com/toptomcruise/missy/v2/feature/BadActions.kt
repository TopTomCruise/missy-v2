package com.toptomcruise.missy.v2.feature

import android.widget.Toast // expect: ds-no-textbutton-toast
import androidx.compose.material3.TextButton // expect: ds-no-textbutton-toast

@Composable
fun BadActions(context: Context) {
    TextButton(onClick = {}) { Text("復原") } // expect: ds-no-textbutton-toast
    Toast.makeText(context, "已寄出", Toast.LENGTH_SHORT).show() // expect: ds-no-textbutton-toast
}
