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
    val phones = phoneSpans(text)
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

private fun phoneSpans(text: String) = spans(text).filter { it.number?.mustStayOnPhone == true }

/** [cloudSafe] 會拿掉的那些號碼，原樣。 */
fun numbersRemoved(text: String): List<String> = phoneSpans(text).map { text.substring(it.start, it.end) }

/** 連成一串的八碼（緊湊日期除外）。 */
internal fun isBareEightDigits(number: String): Boolean {
    val text = fold(number).text
    return EIGHT_DIGITS.matches(text) && !COMPACT_DATE.matches(text)
}

private val EIGHT_DIGITS = Regex("\\d{8}")
private val COMPACT_DATE = Regex("(?:19|20)\\d\\d(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])")

/** Email 裡是不是夾著電話（生日、年份不算）。夾著就整個不上傳：拿掉數字的 Email 是另一個信箱。 */
fun emailCarriesPhone(email: String): Boolean {
    val text = fold(email).text
    return EMAIL_PHONE.containsMatchIn(text.replace(DIGIT_SEPARATOR, "")) || EMAIL_LOCAL_NUMBER.matches(text.substringBefore('@'))
}

private val DIGIT_SEPARATOR = Regex("(?<=\\d)[\\-._+](?=\\d)")
private val EMAIL_PHONE = Regex("09\\d{8}|886\\d{8,9}|0[2-8]\\d{7,8}|(?<!\\d)9\\d{8}(?!\\d)")
private val EMAIL_LOCAL_NUMBER = Regex("[2-8]\\d{7}")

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
/** 西元或民國年（115/11/28 是日期不是電話）。 */
private const val YEAR = "(?:(?:19|20)\\d\\d|1[01]\\d)"
private val DATE = Regex("$YEAR[\\-/.](?:0?[1-9]|1[0-2])[\\-/.](?:0?[1-9]|[12]\\d|3[01])(?: \\d{1,2})?")
private val EXTENSION = Regex("^ {0,2}(?:分機|轉接|轉|ext\\.?|#) {0,2}\\d{1,6}", RegexOption.IGNORE_CASE)
private val PHONE_LABEL = Regex("(?:電話|手機|市話|聯絡|tel|phone|mobile)[是:.]? {0,3}$", RegexOption.IGNORE_CASE)
private val ID_LABEL = Regex("(?:(?:統編|統一編號)(?:號碼)?|帳號|匯款|訂單|單號)[是:#]? {0,3}$")
private val MONEY_BEFORE = Regex("(?:\\$|NT|預算|金額|價格?|報價|營業額|營收) {0,2}:? {0,2}$")
/** 「萬小姐」「元老闆」是人，不是金額單位。 */
private val MONEY_AFTER = Regex("^ {0,2}(?:[元萬千億](?!小姐|先生|太太|女士|經理|老闆|主任|店長|總|董|姐|姊|哥)|塊|%)")
/** 沒帶區碼的市話寫法。 */
private val LOCAL_SHAPE = Regex("\\d{3,4}-\\d{4}")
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
            if (digits.length < 6 || DATE.matches(value) || DATE_RANGE.matches(value)) continue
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
    val dateSpans = DATE_SPAN_IN_RUN.findAll(text.substring(range.first, range.last + 1))
        .map { (range.first + it.range.first)..(range.first + it.range.last) }
        .toList()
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
        } else if (dateSpans.any { at in it }) {
            continue
        } else if (char in LIST_SEPARATOR && (digits >= 8 || dateSpans.any { it.last + 1 == at })) {
            cut = true
        } else if (isBreak(char) && splitsHere(text.substring(start, lastDigit + 1), text.substring(at + 1))) {
            cut = true
        }
    }
    out += start to lastDigit
    return out
}

private fun isBreak(char: Char) = char.isWhitespace() || char == '、' || char == ',' || char == '|'

private const val DAY = "(?:3[01]|[12]\\d|0?[1-9])"
private const val MONTH_DAY = "(?:0?[1-9]|1[0-2])/(?:0?[1-9]|[12]\\d|3[01])"
private const val FULL_DATE = "$YEAR[\\-/.](?:0?[1-9]|1[0-2])[\\-/.](?:0?[1-9]|[12]\\d|3[01])"
/** 檔期起訖（11/28-12/3、2026/11/28-2026/12/3、2026/11/28-12/3、2026/12/5-7）是日期不是號碼。 */
private const val SPAN_OF_DATES = "(?:$FULL_DATE|$MONTH_DAY) ?[\\-~] ?(?:$FULL_DATE|$MONTH_DAY|$DAY)"
private val DATE_RANGE = Regex(SPAN_OF_DATES)
private val DATE_TOKEN = Regex("$SPAN_OF_DATES|$FULL_DATE|$MONTH_DAY")
private val DATE_SPAN_IN_RUN = Regex("(?<!\\d)(?:$SPAN_OF_DATES|$FULL_DATE|$MONTH_DAY)(?!\\d)")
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
        // 號碼已經寫完，後面的數字是別的東西：另一支號碼、幾家、幾箱。
        digits.startsWith("09") && digits.length == 10 ||
        landlineComplete(digits) ||
        LOCAL_SHAPE.matches(left) ||
        MOBILE_AHEAD.containsMatchIn(right)
}

/** 帶區碼的市話寫滿了：02 要十碼，其他區碼九碼起。 */
private fun landlineComplete(digits: String) = digits.length >= 9 && digits[0] == '0' && digits[1] in '3'..'8' ||
    digits.length >= 10 && digits.startsWith("02")

private fun classify(value: String, digits: String, before: String, after: String): NumberSpan {
    val international = value.startsWith("+") || digits.startsWith("886") && digits.length >= 10
    val certain = international || digits.startsWith("0") && digits.length >= 8 || PHONE_LABEL.containsMatchIn(before)
    val identifier = ID_LABEL.containsMatchIn(before)
    val money = MONEY_BEFORE.containsMatchIn(before) || MONEY_AFTER.containsMatchIn(after) || THOUSANDS.matches(value)
    val mobileWithoutZero = digits.length == 9 && digits.startsWith("9")
    // 連成一串的八碼可能是統編或日期，交給模型看欄位；有分隔的才直接當市話。
    val local = digits.length == 8 && digits[0] in '2'..'8' && value.any { !it.isDigit() }
    val phoneLike = certain || !identifier && !money && (mobileWithoutZero || local)
    // 寫回雲端時更嚴：七碼以上、看不出是金額或統編帳號的，都當電話留在手機。
    val mustStay = certain || !identifier && !money && digits.length >= 7
    return NumberSpan(phoneLike, mustStay)
}
