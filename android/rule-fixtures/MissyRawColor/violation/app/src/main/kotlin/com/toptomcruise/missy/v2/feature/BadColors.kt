package com.toptomcruise.missy.v2.feature

import androidx.compose.ui.graphics.Color

val hex = Color(0xFF2F5FD0) // expect: MissyRawColor
val ints = Color(47, 95, 208) // expect: MissyRawColor
val floats = Color(red = 0.2f, green = 0.4f, blue = 0.8f) // expect: MissyRawColor
val named = Color.White // expect: MissyRawColor
val parsed = android.graphics.Color.parseColor("#2F5FD0") // expect: MissyRawColor
val multiline = Color( // expect: MissyRawColor
    0xFF26222F,
)
