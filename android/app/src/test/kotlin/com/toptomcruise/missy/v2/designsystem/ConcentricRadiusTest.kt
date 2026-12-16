package com.toptomcruise.missy.v2.designsystem

import androidx.compose.ui.unit.dp
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

/** DESIGN.md §0 視覺工藝：同心圓角＝外圓角－內邊距，最低 4dp。 */
class ConcentricRadiusTest {
    @Test
    fun `inner radius is outer minus padding`() {
        assertEquals(8f, concentricRadius(24.dp, MissySpacing.x16).value)
        assertEquals(4f, concentricRadius(20.dp, MissySpacing.x16).value)
        assertEquals(10f, concentricRadius(14.dp, MissySpacing.x4).value)
        assertEquals(12f, concentricRadius(24.dp, MissySpacing.x12).value)
    }

    @Test
    fun `zero padding keeps the outer radius`() {
        assertEquals(20f, concentricRadius(20.dp, 0.dp).value)
    }

    @Test
    fun `inner radius never drops below 4dp`() {
        assertEquals(4f, concentricRadius(24.dp, MissySpacing.x20).value)
        assertEquals(4f, concentricRadius(16.dp, MissySpacing.x16).value)
        assertEquals(4f, concentricRadius(12.dp, MissySpacing.x20).value)
        assertEquals(4f, concentricRadius(8.dp, MissySpacing.x32).value)
        assertEquals(4f, concentricRadius(0.dp, 0.dp).value)
    }
}
