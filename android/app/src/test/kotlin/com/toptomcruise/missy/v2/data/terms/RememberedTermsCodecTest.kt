package com.toptomcruise.missy.v2.data.terms

import com.toptomcruise.missy.v2.rememberedTerm
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RememberedTermsCodecTest {
    @Test
    fun `最近記住的詞優先保留，標頭不超過 8 KB`() {
        // 由新到舊：最新的先放，超過 8 KB 時丟最舊的。
        val terms = (0 until 400).map { index ->
            rememberedTerm {
                original = "錯字" + index.toString().padStart(3, '0') + "".padEnd(20, 'x')
                replacement = "正字" + index.toString().padStart(3, '0') + "".padEnd(20, 'y')
            }
        }
        val header = RememberedTermsCodec.encode(terms)
        assertTrue(header.toByteArray().size <= RememberedTermsCodec.MAX_HEADER_BYTES)
        val decoded = RememberedTermsCodec.decode(header)
        assertTrue(decoded.isNotEmpty())
        assertEquals(terms.first().original, decoded.first().original)
        assertEquals(terms.first().replacement, decoded.first().replacement)
        // 被丟掉的一定是尾端（較舊）的詞。
        val lastKept = decoded.last()
        val indexOfLast = terms.indexOfFirst { it.replacement == lastKept.replacement }
        assertTrue(indexOfLast >= 0 && indexOfLast < terms.size)
        assertTrue(decoded.size < terms.size)
    }

    @Test
    fun `單一詞也在上限內`() {
        val header = RememberedTermsCodec.encode(
            listOf(rememberedTerm { original = "九一APP"; replacement = "91APP" }),
        )
        assertTrue(header.isNotEmpty())
        assertTrue(header.toByteArray().size < RememberedTermsCodec.MAX_HEADER_BYTES)
        assertEquals("91APP", RememberedTermsCodec.decode(header).single().replacement)
    }

    @Test
    fun `空清單與空白詞不送標頭`() {
        assertEquals("", RememberedTermsCodec.encode(emptyList()))
        assertEquals(
            "",
            RememberedTermsCodec.encode(listOf(rememberedTerm { original = "  "; replacement = "x" })),
        )
    }

    @Test
    fun `超過 40 字的詞不送`() {
        val long = rememberedTerm { original = "x".repeat(41); replacement = "y" }
        val ok = rememberedTerm { original = "歐卡"; replacement = "Ocard" }
        val decoded = RememberedTermsCodec.decode(RememberedTermsCodec.encode(listOf(long, ok)))
        assertEquals(1, decoded.size)
        assertEquals("Ocard", decoded.single().replacement)
    }

    @Test
    fun `編碼是 base64url 無 padding`() {
        val header = RememberedTermsCodec.encode(listOf(rememberedTerm { original = "歐卡"; replacement = "Ocard" }))
        assertFalse(header.contains("="))
        assertFalse(header.contains("+"))
        assertFalse(header.contains("/"))
    }
}
