package com.toptomcruise.missy.v2.data.deal

/** 品牌名稱不合格的原因：跟雲端 brands.ts 的 BrandNameProblem 同一套，錯字訊息也同一句。 */
enum class BrandNameProblem { EMPTY, TOO_LONG, CONTROL_CHARS }

sealed interface BrandNameResult {
    data class Ok(val name: String) : BrandNameResult
    data class Invalid(val problem: BrandNameProblem) : BrandNameResult
}

/** 品牌名稱規則唯一來源（對應雲端 brands.ts）：去頭尾空白、最多 40 字元（code point）、不可含控制字元。 */
object BrandNameRules {
    const val MAX_CHARS = 40

    fun normalize(raw: String): BrandNameResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return BrandNameResult.Invalid(BrandNameProblem.EMPTY)
        if (trimmed.codePointCount(0, trimmed.length) > MAX_CHARS) {
            return BrandNameResult.Invalid(BrandNameProblem.TOO_LONG)
        }
        if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) {
            return BrandNameResult.Invalid(BrandNameProblem.CONTROL_CHARS)
        }
        return BrandNameResult.Ok(trimmed)
    }

    fun errorMessage(problem: BrandNameProblem): String = when (problem) {
        BrandNameProblem.EMPTY -> "品牌名稱不可空白"
        BrandNameProblem.TOO_LONG -> "品牌名稱最多 $MAX_CHARS 字"
        BrandNameProblem.CONTROL_CHARS -> "品牌名稱不可含換行或其他控制字元"
    }

    /** 同名比對：去頭尾空白後英文不分大小寫完全相同。 */
    fun sameName(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)
}
