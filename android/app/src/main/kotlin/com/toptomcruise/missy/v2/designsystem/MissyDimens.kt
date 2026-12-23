package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** DESIGN.md §4 eight-step spacing: only 4, 8, 12, 16, 20, 24, 28, 32dp. */
object MissySpacing {
    val x4 = 4.dp
    val x8 = 8.dp
    val x12 = 12.dp
    val x16 = 16.dp
    val x20 = 20.dp
    val x24 = 24.dp
    val x28 = 28.dp
    val x32 = 32.dp

    /** Left and right page gutter. */
    val pageGutter = x16
    val sectionGap = x28
    val cardPadding = x16
    val draftCardPadding = x20

    internal val scale = listOf(x4, x8, x12, x16, x20, x24, x28, x32)
}

/** DESIGN.md §4 corner radii. */
object MissyRadii {
    /** Next-meeting card, conclusion card, panel top edge. */
    val hero = 24.dp
    /** General card, suggestion block, 「其他」 input. */
    val card = 20.dp
    /** Diagnostic cell, small pill fixed corner. */
    val cell = 18.dp
    /** To-do row, question card. */
    val row = 16.dp
    /** DESIGN gives 12~14 for segmented control / inline mail slot without pairing them; both ends are exposed. */
    val compactMin = 12.dp
    val compactMax = 14.dp
    /** Timecode, chip. */
    val chip = 8.dp

    val sheetTop = RoundedCornerShape(topStart = hero, topEnd = hero)
}

/**
 * DESIGN.md §0 視覺工藝：同心圓角＝外圓角－內邊距，最低 4dp。
 * 卡片內貼邊的區塊用它算內圓角，不能沿用卡片自己的半徑。
 */
fun concentricRadius(outer: Dp, padding: Dp): Dp = maxOf(outer - padding, 4.dp)

/** DESIGN.md sizes that are not spacing (touch targets, clearances, sheet parts). */
object MissySizes {
    /** 商機頁 MEDDIC 卡上的小蛇寬（V0 同值）。 */
    val brandHeaderSnakeWidth = 78.dp

    /** §1.1 / §6: every touch target is at least 48dp. */
    val minTouch = 48.dp
    /** §1.1: whole-row tap targets are at least 56dp tall. */
    val rowMinHeight = 56.dp
    /** §4: small pill uses heightIn(min = 36dp) and widens its hit area to 48dp. */
    val smallPillMinHeight = 36.dp
    /** §4: bottom clearance with a bottom action bar. */
    val actionBarClearance = 112.dp
    /** §4: bottom clearance when only the floating Missy entry shows. */
    val entryClearance = 88.dp
    /** §5.5: sheet handle 36×4dp. */
    val sheetHandleWidth = 36.dp
    val sheetHandleHeight = 4.dp
    /** §5.5: dragging the sheet down past 110dp closes it. */
    val sheetDismissDrag = 110.dp
    /** §2.3 brand monogram card size; reused for the skeleton avatar placeholder. */
    val monogramCard = 40.dp
}

/** Stroke widths named in DESIGN.md. */
object MissyBorders {
    /** §3 raised.glass: 1dp white outline. */
    val glass = 1.dp
    /** §1.1 等你 outline, §2.2 evidence outlines: 1.5dp. */
    val emphasis = 1.5.dp
}
