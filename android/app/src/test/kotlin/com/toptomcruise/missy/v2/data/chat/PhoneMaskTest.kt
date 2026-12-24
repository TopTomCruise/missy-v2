package com.toptomcruise.missy.v2.data.chat

import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/** 票 #374 技術決定 7：電話在手機換成代號才送出，回來再換回。號碼全虛構。 */
class PhoneMaskTest {
    private fun digits(text: String): String = text.map { if (it in '０'..'９') '0' + (it - '０') else it }
        .filter { it in '0'..'9' }.joinToString("")

    /** 一組號碼的各種寫法；`core` 是送出內容裡絕不能出現的那串數字。 */
    data class Phone(val written: String, val core: String)

    private fun number(length: Int): Arbitrary<String> = Arbitraries.strings().numeric().ofLength(length)

    private fun fullWidth(text: String): String = text.map {
        when (it) {
            in '0'..'9' -> '０' + (it - '0')
            '-' -> '－'
            '(' -> '（'
            ')' -> '）'
            '+' -> '＋'
            '#' -> '＃'
            ' ' -> '　'
            else -> it
        }
    }.joinToString("")

    @Provide
    fun phones(): Arbitrary<Phone> {
        val mobile = Combinators.combine(number(2), number(3), number(3), Arbitraries.of("", "-", " ")).`as` { a, b, c, s ->
            Phone("09$a$s$b$s$c", "09$a$b$c")
        }
        val landline = Combinators.combine(number(4), number(4), Arbitraries.of("02-%s-%s", "(02)%s-%s", "(02) %s %s", "02%s%s", "04-%s%s"))
            .`as` { a, b, shape -> Phone(shape.format(a, b), a + b) }
        val international = Combinators.combine(number(2), number(3), number(3), Arbitraries.of("+886 9%s %s %s", "+886-9%s-%s-%s", "+8869%s%s%s", "+886 (0)9%s %s%s"))
            .`as` { a, b, c, shape -> Phone(shape.format(a, b, c), a + b + c) }
        val extension = Combinators.combine(number(4), number(4), number(3), Arbitraries.of("#", " 分機 ", "分機", " 轉 ", " ext. "))
            .`as` { a, b, x, mark -> Phone("02-$a-$b$mark$x", a + b) }
        val local = Combinators.combine(Arbitraries.integers().between(2500, 8999), number(4), Arbitraries.of("-", " "))
            .`as` { a, b, s -> Phone("$a$s$b", "$a$b") }
        return Arbitraries.oneOf(mobile, landline, international, extension, local)
            .flatMap { phone -> Arbitraries.of(phone, Phone(fullWidth(phone.written), phone.core)) }
    }

    @Provide
    fun words(): Arbitrary<String> = Arbitraries.of("", "打給王經理 ", "電話是", "，下週再聯絡", "\n", "山霧美業的窗口：", "（手機）", "。", "請回撥 ")

    @Property(tries = 1000, seed = "374001")
    fun `送出的內容沒有號碼`(@ForAll("phones") first: Phone, @ForAll("phones") second: Phone, @ForAll("words") before: String, @ForAll("words") between: String) {
        val text = before + first.written + "，" + between + second.written + " 可以找他"

        val masked = PhoneMask().mask(text)

        assertFalse(digits(masked).contains(first.core), "$text → $masked")
        assertFalse(digits(masked).contains(second.core), "$text → $masked")
    }

    @Property(tries = 1000, seed = "374002")
    fun `換過去再換回來等於原文`(@ForAll("phones") phone: Phone, @ForAll("words") before: String, @ForAll("words") after: String, @ForAll noise: String) {
        // 使用者自己打了像代號的字，也要原樣回來。
        val text = before + "〔電話1〕" + phone.written + noise + after + "〔電話9〕"
        val mask = PhoneMask()

        assertEquals(text, mask.unmask(mask.mask(text)))
    }

    @Test
    fun 待辦拿掉號碼_換成電話兩個字_前後寫過就不重複() {
        val cases = mapOf(
            "打〔電話1〕給林經理" to "打電話給林經理",
            "打 〔電話1〕 給林經理" to "打電話給林經理",
            "打電話〔電話1〕給林經理" to "打電話給林經理",
            "打〔電話1〕電話給林經理" to "打電話給林經理",
            "打給〔電話1〕" to "打電話",
            "打電話給林經理（〔電話1〕）" to "打電話給林經理",
            "打電話給林經理 〔電話1〕" to "打電話給林經理",
            "打給林經理，電話：〔電話1〕" to "打給林經理",
            "記下林經理的手機〔電話1〕" to "記下林經理的手機",
            "打〔電話1〕或〔電話2〕確認" to "打電話確認",
            "傳簡訊到〔電話1〕" to "傳簡訊到電話",
            "問電話費 30 元" to "問電話費 30 元",
            "寄樣品給林經理（3 份）" to "寄樣品給林經理（3 份）",
        )
        assertEquals(cases.values.toList(), cases.keys.map(PhoneMask::withoutNumbers))
    }

    @Test
    fun `金額日期統編樓層版本號不換`() {
        val untouched = listOf(
            "預算 1,200,000 元", "報價 $500000", "NT$ 3000-5000", "預算 3000-5000 元", "2026-12-23 開會", "2026/12/23",
            "12月23日 14:30", "統編 12345678", "統編 03707901", "在 12 樓之 3", "版本 v1.2.3", "版本 2.10.0",
            "2024-2025 年度", "2024 2025 年度", "預算 3000 5000", "3000 5000 元", "卡號 4111 1111 1111 1111", "1,500-2000 之間", "訂單 10 箱", "第 1024 次", "0.5%", "5000萬",
        )
        for (text in untouched) assertEquals(text, PhoneMask().mask(text))
    }

    @Test
    fun `市話帶空白也不能送出去`() {
        val leaked = listOf("市話 2712 3456", "他電話是 2712 3456", "電話：２７１２　３４５６", "公司電話 (02) 2712 3456", "電話 2712-3456", "手機 0912 345 678")
            .map { it to PhoneMask().mask(it) }
            .filter { (_, masked) -> digits(masked.replace(Regex("〔電話\\d+〕"), "")).isNotEmpty() }

        assertEquals(emptyList<Any>(), leaked)
    }

    @Test
    fun `同一組號碼同一個代號，前後幾句共用一份對照`() {
        val mask = PhoneMask()

        val first = mask.mask("王經理 0912-345-678")
        val second = mask.mask("就打 0912-345-678，或 02-2712-3456")

        assertEquals("王經理 〔電話1〕", first)
        assertEquals("就打 〔電話1〕，或 〔電話2〕", second)
        assertEquals("回 0912-345-678 就好", mask.unmask("回 〔電話1〕 就好"))
    }

    @Test
    fun `號碼緊貼著逗號句號也換掉`() {
        for (text in listOf("找他，0900-000-000。", "找他,02-2712-3456,謝謝", "分機表.2712-3456.", "王經理、0900000000，0911000000", "2712-3456，0900000000")) {
            val masked = PhoneMask().mask(text)

            assertFalse(digits(masked).contains("2712") || digits(masked).contains("0900") || digits(masked).contains("0911"), "$text → $masked")
        }
    }

    @Test
    fun `分機跟號碼一起換掉`() {
        assertEquals("〔電話1〕 找他", PhoneMask().mask("(02)2712-3456 分機 123 找他"))
    }
}
