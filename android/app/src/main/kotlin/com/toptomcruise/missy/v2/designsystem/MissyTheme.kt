package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable

/**
 * Fixed semantic palette (DESIGN.md §1.1 rule 2): Material You dynamic colour is never applied
 * (checkRules `ds-no-dynamic-color`). surfaceTint equals surface so M3 tonal elevation never tints (§4).
 */
internal val missyColorScheme = lightColorScheme(
    primary = MissyColors.textPrimary,
    onPrimary = MissyColors.textInverse,
    secondary = MissyColors.pen,
    onSecondary = MissyColors.textInverse,
    tertiary = MissyColors.now,
    background = MissyColors.canvas,
    onBackground = MissyColors.textPrimary,
    surface = MissyColors.raised,
    onSurface = MissyColors.textPrimary,
    surfaceVariant = MissyColors.sunken,
    onSurfaceVariant = MissyColors.textSecondary,
    surfaceTint = MissyColors.raised,
    inverseSurface = MissyColors.textPrimary,
    inverseOnSurface = MissyColors.textInverse,
    outline = MissyColors.borderUi,
    outlineVariant = MissyColors.borderSubtle,
    error = MissyColors.record,
    onError = MissyColors.textInverse,
    scrim = MissyColors.scrim,
)

private val missyTypography = Typography(
    displayLarge = MissyType.displayTimer,
    displayMedium = MissyType.displayCount,
    displaySmall = MissyType.displayScore,
    headlineLarge = MissyType.titlePage,
    headlineMedium = MissyType.titleEntity,
    headlineSmall = MissyType.titleCard,
    titleLarge = MissyType.titleSection,
    titleMedium = MissyType.titleRow,
    bodyLarge = MissyType.body,
    bodyMedium = MissyType.meta,
    labelLarge = MissyType.label,
    labelSmall = MissyType.micro,
)

private val missyShapes = Shapes(
    extraSmall = RoundedCornerShape(MissyRadii.chip),
    small = RoundedCornerShape(MissyRadii.compactMin),
    medium = RoundedCornerShape(MissyRadii.row),
    large = RoundedCornerShape(MissyRadii.card),
    extraLarge = RoundedCornerShape(MissyRadii.hero),
)

@Composable
fun MissyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = missyColorScheme, typography = missyTypography, shapes = missyShapes, content = content)
}
