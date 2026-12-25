package com.toptomcruise.missy.v2.data.brandimport

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs

/** 原文裡的一個日期寫法；`date` null＝長得像日期但沒有那一天（2/30）。 */
private class DateToken(val range: IntRange, val date: LocalDate?)

/** 西元或民國年。 */
private val DATED = Regex("(?<!\\d)((?:19|20)\\d\\d|1[01]\\d) ?[\\-/.年] ?(1[0-2]|0?[1-9]) ?[\\-/.月] ?(3[01]|[12]\\d|0?[1-9])[日號]?(?!\\d)")
private val COMPACT = Regex("(?<!\\d)(20\\d\\d)(0[1-9]|1[0-2])(0[1-9]|[12]\\d|3[01])(?!\\d)")

/** 沒寫年份的只認「11/28」「11月28日」；「3-5」「3.5」多半不是日期。 */
private val YEARLESS = Regex("(?<![\\d/.])(1[0-2]|0?[1-9])(?:/(3[01]|[12]\\d|0?[1-9])(?![\\d/])| ?月 ?(3[01]|[12]\\d|0?[1-9]) ?[日號])")

private fun folded(text: String) = Normalizer.normalize(text, Normalizer.Form.NFKC)

private fun dateOf(year: Int, month: Int, day: Int): LocalDate? =
    try {
        LocalDate.of(year, month, day)
    } catch (_: DateTimeException) {
        null
    }

/** 沒寫年份＝最近一次過去的那一天（含今天）；2/29 往前找到有這一天的那一年。 */
private fun mostRecent(month: Int, day: Int, today: LocalDate): LocalDate? =
    (today.year downTo today.year - 8).firstNotNullOfOrNull { year -> dateOf(year, month, day)?.takeIf { !it.isAfter(today) } }

/** 沒寫年份＝離 [today] 最近的那一天（過去或未來都可以）；平手取未來。2/29 找前後最近的閏年。 */
private fun nearest(month: Int, day: Int, today: LocalDate): LocalDate? =
    (today.year - 8..today.year + 8).mapNotNull { year -> dateOf(year, month, day) }
        .minWithOrNull(compareBy<LocalDate> { abs(ChronoUnit.DAYS.between(today, it)) }.thenByDescending { it })

/** [text] 要先折成半形。 */
private fun dateTokens(text: String, today: LocalDate, preferNearest: Boolean = false): List<DateToken> {
    val full = (DATED.findAll(text) + COMPACT.findAll(text)).map { match ->
        val (year, month, day) = match.destructured
        val western = year.toInt().let { if (year.length == 3) it + 1911 else it }
        DateToken(match.range, dateOf(western, month.toInt(), day.toInt()))
    }.toList()
    val short = YEARLESS.findAll(text)
        .filter { match -> full.none { match.range.first <= it.range.last && it.range.first <= match.range.last } }
        .map { match ->
            val month = match.groupValues[1].toInt()
            val day = match.groupValues[2].ifEmpty { match.groupValues[3] }.toInt()
            DateToken(match.range, if (preferNearest) nearest(month, day, today) else mostRecent(month, day, today))
        }
    return (full + short).sortedBy { it.range.first }
}

/** 原文裡寫日期的幾個字換成哪一天；看不出是哪一天（沒寫、不只一個、「上週」）回 null（票 #443）。 */
fun importDate(raw: String, today: LocalDate, preferNearest: Boolean = false): LocalDate? =
    dateTokens(folded(raw), today, preferNearest).singleOrNull()?.date

/**
 * 日期屬於哪一筆由模型判斷；程式只核對 [raw] 換得成唯一一天、而且真的寫在同一列原文裡。
 * 唯一例外：段落自己開頭就寫了日期，以那個為準（對不上就留空）。
 */
internal fun entryDate(raw: String, text: String, cells: List<String>, today: LocalDate, preferNearest: Boolean = false): String {
    val wanted = importDate(raw, today, preferNearest) ?: return ""
    val answer = wanted.toString()
    val written = folded(text)
    val own = dateTokens(written, today, preferNearest)
    val leadsWithDate = own.firstOrNull()?.let { written.substring(0, it.range.first).none(Char::isLetterOrDigit) } == true
    if (leadsWithDate) return if (own.first().date == wanted) answer else ""
    if (own.any { it.date == wanted }) return answer
    val squeezedRaw = folded(raw).filterNot(Char::isWhitespace)
    return if (squeezedRaw.isNotEmpty() && cells.any { squeezedRaw in folded(it).filterNot(Char::isWhitespace) }) answer else ""
}
