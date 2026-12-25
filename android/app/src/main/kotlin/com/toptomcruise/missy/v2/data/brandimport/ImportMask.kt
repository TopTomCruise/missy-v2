package com.toptomcruise.missy.v2.data.brandimport

import java.text.Normalizer

/**
 * 票 #442：電話不離開手機。名單送雲端前，電話與任何六碼以上的數字串（日期除外）都換成代號，
 * 回來由這支手機原樣放回。寧可多換：換錯了也放得回去，漏換就收不回來。一個實例＝一次匯入的對照表。
 */
class ImportMask {
    private val originals = LinkedHashMap<String, String>()

    fun mask(text: String): String = replaceSpans(text, spans(text)) { span ->
        val original = text.substring(span.start, span.end)
        originals.entries.firstOrNull { it.value == original }?.key
            ?: "〔${if (span.number?.phoneLike == true) "電話" else "號碼"}${originals.size + 1}〕".also { originals[it] = original }
    }

    fun unmask(text: String): String = TOKEN.replace(text) { originals[it.value] ?: it.value }
}

/** 要寫回雲端的字（品牌名、聯絡人姓名與職稱、備註、Email）：拿掉電話，其他原樣。 */
fun cloudSafe(text: String): String {
    val phones = spans(text).filter { it.number?.mustStayOnPhone == true }
    if (phones.isEmpty()) return text
    var out = replaceSpans(text, phones) { HOLE }
    out = EMPTY_BRACKETS.replace(out, "")
    out = SPACED_HOLE.replace(out, " ")
    return out.replace(Regex(" {2,}"), " ").replace(Regex(" +(?=[,，、;；:：。！？)）])"), "").trim { it.isWhitespace() || it in ",，、;；:：/／-|" }
}

private val TOKEN = Regex("〔(?:電話|號碼)\\d+〕")
private const val HOLE = "\u0001"
private val EMPTY_BRACKETS = Regex("[（(【\\[]\\s*$HOLE(?:\\s*[、,，/]?\\s*$HOLE)*\\s*[）)】\\]]")
private val SPACED_HOLE = Regex("[ \\t　]*$HOLE[ \\t　]*")

/** 號碼裡的數字（含全形與中文數字）。 */
internal fun phoneDigits(number: String): String = fold(number).text.filter(Char::isDigit)

private class NumberSpan(val phoneLike: Boolean, val mustStayOnPhone: Boolean)

/** 原文的一段；`number` 為空＝原文自己打的、長得像代號的字。 */
private class Span(val start: Int, val end: Int, val number: NumberSpan?)

private fun replaceSpans(text: String, spans: List<Span>, replacement: (Span) -> String): String {
    val out = StringBuilder()
    var done = 0
    for (span in spans) {
        out.append(text, done, span.start).append(replacement(span))
        done = span.end
    }
    return out.append(text, done, text.length).toString()
}

/** 折成半形的比對用字串，每個字記得自己在原文的哪裡。 */
private class Folded(val text: String, private val starts: IntArray, private val ends: IntArray) {
    fun start(index: Int) = starts[index]
    fun end(index: Int) = ends[index]
}

private const val CHINESE_DIGITS = "〇零一二三四五六七八九壹貳參肆伍陸柒捌玖叁"
private val CHINESE_VALUES = "00123456789123456789" + "3"

/** 中文數字要連三個以上才當數字看，「第一」「三家」不算。 */
private val CHINESE_RUN = Regex("[$CHINESE_DIGITS](?:[ \\-]?[$CHINESE_DIGITS]){2,}")

private fun fold(source: String): Folded {
    val text = StringBuilder()
    val starts = ArrayList<Int>(source.length)
    val ends = ArrayList<Int>(source.length)
    var index = 0
    while (index < source.length) {
        val point = source.codePointAt(index)
        val width = Character.charCount(point)
        val digit = Character.digit(point, 10)
        val char = if (digit >= 0) {
            '0' + digit
        } else {
            val normal = Normalizer.normalize(String(Character.toChars(point)), Normalizer.Form.NFKC)
            when (val single = if (normal.length == 1) normal[0] else if (width == 1) source[index] else '\uFFFD') {
                '‐', '‑', '‒', '–', '—', '―', '−' -> '-'
                '·', '‧', '•', '・', '。' -> '.'
                '〜' -> '~'
                else -> if (single.isWhitespace() && single != '\n') ' ' else single
            }
        }
        text.append(char)
        starts.add(index)
        ends.add(index + width)
        index += width
    }
    for (run in CHINESE_RUN.findAll(text.toString())) {
        for (at in run.range) {
            val value = CHINESE_DIGITS.indexOf(text[at])
            if (value >= 0) text.setCharAt(at, CHINESE_VALUES[value])
        }
    }
    return Folded(text.toString(), starts.toIntArray(), ends.toIntArray())
}

