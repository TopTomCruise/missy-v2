package com.toptomcruise.missy.v2.feature

val hex = Color(0xFF2F5FD0) // expect: ds-raw-color
val ints = Color(47, 95, 208) // expect: ds-raw-color
val floats = Color(red = 0.2f, green = 0.4f, blue = 0.8f) // expect: ds-raw-color
val named = Color.White // expect: ds-raw-color
val parsed = android.graphics.Color.parseColor("#2F5FD0") // expect: ds-raw-color
val multiline = Color( // expect: ds-raw-color
    0xFF26222F,
)
