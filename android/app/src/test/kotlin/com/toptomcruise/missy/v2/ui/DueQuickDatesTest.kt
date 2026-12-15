package com.toptomcruise.missy.v2.ui

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 改期限的快捷日期：明天、這週五、下週一、下週五（一週從星期一開始），
 * 去重、去掉今天以前（含今天）與跟目前期限同一天的，留前三個。
 * 日期固定，涵蓋星期四、五、六、日、一與跨年。
 */
class DueQuickDatesTest {
    private fun labels(today: String, due: String? = null): List<String> =
        DueQuickDates.options(LocalDate.parse(today), due?.let(LocalDate::parse)).map { it.label }

    @Test
    fun `星期一是明天這週五下週一`() {
        assertEquals(
            listOf("明天（12月15日）", "這週五（12月18日）", "下週一（12月21日）"),
            labels("2026-12-14"),
        )
    }

    @Test
    fun `星期四的明天就是這週五只留一次`() {
        assertEquals(
            listOf("明天（12月18日）", "下週一（12月21日）", "下週五（12月25日）"),
            labels("2026-12-17"),
        )
    }

    @Test
    fun `星期五不把今天當選項`() {
        assertEquals(
            listOf("明天（12月19日）", "下週一（12月21日）", "下週五（12月25日）"),
            labels("2026-12-18"),
        )
    }

    @Test
    fun `星期六的這週五是昨天`() {
        assertEquals(
            listOf("明天（12月20日）", "下週一（12月21日）", "下週五（12月25日）"),
            labels("2026-12-19"),
        )
    }

    @Test
    fun `星期日只剩兩個不重複的日期`() {
        assertEquals(
            listOf("明天（12月21日）", "下週五（12月25日）"),
            labels("2026-12-20"),
        )
    }

    @Test
    fun `跨年的日期照樣帶月份`() {
        assertEquals(
            listOf("明天（12月29日）", "這週五（1月1日）", "下週一（1月4日）"),
            labels("2026-12-28"),
        )
    }

    @Test
    fun `跟目前期限同一天不列`() {
        assertEquals(
            listOf("明天（12月15日）", "下週一（12月21日）", "下週五（12月25日）"),
            labels("2026-12-14", "2026-12-18"),
        )
    }

    @Test
    fun `不硬湊到三個`() {
        assertEquals(
            listOf("明天（12月21日）"),
            labels("2026-12-20", "2026-12-25"),
        )
    }
}
