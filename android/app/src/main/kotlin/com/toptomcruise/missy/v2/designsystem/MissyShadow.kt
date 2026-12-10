package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * DESIGN.md §4: the whole app has shadows in exactly four places; checkRules `ds-shadow-sites` keeps every other
 * `.shadow(` / `shadowElevation =` out of feature code. Elevations are not given in DESIGN.md and carry v0's values
 * (DecisionDeck.kt:754, MissyScreens.kt:3051, MissyAssistantPanel.kt:300); the bottom sheet keeps the M3 sheet's own.
 */
enum class MissyShadowSite(internal val elevation: Dp, internal val tint: () -> Color) {
    NextMeetingCard(8.dp, { MissyColors.textPrimary }),
    DecisionDeckFront(10.dp, { MissyColors.textPrimary }),
    BottomSheet(0.dp, { MissyColors.textPrimary }),
    MissyEntry(8.dp, { MissyColors.missy }),
}

fun Modifier.missyShadow(site: MissyShadowSite, shape: Shape): Modifier =
    if (site.elevation == 0.dp) this
    else shadow(site.elevation, shape, clip = false, ambientColor = site.tint(), spotColor = site.tint())
