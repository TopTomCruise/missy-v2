package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * DESIGN.md §4 twelve-step type scale (size/line-height weight). System font only, always `sp` so the
 * system font scale applies; every step turns on tabular numerals ("數字必開 tnum").
 */
object MissyType {
    val displayTimer = style(84.sp, 88.sp, FontWeight.Medium)
    val displayCount = style(42.sp, 50.sp, FontWeight.Black)
    val displayScore = style(32.sp, 36.sp, FontWeight.Black)
    val titlePage = style(28.sp, 36.sp, FontWeight.Medium)
    val titleEntity = style(26.sp, 34.sp, FontWeight.Medium)
    val titleCard = style(23.sp, 30.sp, FontWeight.Medium)
    val titleSection = style(18.sp, 26.sp, FontWeight.SemiBold)
    val titleRow = style(16.sp, 24.sp, FontWeight.Medium)
    val body = style(16.sp, 24.sp, FontWeight.Normal)
    /** `body` on draft cards: 16/28. */
    val bodyDraft = style(16.sp, 28.sp, FontWeight.Normal)
    val meta = style(14.sp, 21.sp, FontWeight.Normal)
    /** Short labels only, never sentences. */
    val label = style(13.sp, 18.sp, FontWeight.Bold)
    /** Short labels only, never sentences. */
    val micro = style(12.sp, 16.sp, FontWeight.Bold)

    /** The twelve DESIGN steps in spec order (bodyDraft is a line-height variant of `body`). */
    internal val scale: List<Pair<String, TextStyle>> = listOf(
        "display.timer" to displayTimer,
        "display.count" to displayCount,
        "display.score" to displayScore,
        "title.page" to titlePage,
        "title.entity" to titleEntity,
        "title.card" to titleCard,
        "title.section" to titleSection,
        "title.row" to titleRow,
        "body" to body,
        "meta" to meta,
        "label" to label,
        "micro" to micro,
    )

    private fun style(size: TextUnit, lineHeight: TextUnit, weight: FontWeight) = TextStyle(
        fontSize = size,
        lineHeight = lineHeight,
        fontWeight = weight,
        fontFeatureSettings = "tnum",
    )
}
