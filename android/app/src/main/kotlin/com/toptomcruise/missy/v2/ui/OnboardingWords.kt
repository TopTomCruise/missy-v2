package com.toptomcruise.missy.v2.ui

import android.icu.text.BreakIterator
import androidx.compose.runtime.compositionLocalOf
import com.toptomcruise.missy.v2.designsystem.WORD_JOINER
import java.util.Locale

/** 開著時 [T1Text] 只在詞和詞之間換行（票 #498 驗收「不拆詞」）。 */
internal val LocalKeepWords = compositionLocalOf { false }

/** 介面自己用、系統詞典不認得的詞。 */
private val APP_WORDS = Regex(
    "待辦|[上下這本]?(?:週|星期)[一二三四五六日天]?|[上下這本]個?月|[昨今明後][天早晚]" +
        "|(?:早上|上午|中午|下午|晚上)(?:[一二三四五六七八九十兩0-9]+點半?)?|\\p{IsHan}(?:經理|小姐|先生)",
)

/** 用系統的中文分詞把同一個詞的字黏住；只插 U+2060，不改任何字。 */
internal fun keepWords(text: String): String {
    val words = BreakIterator.getWordInstance(Locale.TRADITIONAL_CHINESE)
    words.setText(text)
    val own = APP_WORDS.findAll(text).flatMap { it.range.first until it.range.last }.toSet()
    val out = StringBuilder(text.length * 2)
    var start = words.first()
    var end = words.next()
    while (end != BreakIterator.DONE) {
        for (index in start until end) {
            out.append(text[index])
            val sameWord = index in own || index + 1 < end && isHan(text[index]) && isHan(text[index + 1])
            if (sameWord) out.append(WORD_JOINER)
        }
        start = end
        end = words.next()
    }
    return out.toString()
}

private fun isHan(char: Char): Boolean = Character.UnicodeScript.of(char.code) == Character.UnicodeScript.HAN
