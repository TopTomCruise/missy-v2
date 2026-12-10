package com.toptomcruise.missy.v2.feature

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme as wallpaper
import androidx.compose.runtime.Composable

@Composable
fun BadTheme(context: Context, dark: Boolean) {
    val scheme = if (dark) {
        dynamicDarkColorScheme(context) // expect: MissyNoDynamicColor
    } else {
        wallpaper(context) // expect: MissyNoDynamicColor
    }
    MaterialTheme(colorScheme = scheme) { }
}
