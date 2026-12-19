package com.toptomcruise.missy.v2.data.domain

/**
 * 本機通話標籤（票 #182）：只存在原手機的 Vault，不進同步、檔名或 log。
 * 方向只從交接來源的 PHONE_INCOMING／PHONE_OUTGOING 來；姓名可空，查不到就顯示「這通通話」。
 */
enum class CallDirection { INCOMING, OUTGOING }

object CallLabels {
    private val PHONE_LIKE = Regex("""^[+0-9０-９()\-.\s]+$""")

    /**
     * 只收可顯示的姓名：去掉前後空白、壓成單行、上限 64 字。
     * 電話號碼（純數字與符號、五位數以上）不是姓名，一律當作沒有名稱。
     */
    fun cleanName(raw: String?): String? {
        val trimmed = raw?.trim()?.replace(Regex("""\s+"""), " ")?.takeIf { it.isNotEmpty() } ?: return null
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
