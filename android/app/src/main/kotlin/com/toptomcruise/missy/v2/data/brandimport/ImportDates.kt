package com.toptomcruise.missy.v2.data.brandimport

import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate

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

/** [text] 要先折成半形。 */
private fun dateTokens(text: String, today: LocalDate): List<DateToken> {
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
            DateToken(match.range, mostRecent(month, day, today))
        }
    return (full + short).sortedBy { it.range.first }
}

/** 原文裡寫日期的幾個字換成哪一天；看不出是哪一天（沒寫、不只一個、「上週」）回 null（票 #443）。 */
fun importDate(raw: String, today: LocalDate): LocalDate? = dateTokens(folded(raw), today).singleOrNull()?.date

/** 緊跟在這段字後面、同一句就收尾的日期：「寄樣品 1/5」「回電（12/30前）」。 */
private val TRAILING_GAP = Regex("^[ \\t:(\\[【]*$")
private val TRAILING_END = Regex("^ ?(?:\\(.\\))? ?(?:以前|之前|前)?[)\\]】]?\\s*(?:$|[;,。、\\n|/])")

/**
 * 模型說這一段的日期是 [raw]，程式核對過才用，對不上就留空：
 * 段落自己寫了日期，只能是那幾個之一；段落沒寫，看同一格裡緊接在後或最靠近的前一個；
 * 那一格完全沒有日期，才用同一列別格寫的。
 */
internal fun entryDate(raw: String, text: String, cells: List<String>, today: LocalDate): String {
    val wanted = importDate(raw, today) ?: return ""
    val answer = wanted.toString()
    val own = dateTokens(folded(text), today)
    if (own.isNotEmpty()) return if (own.any { it.date == wanted }) answer else ""

    val letters = folded(text).filterNot(Char::isWhitespace)
    if (letters.isEmpty()) return ""
    val loose = Regex(letters.map { Regex.escape(it.toString()) }.joinToString("\\s*"))
    val whole = cells.map(::folded)
    val (cell, at) = whole.firstNotNullOfOrNull { cell -> loose.find(cell)?.let { cell to it.range } } ?: return ""
    val tokens = dateTokens(cell, today)
    if (tokens.isEmpty()) {
        val squeezedRaw = folded(raw).filterNot(Char::isWhitespace)
        return if (whole.any { squeezedRaw in it.filterNot(Char::isWhitespace) }) answer else ""
    }
    val trailing = tokens.firstOrNull { it.range.first > at.last }?.takeIf {
        TRAILING_GAP.matches(cell.substring(at.last + 1, it.range.first)) && TRAILING_END.containsMatchIn(cell.substring(it.range.last + 1))
    }
    val nearest = trailing ?: tokens.lastOrNull { it.range.last < at.first }
    return if (nearest?.date == wanted) answer else ""
}
