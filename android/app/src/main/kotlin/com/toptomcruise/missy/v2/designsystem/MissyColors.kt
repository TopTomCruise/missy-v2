package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.graphics.Color

/**
 * DESIGN.md §3 colour tokens. This is the only file allowed to spell a colour literal (checkRules `ds-raw-color`).
 * Alpha tokens: 80% → 0xCC, 72% → 0xB8, 92% → 0xEB, 36% → 0x5C (round(p × 255)).
 */
object MissyColors {
    val canvas = Color(0xFFE9EBEC)
    val raised = Color(0xFFFFFFFF)
    /** 80% #FFFFFF with a 1dp white outline ([MissyBorders.glass]). */
    val raisedGlass = Color(0xCCFFFFFF)
    /** 72% #FFFFFF, blur 10; bottom navigation only. */
    val navGlass = Color(0xB8FFFFFF)
    /** 92% #FFFFFF when blur is unavailable. */
    val navGlassFallback = Color(0xEBFFFFFF)
    /** Never carries pen text (4.44:1). */
    val sunken = Color(0xFFE0E3E4)
    val borderSubtle = Color(0xFFE2E5E6)
    val borderStrong = Color(0xFFD3D7D9)
    val borderUi = Color(0xFF7D7C82)
    val textPrimary = Color(0xFF26222F)
    /** Never on the sky gradient (dusk 3.84:1). */
    val textSecondary = Color(0xFF595D61)
    val textInverse = Color(0xFFFFFFFF)
    /** Icons and chevrons only, never text (checkRules `ds-icon-muted-text`). */
    val iconMuted = Color(0xFF7D7C82)
    val pen = Color(0xFF2F5FD0)
    val penTint = Color(0xFFE8EEFC)
    val highlighter = Color(0xFFEBB800)
    val highlighterTint = Color(0xFFFFF4C2)
    val highlighterText = Color(0xFF735600)
    val done = Color(0xFF237A49)
    val doneTint = Color(0xFFE6F3EC)
    val now = Color(0xFFEC5216)
    val nowText = Color(0xFFB23C0B)
    val nowTint = Color(0xFFFFEDE5)
    val record = Color(0xFFD42F25)
    val brand1Ink = Color(0xFF8A5426)
    val brand1Tint = Color(0xFFF6E9DC)
    val brand2Ink = Color(0xFF3B7354)
    val brand2Tint = Color(0xFFE3F0E8)
    val brand3Ink = Color(0xFF9A3F2E)
    val brand3Tint = Color(0xFFF5E3DF)
    /** Missy herself; never text or a lone status signal. */
    val missy = Color(0xFFA39DBC)
    val missyTint = Color(0xFFE9E6F0)
    val missyGlow = Color(0xFFCFC8E6)
    /** Cheeks only. */
    val missyBlush = Color(0xFFF4B9C1)
    val stack1 = Color(0xFFF4F5F6)
    val stack2 = Color(0xFFEEF0F1)
    /** 36% #26222F under bottom sheets. */
    val scrim = Color(0x5C26222F)
    val skyDayStart = Color(0xFFE3DDF2)
    val skyDayEnd = Color(0xFFEFE3EA)
    val skyDuskStart = Color(0xFFC9C0E4)
    val skyDuskEnd = Color(0xFFE2CBD9)
}

/** DESIGN.md §3 `RecordingColors`: a local dim mode for recording and live prompting, not a global dark theme. */
object RecordingColors {
    val background = Color(0xFF121215)
    val textPrimary = Color(0xFFF4F4F5)
    val textSecondary = Color(0xFFA1A1A8)
    val record = Color(0xFFFF453A)
    /** Recording red at 16% (0x29). */
    val recordTint = Color(0x29FF453A)
    val track = Color(0xFF2A2A30)
    val secondaryButton = Color(0xFF1E1E23)
    val secondaryBorder = Color(0xFF34343B)
    val stopButton = Color(0xFFF4F4F5)
}

/** Every §3 token keyed by its DESIGN.md name; the token test checks both directions against the spec table. */
internal val missyColorTokens: Map<String, Color> = mapOf(
    "canvas" to MissyColors.canvas,
    "raised" to MissyColors.raised,
    "raised.glass" to MissyColors.raisedGlass,
    "nav.glass" to MissyColors.navGlass,
    "nav.glassFallback" to MissyColors.navGlassFallback,
    "sunken" to MissyColors.sunken,
    "border.subtle" to MissyColors.borderSubtle,
    "border.strong" to MissyColors.borderStrong,
    "border.ui" to MissyColors.borderUi,
    "text.primary" to MissyColors.textPrimary,
    "text.secondary" to MissyColors.textSecondary,
    "text.inverse" to MissyColors.textInverse,
    "icon.muted" to MissyColors.iconMuted,
    "pen" to MissyColors.pen,
    "pen.tint" to MissyColors.penTint,
    "highlighter" to MissyColors.highlighter,
    "highlighter.tint" to MissyColors.highlighterTint,
    "highlighter.text" to MissyColors.highlighterText,
    "done" to MissyColors.done,
    "done.tint" to MissyColors.doneTint,
    "now" to MissyColors.now,
    "now.text" to MissyColors.nowText,
    "now.tint" to MissyColors.nowTint,
    "record" to MissyColors.record,
    "brand.1.ink" to MissyColors.brand1Ink,
    "brand.1.tint" to MissyColors.brand1Tint,
    "brand.2.ink" to MissyColors.brand2Ink,
    "brand.2.tint" to MissyColors.brand2Tint,
    "brand.3.ink" to MissyColors.brand3Ink,
    "brand.3.tint" to MissyColors.brand3Tint,
    "missy" to MissyColors.missy,
    "missy.tint" to MissyColors.missyTint,
    "missy.glow" to MissyColors.missyGlow,
    "missy.blush" to MissyColors.missyBlush,
    "stack.1" to MissyColors.stack1,
    "stack.2" to MissyColors.stack2,
    "scrim" to MissyColors.scrim,
    "sky.day.start" to MissyColors.skyDayStart,
    "sky.day.end" to MissyColors.skyDayEnd,
    "sky.dusk.start" to MissyColors.skyDuskStart,
    "sky.dusk.end" to MissyColors.skyDuskEnd,
)

internal val recordingColorTokens: Map<String, Color> = mapOf(
    "background" to RecordingColors.background,
    "textPrimary" to RecordingColors.textPrimary,
    "textSecondary" to RecordingColors.textSecondary,
    "record" to RecordingColors.record,
    "recordTint" to RecordingColors.recordTint,
    "track" to RecordingColors.track,
    "secondaryButton" to RecordingColors.secondaryButton,
    "secondaryBorder" to RecordingColors.secondaryBorder,
    "stopButton" to RecordingColors.stopButton,
)
