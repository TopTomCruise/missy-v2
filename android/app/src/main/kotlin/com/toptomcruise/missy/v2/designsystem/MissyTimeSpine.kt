package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/** 時間軸節點；V0 `SpineNode` 只留 V2 用得到的三種。 */
enum class SpineNode { DONE, FUTURE, OTHER }

/**
 * DESIGN.md §2.1 時間軸一列，整段搬自 V0 `ui/V2Components.kt` 的 `TimeSpineRow`。
 * 階段紀錄走直線墨色節點；往來時間軸（#396）走波浪、帶相隔天數。
 * 150% 以上字級時間欄移到內容上方。
 */
@Composable
fun TimeSpineRow(
    label: String,
    first: Boolean,
    last: Boolean,
    modifier: Modifier = Modifier,
    labelWidth: Dp = 48.dp,
    node: SpineNode = SpineNode.OTHER,
    onClick: (() -> Unit)? = null,
    /** DESIGN §2.6：往來時間線畫小蛇 m 形雙拱波浪，不是 §2.1 的直線。 */
    wave: Boolean = false,
    /** 這個節點與下一個相隔「N 天」，寫在下半段旁。 */
    gapBelow: String? = null,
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
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        if (!largeText) {
            Column(
                modifier = Modifier.width(labelColumnWidth).fillMaxHeight().padding(top = 8.dp, bottom = 4.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = label, style = MissyType.label, color = MissyColors.textSecondary, textAlign = TextAlign.End)
                if (gapBelow != null) Text(gapBelow, style = MissyType.micro, color = MissyColors.textSecondary)
            }
        }
        Canvas(Modifier.width(28.dp).fillMaxHeight()) {
            val x = size.width / 2
            val y = nodeY.toPx()
            if (wave) {
                val gap = 9.dp.toPx()
                if (!first) drawSnakeWaveVertical(x, 0f, y - gap, MissyColors.borderStrong)
                if (!last) drawSnakeWaveVertical(x, y + gap, size.height, MissyColors.borderStrong)
            } else {
                drawLine(
                    color = MissyColors.borderStrong,
                    start = Offset(x, if (first) y else 0f),
                    end = Offset(x, if (last) y else size.height),
                    strokeWidth = 2.dp.toPx(),
                )
            }
            when (node) {
                SpineNode.DONE -> drawCircle(MissyColors.done, 7.dp.toPx(), Offset(x, y))
                SpineNode.OTHER -> drawCircle(MissyColors.textPrimary, 7.dp.toPx(), Offset(x, y))
                SpineNode.FUTURE -> {
                    drawCircle(MissyColors.canvas, 7.dp.toPx(), Offset(x, y))
                    drawCircle(MissyColors.borderStrong, 7.dp.toPx(), Offset(x, y), style = Stroke(2.dp.toPx()))
                }
            }
        }
        Column(modifier = Modifier.weight(1f).padding(vertical = 8.dp)) {
            if (largeText) {
                Text(text = label, style = MissyType.label, color = MissyColors.textSecondary)
            }
            content()
            if (largeText && gapBelow != null) {
                Text(gapBelow, style = MissyType.micro, color = MissyColors.textSecondary)
            }
        }
    }
}

/**
 * 整段搬自 V0 `ui/MissyV6Components.kt` 的 `drawSnakeWaveVertical`（振幅 4、週期 24、寬 2）。
 * 節點兩側留 4dp 平直段。虛線是給未來節點的，V2 目前沒有，沒搬。
 */
internal fun DrawScope.drawSnakeWaveVertical(centerX: Float, startY: Float, endY: Float, color: Color) {
    val span = endY - startY
    if (span <= 2f) return
    val amp = 4.dp.toPx()
    val period = 24.dp.toPx()
    val flat = minOf(4.dp.toPx(), span / 3f)
    val waveStart = startY + flat
    val waveEnd = endY - flat
    val path = Path().apply {
        moveTo(centerX, startY)
        lineTo(centerX, waveStart)
        if (waveEnd > waveStart + 4f) {
            val steps = maxOf(8, ((waveEnd - waveStart) / 3f).toInt())
            val waveLen = waveEnd - waveStart
            for (i in 1..steps) {
                val t = i.toFloat() / steps
                val y = waveStart + waveLen * t
                // 兩端振幅收到 0，進出節點才對得齊中線。
                val edge = sin(PI * t).toFloat().coerceIn(0f, 1f)
                val wave = sin(2.0 * PI * (y - waveStart) / period).toFloat()
                lineTo(centerX + amp * wave * minOf(1f, edge * 3f), y)
            }
        }
        lineTo(centerX, endY)
    }
    drawPath(path = path, color = color, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}
