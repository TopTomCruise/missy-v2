package com.toptomcruise.missy.v2.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/** A function reference is fine when it points at the fixed scheme builder. */
val fixedScheme: (Color) -> ColorScheme = ::lightColorScheme
