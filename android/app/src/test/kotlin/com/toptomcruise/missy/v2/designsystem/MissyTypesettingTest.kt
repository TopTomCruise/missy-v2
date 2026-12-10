package com.toptomcruise.missy.v2.designsystem

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** Expected values spell the DESIGN.md §4 code points (U+2060, U+00A0) directly, never the constants under test. */
class MissyTypesettingTest {
    @Test
    fun `the helper constants are the DESIGN code points`() {
        assertEquals(0x2060, WORD_JOINER.code)
        assertEquals(0x00A0, NO_BREAK_SPACE.code)
    }

    @Test
    fun `binds the last two characters of a Chinese line`() {
        assertEquals("先回覆山嵐的報\u2060價", noOrphan("先回覆山嵐的報價"))
    }

    @Test
    fun `trailing punctuation and closing quotes ride with the last two characters`() {
        assertEquals("他說「下週三\u2060見\u2060。\u2060」", noOrphan("他說「下週三見。」"))
        assertEquals("已寄出\u2060了\u2060。", noOrphan("已寄出了。"))
    }

    @Test
    fun `every paragraph gets its own tail`() {
        assertEquals("先回\u2060覆\u2060。\r\n再報\u2060價\u2060。", noOrphan("先回覆。\r\n再報價。"))
    }

    @Test
    fun `existing joiners are kept and never doubled`() {
        assertEquals("提案\u2060／報\u2060價", noOrphan("提案\u2060／報價"))
        val once = noOrphan("先回覆山嵐的報價。")
        assertEquals(once, noOrphan(once))
    }

    @Test
    fun `short text is bound whole and a single character is left alone`() {
        assertEquals("好\u2060。", noOrphan("好。"))
        assertEquals("好", noOrphan("好"))
        assertEquals("", noOrphan(""))
    }

    @Test
    fun `a space inside the bound tail becomes a no-break space`() {
        assertEquals("見面 O\u2060K", noOrphan("見面 OK"))
        assertEquals("約 3\u00A0\u2060天", noOrphan("約 3 天"))
    }

    @Test
    fun `does not split an emoji cluster`() {
        val result = noOrphan("做好了👍🏽")
        assertTrue(result.endsWith("了\u2060👍🏽"))
        assertFalse(result.contains("👍\u2060"))
    }

    @Test
    fun `meta line binds separators with no-break spaces and drops blanks`() {
        assertEquals("10月28日（三）\u00A0·\u00A0和山嵐", metaLine(listOf("10月28日（三）", " ", null, "和山嵐")))
        assertEquals("", metaLine(listOf(null, "")))
    }

    @Test
    fun `number and unit never split`() {
        assertEquals("30\u00A0分鐘", numberWithUnit(30, "分鐘"))
    }
}
