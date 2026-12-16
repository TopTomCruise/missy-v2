package com.toptomcruise.missy.v2.data.deal

/**
 * 新案短名稱的唯一規則：UI 按鈕可用狀態與 DealCoordinator 送出檢查共用同一份條件，
 * 避免 25 字時按鈕可按卻在資料層被靜默丟掉。
 */
object DealShortNameRules {
    const val MAX_CHARS = 24

    fun normalized(raw: String): String = raw.trim()

    fun isValid(raw: String): Boolean {
        val name = normalized(raw)
        if (name.isEmpty()) return false
        if (name.codePointCount(0, name.length) > MAX_CHARS) return false
        if (name.any { it.code < 0x20 || it.code == 0x7f }) return false
        return true
    }
}
