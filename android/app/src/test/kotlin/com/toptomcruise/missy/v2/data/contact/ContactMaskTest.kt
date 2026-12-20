package com.toptomcruise.missy.v2.data.contact

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 票 #230：電話遮罩共用同一個函式；只有聯絡人編輯頁能看全碼。 */
class ContactMaskTest {
    @Test
    fun `手機保留前四與後三_市話保留區碼與後四`() {
        assertEquals("0912-***-678", maskPhone("0912-345-678"))
        assertEquals("0922-***-222", maskPhone("0922-111-222"))
        assertEquals("02-****-3456", maskPhone("02-2712-3456"))
        assertEquals("02-****-6789", maskPhone("02-2345-6789"))
        assertEquals("0912***678", maskPhone("0912345678"))
        assertEquals("12****78", maskPhone("12345678"))
        assertEquals("****", maskPhone("1234"))
    }

    @Test
    fun `國碼與空白照原分隔字元遮罩_空值回 null`() {
        assertEquals("+886 *** *** 678", maskPhone("+886 912 345 678"))
        assertNull(maskPhone(null))
        assertNull(maskPhone("   "))
    }

    @Test
    fun `任何含數字的輸入都不會原樣露出全碼`() {
        val samples = listOf(
            "0912-345-678",
            "02-2712-3456",
            "02-2712-3456#208",
            "+886 912 345 678",
            "0912345678",
            "12345678",
            "1234",
            "0912 345 678",
            "(02) 2712-3456",
        )
        for (raw in samples) {
            val masked = maskPhone(raw)
            val digits = raw.filter { it.isDigit() }
            assert(masked != null && masked != raw) { "$raw 沒有被遮罩：$masked" }
            if (digits.length > 3) {
                assert(!masked!!.contains(digits)) { "$raw 的完整數字仍出現在 $masked" }
            }
        }
    }
}
