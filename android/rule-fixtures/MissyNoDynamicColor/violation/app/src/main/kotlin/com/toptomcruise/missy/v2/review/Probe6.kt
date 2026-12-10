package com.toptomcruise.missy.v2.review

import android.content.Context
import androidx.compose.material3.*

fun wallpaperPalette(context: Context): ColorScheme {
    lateinit var result: ColorScheme
    val probe = "${"/*"}${run { result = dynamicLightColorScheme(context) }}" // */ // expect: MissyNoDynamicColor
    return result
}
