package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * DESIGN.md §2.1 時間軸一列，整段搬自 V0 `ui/V2Components.kt` 的 `TimeSpineRow`。
 * 目前只有階段紀錄在用（墨色節點、直線）；往來時間軸（#396）再補波浪、相隔天數與其他節點。
 * 150% 以上字級時間欄移到內容上方。
 */
@Composable
fun TimeSpineRow(
    label: String,
    first: Boolean,
    last: Boolean,
    labelWidth: Dp = 48.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val largeText = LocalDensity.current.fontScale >= 1.5f
    val density = LocalDensity.current
    val labelMeasurer = rememberTextMeasurer()
    // 寬一點的時間欄（日期）跟著字級長大；預設 48dp 不動。
    val labelColumnWidth = if (labelWidth == 48.dp) {
        labelWidth
    } else {
        val measured = with(density) {
            labelMeasurer.measure(AnnotatedString(label), style = MissyType.label).size.width.toDp()
        }
        maxOf(labelWidth, measured)
    }
    val nodeY = 20.dp
    Row(
        modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!largeText) {
            Column(
                modifier = Modifier.width(labelColumnWidth).fillMaxHeight().padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.End,
            ) {
                Text(text = label, style = MissyType.label, color = MissyColors.textSecondary, textAlign = TextAlign.End)
            }
        }
        Canvas(Modifier.width(28.dp).fillMaxHeight()) {
            val x = size.width / 2
            val y = nodeY.toPx()
            drawLine(
                color = MissyColors.borderStrong,
                start = Offset(x, if (first) y else 0f),
                end = Offset(x, if (last) y else size.height),
                strokeWidth = 2.dp.toPx(),
            )
            drawCircle(MissyColors.textPrimary, 7.dp.toPx(), Offset(x, y))
        }
        Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (largeText) {
                Text(text = label, style = MissyType.label, color = MissyColors.textSecondary)
            }
            content()
        }
    }
}
