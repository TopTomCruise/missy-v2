package com.toptomcruise.missy.v2.designsystem

import java.text.BreakIterator

/** U+2060 WORD JOINER: forbids a line break between its neighbours. */
const val WORD_JOINER = '⁠'

/** U+00A0 NO-BREAK SPACE. */
const val NO_BREAK_SPACE = ' '

/**
 * DESIGN.md §4 不留孤字: bind the paragraph's last two characters, plus any trailing punctuation or closing
 * quotes, with U+2060 so the last line never holds a single character or a lone mark. A space inside the
 * bound tail becomes U+00A0 because a word joiner cannot stop a break at a space. Idempotent.
 */
fun noOrphan(text: String): String {
    val clean = text.replace(WORD_JOINER.toString(), "")
    val graphemes = tailGraphemes(clean)
    if (graphemes.size < 2) return clean
    // Trailing punctuation rides along with the last two real characters (「…下一步。」 binds 一步。」).
    var take = 0
    var letters = 0
    for (index in graphemes.indices.reversed()) {
        take++
        if (!isTrailingMark(graphemes[index])) letters++
        if (letters == 2) break
    }
    val start = graphemes.size - take
    val head = graphemes.subList(0, start).joinToString("")
    val tail = graphemes.subList(start, graphemes.size).joinToString(WORD_JOINER.toString()) { grapheme ->
        if (grapheme.isNotEmpty() && grapheme.all(Char::isWhitespace)) NO_BREAK_SPACE.toString() else grapheme
    }
    return head + tail
}

/** DESIGN.md §4: metadata separators bind to both neighbours (`A · B`); blank parts are dropped. */
fun metaLine(parts: List<String?>): String =
    parts.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.joinToString("$NO_BREAK_SPACE·$NO_BREAK_SPACE")

/** DESIGN.md §4: a number never wraps away from its unit (`30 分鐘`). */
fun numberWithUnit(number: Number, unit: String): String = "$number$NO_BREAK_SPACE$unit"

private fun tailGraphemes(text: String): List<String> {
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
    return parts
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
