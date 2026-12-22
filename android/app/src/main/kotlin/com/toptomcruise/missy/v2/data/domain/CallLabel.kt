package com.toptomcruise.missy.v2.data.domain

import java.text.Normalizer
import java.util.Locale

/**
 * 本機通話標籤（票 #182）：只存在原手機的 Vault，不進同步、檔名或 log。
 * 方向只從交接來源的 PHONE_INCOMING／PHONE_OUTGOING 來；姓名可空，查不到就顯示「這通通話」。
 */
enum class CallDirection { INCOMING, OUTGOING }

object CallLabels {
    /** 候選顯示名中的 Unicode 十進位數字總數達這碼數就整名拒用。 */
    private const val MIN_DECIMAL_DIGITS = 7
    private const val MAX_NAME_LENGTH = 64

    /** 公司電話與 Meet 的本機標籤沒有來電去電之分，方向欄存空字串。 */
    const val NO_DIRECTION = ""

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
     * 沒有字母（純數字、符號）、空白與撥號器佔位字都不是姓名；任何間隔下累計
     * 達 [MIN_DECIMAL_DIGITS] 個 Unicode 十進位數字也整名拒用，畫面退回「這通通話」。
     */
    fun cleanName(raw: String?): String? {
        val trimmed = raw?.trim()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.lowercase(Locale.ROOT) in PLACEHOLDERS) return null
        if (trimmed.none { it.isLetter() }) return null
        if (hasTooManyDecimalDigits(trimmed)) return null
        return trimmed.take(MAX_NAME_LENGTH)
    }

    /** 票 #351：公司電話與 Meet 的通知原文。過長整名不收、不截斷；其他照電話姓名的規則。 */
    fun appName(raw: String?): String? =
        raw?.takeIf { it.trim().replace(Regex("""\s+"""), " ").length <= MAX_NAME_LENGTH }?.let(::cleanName)

    /**
     * 票 #182：候選顯示名在截短前以 NFKC 建立只用於判別的副本，按 Unicode code point
     * 累計所有十進位數字（Nd）；任何間隔都不重置，達 [MIN_DECIMAL_DIGITS] 個即整名拒用。
     * 判別副本不會改寫合法姓名。
     */
    private fun hasTooManyDecimalDigits(text: String): Boolean {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC)
        var count = 0
        var index = 0
        while (index < normalized.length) {
            val codePoint = normalized.codePointAt(index)
            if (Character.isDigit(codePoint)) {
                count++
                if (count >= MIN_DECIMAL_DIGITS) return true
            }
            index += Character.charCount(codePoint)
        }
        return false
    }

    fun directionLabel(direction: CallDirection): String = when (direction) {
        CallDirection.INCOMING -> "來電"
        CallDirection.OUTGOING -> "去電"
    }

    fun title(rawName: String?): String =
        cleanName(rawName)?.let { "和${it}的通話" } ?: "這通通話"
}
