package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.graphics.toArgb
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

class IndependentAuditTest {
    @Test
    fun semanticPenColour() {
        assertEquals(0xFF2F5FD0.toInt(), MissyColors.pen.toArgb())
    }

    @Test
    fun semanticDoneColour() {
        assertEquals(0xFF237A49.toInt(), MissyColors.done.toArgb())
    }

    @Test
    fun joinsTwoTailCharacters() {
        assertEquals("先做\u2060完", noOrphan("先做完"))
    }

    @Test
    fun joinsNumberAndUnit() {
        assertEquals("30\u00A0分鐘", numberWithUnit(30, "分鐘"))
    }
}