private val CANDIDATE = Regex("〔(?:電話|號碼)\\d+〕|(?:\\+ ?)?\\(?\\d(?:[ \\t\\-.()/_~+,、|*\\r\\n]{0,4}\\d)*")
private val LIST_SEPARATOR = setOf(',', '、', '|', '/', '\n')
private val DATE = Regex("(?:19|20)\\d\\d[\\-/.](?:0?[1-9]|1[0-2])[\\-/.](?:0?[1-9]|[12]\\d|3[01])(?: \\d{1,2})?")
private val EXTENSION = Regex("^ {0,2}(?:分機|轉接|轉|ext\\.?|#) {0,2}\\d{1,6}", RegexOption.IGNORE_CASE)
private val PHONE_LABEL = Regex("(?:電話|手機|市話|聯絡|tel|phone|mobile)[是:.]? {0,3}$", RegexOption.IGNORE_CASE)
private val ID_LABEL = Regex("(?:統編|統一編號|帳號|匯款|訂單|單號)[是:#]? {0,3}$")
private val MONEY_BEFORE = Regex("(?:\\$|NT|預算|金額|價格?|報價|營業額|營收) {0,2}:? {0,2}$")
private val MONEY_AFTER = Regex("^ {0,2}(?:元|萬|千|億|塊|%)")
private val THOUSANDS = Regex("\\d{1,3}(?:,\\d{3})+")

private fun spans(source: String): List<Span> {
    val folded = fold(source)
    val text = folded.text
    val out = mutableListOf<Span>()
    var from = 0
    for (match in CANDIDATE.findAll(text)) {
        if (match.value.startsWith("〔")) {
            out += Span(folded.start(match.range.first), folded.end(match.range.last), null)
            continue
        }
        // 「號碼、號碼」要分成兩支：前一段已經像一支完整號碼，才在分隔符切開。
        for ((opening, last) in pieces(text, match.range)) {
            // 「王經理（0912…）」的左括號屬於句子，不屬於號碼；「(02)2712…」的才是。
            val first = if (text[opening] == '(' && ')' !in text.substring(opening, last + 1)) opening + 1 else opening
            if (first < from) continue
            val value = text.substring(first, last + 1)
            val digits = value.filter(Char::isDigit)
            if (digits.length < 6 || DATE.matches(value)) continue
            val before = text.substring(maxOf(0, first - 12), first)
            val extension = EXTENSION.find(text.substring(last + 1))
            val end = if (extension == null) last else last + extension.value.length
            out += Span(folded.start(first), folded.end(end), classify(value, digits, before, text.substring(end + 1)))
            from = end + 1
        }
    }
    return out
}

private fun pieces(text: String, range: IntRange): List<Pair<Int, Int>> {
    val out = mutableListOf<Pair<Int, Int>>()
    var start = range.first
    var lastDigit = range.first
    var digits = 0
    var cut = false
    for (at in range) {
        val char = text[at]
        if (char.isDigit()) {
            if (cut) {
                out += start to lastDigit
                start = at
                digits = 0
                cut = false
            }
            digits += 1
            lastDigit = at
        } else if (char in LIST_SEPARATOR && digits >= 8) {
            cut = true
        } else if (isBreak(char) && splitsHere(text.substring(start, lastDigit + 1), text.substring(at + 1))) {
            cut = true
        }
    }
    out += start to lastDigit
    return out
}

private fun isBreak(char: Char) = char.isWhitespace() || char == '、' || char == ',' || char == '|'

private const val MONTH_DAY = "(?:0?[1-9]|1[0-2])/(?:0?[1-9]|[12]\\d|3[01])"
private const val FULL_DATE = "(?:19|20)\\d\\d[\\-/.](?:0?[1-9]|1[0-2])[\\-/.](?:0?[1-9]|[12]\\d|3[01])"
private val DATE_TOKEN = Regex("$FULL_DATE|$MONTH_DAY")
private val DATE_OR_TIME_AHEAD = Regex("^[\\s、,|]*(?:(?:$FULL_DATE|$MONTH_DAY)(?!\\d)|\\d{1,2}:\\d\\d)")
private val MOBILE_AHEAD = Regex("^[\\s、,|]*(?:09\\d\\d[ \\-.]?\\d{3}[ \\-.]?\\d{3}|\\+ ?886)")
private val TOKEN_BREAK = Regex("[\\s、,|]+")

/**
 * 號碼旁邊是日期、時間或另一支手機時要切開，不然它們會被當成號碼的一部分。
 * [left]＝目前這一段（到最後一個數字），[right]＝後面的原文。
 */
private fun splitsHere(left: String, right: String): Boolean {
    val digits = left.filter(Char::isDigit)
    return DATE_TOKEN.matches(left.split(TOKEN_BREAK).last()) ||
        DATE_OR_TIME_AHEAD.containsMatchIn(right) ||
        // 手機號碼已經寫完，後面的數字是別的東西。
        digits.startsWith("09") && digits.length == 10 ||
        digits.length < 6 && MOBILE_AHEAD.containsMatchIn(right)
}

private fun classify(value: String, digits: String, before: String, after: String): NumberSpan {
    val international = value.startsWith("+") || digits.startsWith("886") && digits.length >= 10
    val certain = international || digits.startsWith("0") && digits.length >= 8 || PHONE_LABEL.containsMatchIn(before)
    val identifier = ID_LABEL.containsMatchIn(before)
    val money = MONEY_BEFORE.containsMatchIn(before) || MONEY_AFTER.containsMatchIn(after) || THOUSANDS.matches(value)
    val mobileWithoutZero = digits.length == 9 && digits.startsWith("9")
    val local = digits.length == 8 && digits[0] in '2'..'8'
    val phoneLike = certain || !identifier && !money && (mobileWithoutZero || local)
    // 寫回雲端時更嚴：七碼以上、看不出是金額或統編帳號的，都當電話留在手機。
    val mustStay = certain || !identifier && !money && digits.length >= 7
    return NumberSpan(phoneLike, mustStay)
}
