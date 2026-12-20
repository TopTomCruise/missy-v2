package com.toptomcruise.missy.v2.data.domain

/**
 * 本機行程標籤（票 #186）：只存手機，不進同步、檔名、日誌或雲端。
 * 標題去掉前後空白、把換行與連續空白壓成單一空格；空白就是沒有標題。
 */
object MeetingLabels {
    private val spaces = Regex("""\s+""")

    fun cleanTitle(raw: String?): String? =
        raw?.trim()?.replace(spaces, " ")?.takeIf { it.isNotEmpty() }
}
