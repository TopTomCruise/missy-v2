package com.toptomcruise.missy.v2.data.terms

import com.google.protobuf.util.JsonFormat
import com.toptomcruise.missy.v2.RememberedTerm
import com.toptomcruise.missy.v2.RememberedTerms
import com.toptomcruise.missy.v2.rememberedTerm
import java.util.Base64

/**
 * 「記住的詞」只存在手機，隨每次分段上傳放在 x-remembered-terms（base64url(JSON)）。
 * 標頭值（編碼後字串）上限 8 KB；超過時從最近記住的詞開始取，取到 8 KB 為止，
 * 完整清單留在手機（terminology.proto、remembered-terms-context.json）。
 */
object RememberedTermsCodec {
    const val MAX_HEADER_BYTES = 8 * 1024
    const val MAX_TERM_LENGTH = 40

    private val printer = JsonFormat.printer().omittingInsignificantWhitespace()

    /**
     * @param terms 由新到舊排序（最近記住的先）。回傳可直接放進標頭的值，永不超過 8 KB。
     * 傳入 null／空白標頭可省略，這裡回空字串讓呼叫端決定不帶。
     */
    fun encode(terms: List<RememberedTerm>): String {
        val valid = terms.asSequence()
            .map { term ->
                rememberedTerm {
                    original = term.original.trim()
                    replacement = term.replacement.trim()
                }
            }
            .filter { it.original.isNotEmpty() && it.replacement.isNotEmpty() }
            .filter { codePointLength(it.original) <= MAX_TERM_LENGTH && codePointLength(it.replacement) <= MAX_TERM_LENGTH }
            .toList()
        if (valid.isEmpty()) return ""

        // 逐步加入較舊的詞；一旦超過上限就停止，保留的一定是最近記住的那批。
        var kept = emptyList<RememberedTerm>()
        for (term in valid) {
            val candidate = kept + term
            if (encodeAll(candidate).length > MAX_HEADER_BYTES) break
            kept = candidate
        }
        // 單一個詞加上 JSON 外殼也超過 8 KB 時只能放棄；正常 40 字的詞不會走到這裡。
        return encodeAll(kept)
    }

    fun decode(header: String): List<RememberedTerm> {
        if (header.isEmpty()) return emptyList()
        val json = String(Base64.getUrlDecoder().decode(header))
        val builder = RememberedTerms.newBuilder()
        JsonFormat.parser().ignoringUnknownFields().merge(json, builder)
        return builder.build().termsList
    }

    private fun encodeAll(terms: List<RememberedTerm>): String {
        val message = RememberedTerms.newBuilder().addAllTerms(terms).build()
        val json = printer.print(message)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray(Charsets.UTF_8))
    }

    private fun codePointLength(text: String): Int = text.codePointCount(0, text.length)
}
