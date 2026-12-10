package com.toptomcruise.missy.v2.designsystem

import java.text.BreakIterator

/** U+2060 WORD JOINER: forbids a line break between its neighbours. */
const val WORD_JOINER = '\u2060'

/** U+00A0 NO-BREAK SPACE. */
const val NO_BREAK_SPACE = '\u00A0'

private val paragraphBreak = Regex("\r\n|\n|\u2029")

/**
 * DESIGN.md §4 不留孤字: in every paragraph, bind the last two characters plus any trailing punctuation or closing
 * quotes with U+2060 so no last line holds a single character or a lone mark. Word joiners already in the text (such
 * as 「提案 U+2060 ／報價」) are kept, and none is doubled, so the call is idempotent. A space inside the bound tail
 * becomes U+00A0 because a word joiner cannot stop a break at a space.
 */
fun noOrphan(text: String): String {
    val out = StringBuilder(text.length + 8)
    var start = 0
    paragraphBreak.findAll(text).forEach { separator ->
        out.append(bindParagraphTail(text.substring(start, separator.range.first))).append(separator.value)
        start = separator.range.last + 1
    }
    return out.append(bindParagraphTail(text.substring(start))).toString()
}

private fun bindParagraphTail(paragraph: String): String {
    val tokens = graphemes(paragraph)
    val real = tokens.indices.filter { tokens[it] != JOINER }
    if (real.size < 2) return paragraph
    // Trailing punctuation rides along with the last two real characters (「…下一步。」 binds 一步。」).
    var letters = 0
    var first = real.lastIndex
    for (k in real.indices.reversed()) {
        first = k
        if (!isTrailingMark(tokens[real[k]])) letters++
        if (letters == 2) break
    }
    val tailStart = real[first]
    val out = StringBuilder()
    for (index in 0 until tailStart) out.append(tokens[index])
    var joinable = false
    for (index in tailStart until tokens.size) {
        val token = tokens[index]
        if (token == JOINER) {
            out.append(token)
            joinable = false
            continue
        }
        if (joinable) out.append(WORD_JOINER)
        out.append(if (token.isNotEmpty() && token.all(Char::isWhitespace)) NO_BREAK_SPACE.toString() else token)
        joinable = true
    }
    return out.toString()
}

private val JOINER = WORD_JOINER.toString()

/** DESIGN.md §4: metadata separators bind to both neighbours (`A · B`); blank parts are dropped. */
fun metaLine(parts: List<String?>): String =
    parts.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.joinToString("$NO_BREAK_SPACE·$NO_BREAK_SPACE")

/** DESIGN.md §4: a number never wraps away from its unit (`30 分鐘`). */
fun numberWithUnit(number: Number, unit: String): String = "$number$NO_BREAK_SPACE$unit"

private fun graphemes(text: String): List<String> {
    val iterator = BreakIterator.getCharacterInstance()
    iterator.setText(text)
    val parts = mutableListOf<String>()
    var start = iterator.first()
    var end = iterator.next()
    while (end != BreakIterator.DONE) {
        val piece = text.substring(start, end)
        // Join combining marks, ZWJ sequences and variation selectors onto the previous cluster.
        if (parts.isNotEmpty() && extendsPrevious(piece, parts.last())) {
            parts[parts.lastIndex] = parts.last() + piece
        } else {
            parts += piece
        }
        start = end
        end = iterator.next()
    }
    // A word joiner is never part of a cluster here, so existing joiners can be kept and not doubled.
    return parts.flatMap { part ->
        if (WORD_JOINER !in part) listOf(part)
        else part.split(WORD_JOINER).flatMapIndexed { i, piece ->
            (if (i > 0) listOf(JOINER) else emptyList()) + listOfNotNull(piece.takeIf(String::isNotEmpty))
        }
    }
}

private fun extendsPrevious(piece: String, previous: String): Boolean {
    val first = piece.codePointAt(0)
    if (previous.codePointBefore(previous.length) == 0x200D || first == 0x200D) return true
    if (first in 0xFE00..0xFE0F || first in 0xE0100..0xE01EF || first in 0x1F3FB..0x1F3FF) return true
    return when (Character.getType(first)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        -> true
        else -> false
    }
}

private fun isTrailingMark(grapheme: String): Boolean {
    val cp = grapheme.codePointAt(0)
    return when (Character.getType(cp)) {
        Character.END_PUNCTUATION.toInt(),
        Character.FINAL_QUOTE_PUNCTUATION.toInt(),
        Character.OTHER_PUNCTUATION.toInt(),
        -> true
        else -> false
    }
}
