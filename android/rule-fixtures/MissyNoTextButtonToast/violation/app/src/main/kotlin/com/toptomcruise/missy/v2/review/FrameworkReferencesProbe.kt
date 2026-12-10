package com.toptomcruise.missy.v2.review

import android.content.Context
import android.widget.Toast
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicLightColorScheme

fun DynamicReferenceProbe(context: Context): ColorScheme {
    val scheme: (Context) -> ColorScheme = ::dynamicLightColorScheme
    return scheme(context)
}

fun ToastReferenceProbe(context: Context) {
    val toast: (Context, CharSequence, Int) -> Toast = Toast::makeText // expect: MissyNoTextButtonToast
    val show: (Toast) -> Unit = Toast::show // expect: MissyNoTextButtonToast
    show(toast(context, "Saved", Toast.LENGTH_SHORT))
}
