package com.toptomcruise.missy.v2.data.domain

/**
 * 本機通話標籤（票 #182）：只存在原手機的 Vault，不進同步、檔名或 log。
 * 方向只從交接來源的 PHONE_INCOMING／PHONE_OUTGOING 來；姓名可空，查不到就顯示「這通通話」。
 */
enum class CallDirection { INCOMING, OUTGOING }

object CallLabels {
    /** 連續電話號碼片段至少這麼多位數字（台灣本地 7 碼、市話含區碼／手機／國際都涵蓋）。 */
    private const val MIN_PHONE_DIGITS = 7

    /** 撥號器在沒有名字時會放的佔位字；這些不是姓名。 */
    private val PLACEHOLDERS = setOf(
        "unknown",
        "unknown number",
        "unknown caller",
        "private",
        "private number",
        "restricted",
        "withheld",
        "anonymous",
        "no caller id",
        "unavailable",
    )

    /**
     * 只收可顯示的姓名：去掉前後空白、壓成單行、上限 64 字。
     * 沒有字母（純數字、符號）、電話號碼形狀、空白與撥號器佔位字都不是姓名，
     * 一律當作沒有名稱，畫面退回「這通通話」。
     */
    fun cleanName(raw: String?): String? {
        val trimmed = raw?.trim()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.lowercase(java.util.Locale.ROOT) in PLACEHOLDERS) return null
        if (trimmed.none { it.isLetter() }) return null
        if (containsPhoneNumber(trimmed)) return null
        return trimmed.take(64)
    }

    /**
     * 姓名裡只要有一段連續數字（可夾電話分隔符與開頭 +）達到 [MIN_PHONE_DIGITS] 碼，
     * 就當作夾帶完整電話，整個姓名不用；全形數字與符號先正規化再判。
     */
    private fun containsPhoneNumber(text: String): Boolean {
        var digits = 0
        for (raw in text) {
            val ch = when (raw) {
                in '０'..'９' -> '0' + (raw - '０')
                '＋' -> '+'
                '－', '−', '—' -> '-'
                '（' -> '('
                '）' -> ')'
                '／' -> '/'
                '．' -> '.'
                '　' -> ' '
                else -> raw
            }
            when {
                ch in '0'..'9' -> digits++
                ch == '+' || ch == '-' || ch == '.' || ch == '(' || ch == ')' || ch == '/' || ch.isWhitespace() -> Unit
                else -> {
                    if (digits >= MIN_PHONE_DIGITS) return true
                    digits = 0
                }
            }
        }
        return digits >= MIN_PHONE_DIGITS
    }

    fun directionLabel(direction: CallDirection): String = when (direction) {
        CallDirection.INCOMING -> "來電"
        CallDirection.OUTGOING -> "去電"
    }

    fun title(rawName: String?): String =
        cleanName(rawName)?.let { "和${it}的通話" } ?: "這通通話"
}
