package com.toptomcruise.missy.v2.designsystem

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

private const val NBSP = '\u00A0'

@Composable
fun TypographyInside(minutes: Int, place: String) {
    Text("$minutes\u00A0分鐘")
    Text("出席\u00A0·\u00A0下一步")
    Text("待命 30\u00A0min")
    Text("$place$NBSP·${NBSP}下一步")
    Text("·")
    Text("第 " + minutes + "\u00A0項")
}
