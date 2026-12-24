package com.toptomcruise.missy.v2.data.chat

/**
 * 票 #374：送進對話模型前把電話換成代號，回來再換回。一個實例＝一次請求的對照表。
 * 金額、日期、統編、樓層、版本號不換。
 */
class PhoneMask {
    private val originals = mutableListOf<String>()

    fun mask(text: String): String {
        val plain = halfWidth(text)
        val masked = StringBuilder()
        var done = 0
        for (match in NUMBER.findAll(plain)) {
            if (isNotPhone(plain, match)) continue
            val span = match.range
            masked.append(text, done, span.first).append(tokenFor(text.substring(span.first, span.last + 1)))
            done = span.last + 1
        }
        return masked.append(text, done, text.length).toString()
    }

    fun unmask(text: String): String = TOKEN.replace(text) { match ->
        match.groupValues[1].toIntOrNull()?.let { originals.getOrNull(it - 1) } ?: match.value
    }

    private fun tokenFor(original: String): String {
        val known = originals.indexOf(original)
        val index = if (known >= 0) known else originals.also { it.add(original) }.lastIndex
        return "〔電話${index + 1}〕"
    }

    companion object {
        private val TOKEN = Regex("〔電話(\\d+)〕")

        /** 這段字裡的電話代號。 */
        fun codes(text: String): Set<String> = TOKEN.findAll(text).map { it.value }.toSet()

        /** 一個代號的位置；連著的幾組算一個。 */
        private const val HOLE = "\u0001"
        private val CODES = Regex("〔電話\\d+〕(?:\\s*(?:[、,，/]|或是?|和)?\\s*〔電話\\d+〕)*")
        private val SPACED = Regex("[ \t　]*$HOLE[ \t　]*")
        private const val LABEL = "(?:電話|手機|市話|號碼)"
        private val BRACKETED = Regex("[（(](?:$LABEL[是:：]?)?$HOLE[)）]")
        private val CALL_HIM = Regex("(?:打電話給|打給)$HOLE")
        private val CALLED = Regex("(回電|致電|去電)給?$HOLE")
        private val CALL = Regex("打電話|打給|回電|致電|去電|撥給|撥打")
        private val APPENDED = Regex("[，,、:：；;]$LABEL?[是:：]?$HOLE$")
        private val LABELLED = Regex("($LABEL)[是:：]?$HOLE|$HOLE($LABEL)")
        private val TRAILING = Regex("(?<![打撥回到給用])$HOLE$")

        /**
         * 票 #375：待辦不存號碼。代號換成「電話」兩個字；句子裡已經寫了「電話」「手機」，
         * 或號碼只是附在「打給誰」後面的，就整個拿掉。
         */
        fun withoutNumbers(text: String): String {
            if (!TOKEN.containsMatchIn(text)) return text
            var out = SPACED.replace(CODES.replace(text, HOLE), HOLE)
            out = BRACKETED.replace(out, "")
            out = CALL_HIM.replace(out, "打$HOLE")
            out = CALLED.replace(out, "$1")
            if (CALL.containsMatchIn(out)) out = APPENDED.replace(out, "")
            out = LABELLED.replace(out) { it.groupValues[1] + it.groupValues[2] }
            if (CALL.containsMatchIn(out)) out = TRAILING.replace(out, "")
            return out.replace(HOLE, "電話")
        }

        /** 全形轉半形；一個字換一個字，位置對得回原文。 */
        fun halfWidth(text: String): String = buildString(text.length) {
            for (char in text) {
                append(
                    when (char) {
                        in '！'..'～' -> char - 0xFEE0
                        '　', ' ' -> ' '
                        '‐', '‑', '‒', '–', '—', '―', '−' -> '-'
                        else -> char
                    },
                )
            }
        }

        private const val GAP = "[ \\-]{0,3}"
        private const val EXTENSION = "(?:[ ]{0,2}(?:分機|轉接|轉|[Ee][Xx][Tt]\\.?|#)[ ]{0,2}\\d{1,6})?"

        val NUMBER = Regex(
            // 使用者自己打的像代號的字：也收進對照表，換回來才會原樣。
            "〔電話\\d+〕" +
                // +886
                "|(?<!\\d)(?:(?:\\+|00)886|886(?=[ \\-]))$GAP(?:\\(0\\)|0)?$GAP[2-9](?:$GAP\\d){7,8}(?!\\d)$EXTENSION" +
                // 手機
                "|(?<!\\d)09(?:$GAP\\d){8}(?!\\d)$EXTENSION" +
                // 市話（含區碼）
                "|(?<!\\d)\\(?0[2-8]\\)?(?:$GAP\\d){7,8}(?!\\d)$EXTENSION" +
                // 沒打區碼：有「電話」兩字帶頭（中間怎麼空都算），或寫成 2712-3456、2712 3456
                "|(?<=(?:電話|市話|手機|號碼)[是:]{0,2}[ ]{0,3})[2-8](?:$GAP\\d){6,7}(?!\\d)$EXTENSION" +
                // 四碼一組連著好幾組的是卡號、帳號，不是電話。
                "|(?<![\\d\\-])(?<!\\d{4} )[2-8]\\d{3} \\d{4}(?![\\d\\-])(?![ ]\\d{4})(?![./,]\\d{3}(?!\\d))$EXTENSION" +
                // 「1,500-2000」是千分位後面接區間，不是電話。
                "|(?<![\\d\\-])(?!(?<=\\d[.,])\\d{3}-)[2-8]\\d{2,3}-\\d{4}(?![\\d\\-])(?![./,]\\d{3}(?!\\d))$EXTENSION",
        )

        private val YEARS = Regex("(?:19|20)\\d\\d[ -](?:19|20)\\d\\d")
        private val MONEY_BEFORE = Regex("(?:\\$|NT|預算|金額|價格?)[ ]{0,2}$")
        private val MONEY_AFTER = Regex("^[ ]{0,2}(?:元|萬|千|塊|%)")

        /** 「3000-5000 元」「2024-2025」長得像市話。 */
        fun isNotPhone(plain: String, match: MatchResult): Boolean {
            val value = match.value
            if (value.startsWith("〔") || value.startsWith("0") || value.startsWith("(") || value.startsWith("+") || value.startsWith("886")) {
                return false
            }
            return YEARS.matches(value) ||
                MONEY_BEFORE.containsMatchIn(plain.substring(0, match.range.first)) ||
                MONEY_AFTER.containsMatchIn(plain.substring(match.range.last + 1))
        }
    }
}
