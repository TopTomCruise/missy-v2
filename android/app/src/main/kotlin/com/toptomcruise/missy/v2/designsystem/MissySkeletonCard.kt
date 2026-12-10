package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp

/**
 * DESIGN.md §5.5 loading placeholder: a static raised.glass card (1dp white outline, §3) with sunken bars. It never
 * animates (checkRules `ds-no-shimmer`). Bar heights 14/22dp and the 8dp bar corner follow the approved mock
 * `.skel-bar`; [contentDescription] is what TalkBack reads instead of the bars.
 */
@Composable
fun MissySkeletonCard(
    contentDescription: String,
    modifier: Modifier = Modifier,
    lines: Int = 2,
) {
    val shape = RoundedCornerShape(MissyRadii.card)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MissyColors.raisedGlass, shape)
            .border(MissyBorders.glass, MissyColors.raised, shape)
            .clearAndSetSemantics { this.contentDescription = contentDescription }
            .padding(MissySpacing.cardPadding),
        verticalArrangement = Arrangement.spacedBy(MissySpacing.x12),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(MissySpacing.x12)) {
            Box(Modifier.size(MissySizes.monogramCard).background(MissyColors.sunken, CircleShape))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
                SkeletonBar(height = 22.dp, fraction = 0.7f)
                SkeletonBar(height = 14.dp, fraction = 0.4f)
            }
        }
        repeat(lines) { index ->
            SkeletonBar(height = 14.dp, fraction = if (index == lines - 1) 0.6f else 1f)
        }
    }
}

@Composable
private fun SkeletonBar(height: androidx.compose.ui.unit.Dp, fraction: Float) {
    Box(
        Modifier
            .fillMaxWidth(fraction)
            .height(height)
            .background(MissyColors.sunken, RoundedCornerShape(MissyRadii.chip)),
    )
}

@MissyPreviews
@Composable
private fun MissySkeletonCardPreview() = PreviewCanvas {
    MissySkeletonCard(contentDescription = "載入中")
}
