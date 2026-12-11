package com.toptomcruise.missy.v2.data.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SegmentPlanTest {
    @Test
    fun `48 分 12 秒切成 5 段`() {
        val total = 48 * 60_000L + 12_000
        val segments = SegmentPlan.boundaries(total)
        assertEquals(5, segments.size)
        assertEquals(0L, segments.first().first)
        assertEquals(SegmentPlan.SEGMENT_MS - 1, segments.first().last)
        assertEquals(total - 1, segments.last().last)
        assertTrue(segments.all { it.last - it.first + 1 <= SegmentPlan.SEGMENT_MS })
    }

    @Test
    fun `整 10 分鐘不多出空段`() {
        assertEquals(1, SegmentPlan.boundaries(SegmentPlan.SEGMENT_MS).size)
        assertEquals(2, SegmentPlan.boundaries(SegmentPlan.SEGMENT_MS + 1).size)
        assertEquals(SegmentPlan.SEGMENT_MS, SegmentPlan.boundaries(SegmentPlan.SEGMENT_MS + 1).last().first)
    }

    @Test
    fun `沒有錄到音就不建段`() {
        assertEquals(emptyList<LongRange>(), SegmentPlan.boundaries(0))
        assertEquals(emptyList<LongRange>(), SegmentPlan.boundaries(-1))
    }

    @Test
    fun `切點落在下一段`() {
        assertEquals(0, SegmentPlan.indexOf(0))
        assertEquals(0, SegmentPlan.indexOf(SegmentPlan.SEGMENT_MS - 1))
        assertEquals(1, SegmentPlan.indexOf(SegmentPlan.SEGMENT_MS))
    }
}
