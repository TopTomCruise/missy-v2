package com.toptomcruise.missy.v2.designsystem

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp

/** Solid ink pill: at most one per viewport (DESIGN.md §1 rule 5). */
@Composable
fun PrimaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Boolean = false,
) = PillButton(text, onClick, modifier, PillTone.Primary, PillSize.Large, enabled, fill)

/** Outlined pill: raised fill with a border.strong outline (DESIGN.md §3 border.strong 次要鈕外框). */
@Composable
fun SecondaryPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fill: Boolean = false,
) = PillButton(text, onClick, modifier, PillTone.Secondary, PillSize.Large, enabled, fill)

/**
 * DESIGN.md §4 small pill: heightIn(min = 36dp), fixed 18dp corner so wrapped labels stay inside the outline, and a
 * 48dp hit area around it. [filled] is the ink confirm variant used by [MissyAlertDialog].
 */
@Composable
fun SmallPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    fill: Boolean = false,
) = PillButton(
    text, onClick, modifier,
    if (filled) PillTone.Primary else PillTone.Secondary,
    PillSize.Small, enabled, fill,
)

internal enum class PillTone { Primary, Secondary }

internal enum class PillSize(val minHeight: Dp, val corner: CornerSize, val horizontal: Dp, val vertical: Dp) {
    /** Main and secondary pills are full capsules (DESIGN.md §4 全膠囊): 50% of the actual height, however tall. */
    Large(MissySizes.minTouch, CornerSize(percent = 50), MissySpacing.x20, MissySpacing.x12),
    /** Small pills keep the fixed 18dp corner (DESIGN.md §4) so wrapped labels stay inside the outline. */
    Small(MissySizes.smallPillMinHeight, CornerSize(MissyRadii.cell), MissySpacing.x12, MissySpacing.x8),
}

/** DESIGN.md §6: press 0.97 over 160ms. */
private const val PRESS_SCALE = 0.97f
private const val PRESS_MILLIS = 160

@Composable
internal fun PillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier,
    tone: PillTone,
    size: PillSize,
    enabled: Boolean,
    fill: Boolean,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled) PRESS_SCALE else 1f,
        animationSpec = tween(PRESS_MILLIS),
        label = "pillPress",
    )
    val shape = RoundedCornerShape(size.corner)
    val (container, content) = when {
        !enabled -> MissyColors.sunken to MissyColors.textSecondary
        tone == PillTone.Primary -> MissyColors.textPrimary to MissyColors.textInverse
        else -> MissyColors.raised to MissyColors.textPrimary
    }
    // The outer box is the 48dp hit area; the visible pill may be shorter (small pill) but never the target.
    Box(
        modifier = modifier
            .heightIn(min = MissySizes.minTouch)
            .widthIn(min = MissySizes.minTouch)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .then(if (fill) Modifier.fillMaxWidth() else Modifier)
                .heightIn(min = size.minHeight)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(shape)
                .background(container, shape)
                .then(
                    if (enabled && tone == PillTone.Secondary) {
                        Modifier.border(MissyBorders.emphasis, MissyColors.borderStrong, shape)
                    } else {
                        Modifier
                    },
                )
                .indication(interaction, ripple())
                .padding(horizontal = size.horizontal, vertical = size.vertical),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = noOrphan(text),
                style = if (size == PillSize.Large) MissyType.titleRow else MissyType.label,
                color = content,
                textAlign = TextAlign.Center,
                modifier = if (fill) Modifier.fillMaxWidth() else Modifier,
            )
        }
    }
}

@MissyPreviews
@Composable
private fun PillButtonsPreview() = PreviewCanvas {
    Column(verticalArrangement = Arrangement.spacedBy(MissySpacing.x8)) {
        PrimaryPillButton("逐項處理（3\u00A0項）", onClick = {}, fill = true)
        SecondaryPillButton("稍後再看", onClick = {})
        SecondaryPillButton("無法使用", onClick = {}, enabled = false)
        SmallPillButton("其他", onClick = {})
        SmallPillButton("確認", onClick = {}, filled = true)
        SmallPillButton("和山嵐確認提案\u2060／報價的寄送時間", onClick = {})
    }
}
