package com.toptomcruise.missy.v2.designsystem

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class MissyTypesettingTest {
    private val wj = WORD_JOINER.toString()

    @Test
    fun `binds the last two characters of a Chinese line`() {
        assertEquals("先回覆山嵐的報${wj}價", noOrphan("先回覆山嵐的報價"))
    }

    @Test
    fun `trailing punctuation and closing quotes ride with the last two characters`() {
        assertEquals("他說「下週三${wj}見${wj}。${wj}」", noOrphan("他說「下週三見。」"))
        assertEquals("已寄出${wj}了${wj}。", noOrphan("已寄出了。"))
    }

    @Test
    fun `is idempotent`() {
        val once = noOrphan("先回覆山嵐的報價。")
        assertEquals(once, noOrphan(once))
    }

    @Test
    fun `short text is bound whole and a single character is left alone`() {
        assertEquals("好${wj}。", noOrphan("好。"))
        assertEquals("好", noOrphan("好"))
        assertEquals("", noOrphan(""))
    }

    @Test
    fun `a space inside the bound tail becomes a no-break space`() {
        val result = noOrphan("見面 OK")
        assertEquals("見面 O${wj}K", result)
        assertEquals("約 3$NO_BREAK_SPACE${wj}天", noOrphan("約 3 天"))
    }

    @Test
    fun `does not split an emoji cluster`() {
        val text = "做好了👍🏽"
        val result = noOrphan(text)
        assertTrue(result.endsWith("了${wj}👍🏽"))
        assertFalse(result.contains("👍$wj"))
    }

    @Test
    fun `meta line binds separators with no-break spaces and drops blanks`() {
        assertEquals("10月28日（三）$NO_BREAK_SPACE·${NO_BREAK_SPACE}和山嵐", metaLine(listOf("10月28日（三）", " ", null, "和山嵐")))
        assertEquals("", metaLine(listOf(null, "")))
    }

    @Test
    fun `number and unit never split`() {
        assertEquals("30${NO_BREAK_SPACE}分鐘", numberWithUnit(30, "分鐘"))
    }
}
