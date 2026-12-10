package com.toptomcruise.missy.v2.feature

import androidx.compose.ui.graphics.Color

// Color(0xFF000000) in a comment is not a colour.
val clear = Color.Transparent
val unset = Color.Unspecified
fun faded(token: Color) = token.copy(alpha = 0.5f)
