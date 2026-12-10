package com.toptomcruise.missy.v2.designsystem

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class PillSpecProbeTest {
    @Test
    fun mainPillKeepsCapsuleWhenContentGrows() {
        val size = Size(240f, 72f)
        val density = Density(1f)
        val capsule = CircleShape.createOutline(size, LayoutDirection.Ltr, density) as Outline.Rounded
        val current = RoundedCornerShape(PillSize.Large.corner)
            .createOutline(size, LayoutDirection.Ltr, density) as Outline.Rounded
        assertEquals(capsule.roundRect.topLeftCornerRadius.x, current.roundRect.topLeftCornerRadius.x)
    }
}
