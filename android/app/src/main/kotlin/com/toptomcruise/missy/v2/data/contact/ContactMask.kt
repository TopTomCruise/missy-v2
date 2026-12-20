package com.toptomcruise.missy.v2.data.contact

/**
 * 票 #230：電話遮罩的唯一函式。所有清單卡、草稿卡、收件人面板都只拿這裡的結果；
 * 只有聯絡人編輯頁讀原始欄位。保留原分隔字元，中間數字一律換成 `*`。
 */
fun maskPhone(raw: String?): String? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val digits = text.filter { it.isDigit() }
    if (digits.isEmpty()) return text
    val keepFirst: Int
    val keepLast: Int
    when {
        digits.length <= 4 -> { keepFirst = 0; keepLast = 0 }
        digits.startsWith("886") && digits.length >= 10 -> { keepFirst = 3; keepLast = 3 }
        digits.startsWith("09") && digits.length >= 10 -> { keepFirst = 4; keepLast = 3 }
        digits.startsWith("0") && digits.length >= 9 -> { keepFirst = 2; keepLast = 4 }
        digits.length >= 8 -> { keepFirst = 2; keepLast = 2 }
        else -> { keepFirst = 1; keepLast = 1 }
    }
    var index = 0
    return buildString(text.length) {
        for (ch in text) {
            if (ch.isDigit()) {
                val keep = index < keepFirst || index >= digits.length - keepLast
                append(if (keep) ch else '*')
                index++
            } else {
                append(ch)
            }
        }
    }
}
