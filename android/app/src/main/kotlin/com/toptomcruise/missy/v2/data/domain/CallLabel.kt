package com.toptomcruise.missy.v2.data.domain

/**
 * 本機通話標籤（票 #182）：只存在原手機的 Vault，不進同步、檔名或 log。
 * 方向只從交接來源的 PHONE_INCOMING／PHONE_OUTGOING 來；姓名可空，查不到就顯示「這通通話」。
 */
enum class CallDirection { INCOMING, OUTGOING }

object CallLabels {
    private val PHONE_LIKE = Regex("""^[+0-9０-９()\-.\s]+$""")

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
        val digits = trimmed.count { it.isDigit() || it in '０'..'９' }
        if (digits >= 5 && PHONE_LIKE.matches(trimmed)) return null
        return trimmed.take(64)
    }

    fun directionLabel(direction: CallDirection): String = when (direction) {
        CallDirection.INCOMING -> "來電"
        CallDirection.OUTGOING -> "去電"
    }

    fun title(rawName: String?): String =
        cleanName(rawName)?.let { "和${it}的通話" } ?: "這通通話"
}
