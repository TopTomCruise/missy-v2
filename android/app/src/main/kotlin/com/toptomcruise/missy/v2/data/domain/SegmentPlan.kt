package com.toptomcruise.missy.v2.data.domain

/**
 * 每 10 分鐘一段（recording.proto 的 segment_count 註解：48 分 12 秒＝5 段）。
 * 切點只由累計錄音時間決定，與檔案大小、麥克風緩衝無關，重跑同一場得到同一組段落。
 */
object SegmentPlan {
    const val SEGMENT_MS = 10 * 60_000L

    /** 回傳 [0, totalMs) 的段落範圍，左閉右開；最後一段不補到整 10 分鐘。 */
    fun boundaries(totalMs: Long): List<LongRange> {
        if (totalMs <= 0) return emptyList()
        val result = ArrayList<LongRange>((totalMs / SEGMENT_MS).toInt() + 1)
        var start = 0L
        while (start < totalMs) {
            val end = minOf(start + SEGMENT_MS, totalMs)
            result += start until end
            start = end
        }
        return result
    }

    /** 第幾段（0 起算）；正好落在切點時屬於下一段。 */
    fun indexOf(elapsedMs: Long): Int = (elapsedMs.coerceAtLeast(0) / SEGMENT_MS).toInt()
}
