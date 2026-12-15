package com.toptomcruise.missy.v2.ui

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/** 快捷日期的一個選項：名稱（明天／這週五／下週一／下週五）與實際日期。 */
data class DueQuickDate(val name: String, val date: LocalDate) {
    /** 按鈕與送出的字都帶日期，例如「這週五（12月18日）」。 */
    val label: String get() = "$name（${T1Format.monthDay(date)}）"
}

/**
 * 改期限的三個快捷日期：由手機照今天算，依序取明天、這週五、下週一、下週五；
 * 一週從星期一開始；去掉重複的、今天以前（含今天）的與跟目前期限同一天，留前三個。
 */
object DueQuickDates {
    fun options(today: LocalDate, currentDue: LocalDate?): List<DueQuickDate> {
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        return listOf(
            DueQuickDate("明天", today.plusDays(1)),
            DueQuickDate("這週五", monday.plusDays(4)),
            DueQuickDate("下週一", monday.plusDays(7)),
            DueQuickDate("下週五", monday.plusDays(11)),
        )
            .filter { it.date.isAfter(today) && it.date != currentDue }
            .distinctBy { it.date }
            .take(3)
    }
}
