package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

object T1Format {
    private val weekdays = listOf("一", "二", "三", "四", "五", "六", "日")

    fun timecode(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000).toInt()
        return String.format(Locale.TAIWAN, "%02d:%02d", total / 60, total % 60)
    }

    fun clock(ms: Long): String {
        val local = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        return String.format(Locale.TAIWAN, "%02d:%02d", local.hour, local.minute)
    }

    fun date(ms: Long): String {
        val local = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        return "${local.monthValue}月${local.dayOfMonth}日（${weekdays[local.dayOfWeek.value - 1]}）"
    }

    /** 更新狀況的來源時間，例如 12月22日（二）15:58；依注入的時區算。 */
    fun dateTime(ms: Long, zone: ZoneId): String {
        val local = Instant.ofEpochMilli(ms).atZone(zone)
        val clock = String.format(Locale.TAIWAN, "%02d:%02d", local.hour, local.minute)
        return "${local.monthValue}月${local.dayOfMonth}日（${weekdays[local.dayOfWeek.value - 1]}）$clock"
    }

    /** 只有日期的字串（YYYY-MM-DD 換算後）不經過時區，直接在畫面上寫當地日期。 */
    fun date(date: java.time.LocalDate): String =
        "${date.monthValue}月${date.dayOfMonth}日（${weekdays[date.dayOfWeek.value - 1]}）"

    /** 不帶星期的日期：快捷日期按鈕與「12月23日早上再提醒你一次」。 */
    fun monthDay(date: java.time.LocalDate): String = "${date.monthValue}月${date.dayOfMonth}日"

    /** 首頁開會時間：今天只寫「今天 09:30」，更早／更晚就加日期，不捏造會議名。 */
    fun started(ms: Long, nowMs: Long = System.currentTimeMillis()): String =
        started(ms, nowMs, ZoneId.systemDefault())

    /** 票 #183：同一套「今天/昨天/日期」規則，時間與跨日判斷共用同一個時區。 */
    fun started(ms: Long, nowMs: Long, zone: ZoneId): String {
        if (ms <= 0) return ""
        val local = Instant.ofEpochMilli(ms).atZone(zone)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val day = local.toLocalDate()
        val time = String.format(Locale.TAIWAN, "%02d:%02d", local.hour, local.minute)
        return when (day) {
            today -> "今天 $time"
            today.minusDays(1) -> "昨天 $time"
            today.plusDays(1) -> "明天 $time"
            else -> "${date(day)} $time"
        }
    }

    fun isToday(ms: Long, nowMs: Long): Boolean =
        Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate() ==
            Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()

    /**
     * 下一場的開始時間＋相對時間。沒到開始時間只寫「N 分鐘後」，到點才寫「現在」；
     * 不拿「現在」假裝還沒開始的會議已經開始。
     */
    fun upcoming(startMs: Long, nowMs: Long): String {
        val start = clock(startMs)
        val remaining = startMs - nowMs
        val relative = when {
            remaining <= 0 -> "現在"
            remaining < 60 * 60_000 -> "${((remaining + 59_999) / 60_000)}${NO_BREAK_SPACE}分鐘後"
            else -> {
                val hours = remaining / (60 * 60_000)
                val minutes = (remaining % (60 * 60_000) + 59_999) / 60_000
                if (minutes > 0) {
                    "${hours}${NO_BREAK_SPACE}小時${minutes}${NO_BREAK_SPACE}分鐘後"
                } else {
                    "${hours}${NO_BREAK_SPACE}小時後"
                }
            }
        }
        return "$start${NO_BREAK_SPACE}·${NO_BREAK_SPACE}$relative"
    }

    /** 稍後什麼時候回來：今天／明天只寫相對日，其他寫日期。 */
    fun snoozeWake(ms: Long, nowMs: Long = System.currentTimeMillis()): String {
        val local = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        val today = Instant.ofEpochMilli(nowMs).atZone(ZoneId.systemDefault()).toLocalDate()
        return when (local.toLocalDate()) {
            today -> "今天 ${clock(ms)}"
            today.plusDays(1) -> "明天 ${clock(ms)}"
            else -> "${date(ms)} ${clock(ms)}"
        }
    }

    fun duration(ms: Long): String {
        val seconds = (ms.coerceAtLeast(0) / 1000).toInt()
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val rest = seconds % 60
        return buildString {
            if (hours > 0) append(numberWithUnit(hours, "小時"))
            if (hours > 0) append(NO_BREAK_SPACE)
            append(numberWithUnit(minutes, "分"))
            append(NO_BREAK_SPACE)
            append(numberWithUnit(rest, "秒"))
        }
    }

    fun durationShort(ms: Long): String {
        val minutes = (ms.coerceAtLeast(0) / 60_000).toInt()
        return numberWithUnit(minutes, "分鐘")
    }

    fun size(bytes: Long): String = when {
        bytes >= 1024 * 1024 -> String.format(Locale.TAIWAN, "%.1f MB", bytes / 1048576.0)
        else -> numberWithUnit(maxOf(1, (bytes / 1024).toInt()), "KB")
    }

    fun timer(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000).toInt()
        val hours = total / 3600
        val minutes = (total % 3600) / 60
        val seconds = total % 60
        return if (hours > 0) {
            String.format(Locale.TAIWAN, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.TAIWAN, "%02d:%02d", minutes, seconds)
        }
    }

    fun range(startMs: Long, endMs: Long): String = "${timecode(startMs)}–${timecode(endMs)}"
}

internal fun dueLabelOf(dueDate: String?): String {
    if (dueDate.isNullOrBlank()) return "期限待確認"
    val datePart = dueDate.substringBefore('T')
    val date = runCatching { LocalDate.parse(datePart) }.getOrNull() ?: return dueDate
    val timePart = dueDate.substringAfter('T', "").take(5)
    return if (timePart.isBlank()) T1Format.date(date) else "${T1Format.date(date)} $timePart"
}

internal fun toRejection(rejection: MutationRejection): MutationRejectionUi = when (rejection) {
    MutationRejection.VERSION_CONFLICT -> MutationRejectionUi.VERSION_CONFLICT
    MutationRejection.INVALID_INPUT -> MutationRejectionUi.INVALID_INPUT
    MutationRejection.NOT_FOUND -> MutationRejectionUi.NOT_FOUND
    MutationRejection.FORBIDDEN -> MutationRejectionUi.FORBIDDEN
    MutationRejection.QUOTA -> MutationRejectionUi.QUOTA
    else -> MutationRejectionUi.OTHER
}
