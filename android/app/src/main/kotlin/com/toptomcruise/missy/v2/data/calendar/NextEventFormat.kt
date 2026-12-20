package com.toptomcruise.missy.v2.data.calendar

import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** 首頁下一場卡片只讀這幾組字；全部用資料層同一份時鐘與時區算好，畫面不自己換時區。 */
internal object NextEventFormat {
    private const val NBSP = '\u00A0'

    fun startClock(startMs: Long, zone: ZoneId): String {
        val local = Instant.ofEpochMilli(startMs).atZone(zone)
        return String.format(Locale.TAIWAN, "%02d:%02d", local.hour, local.minute)
    }

    fun timeLabel(startMs: Long, endMs: Long, zone: ZoneId): String =
        "${startClock(startMs, zone)}–${startClock(endMs, zone)}"

    /** 與示意稿一致：以分鐘為單位；到點或進行中都寫「現在」。 */
    fun countdown(startMs: Long, nowMs: Long): String {
        val minutes = Math.floorDiv(startMs, 60_000L) - Math.floorDiv(nowMs, 60_000L)
        return when {
            minutes <= 0 -> "現在"
            minutes < 60 -> "還有 $minutes${NBSP}分鐘"
            else -> {
                val hours = minutes / 60
                val rest = minutes % 60
                if (rest == 0L) "還有 $hours${NBSP}小時" else "還有 $hours${NBSP}小時 $rest${NBSP}分鐘"
            }
        }
    }
}
