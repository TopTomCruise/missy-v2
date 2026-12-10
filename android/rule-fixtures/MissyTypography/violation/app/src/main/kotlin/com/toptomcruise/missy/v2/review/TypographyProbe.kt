package com.toptomcruise.missy.v2.review

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

@Composable
fun TypographyProbe(minutes: Int) {
    Text("$minutes 分鐘") // expect: MissyTypography
    Text("出席·下一步") // expect: MissyTypography
    Text("待命 30 min") // expect: MissyTypography
}
