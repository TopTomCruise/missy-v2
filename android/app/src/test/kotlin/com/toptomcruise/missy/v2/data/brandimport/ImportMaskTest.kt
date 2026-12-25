package com.toptomcruise.missy.v2.data.brandimport

import kotlin.test.assertEquals
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #442：電話不離開手機。送雲端的名單只有代號，寫回雲端的名稱與備註裡沒有號碼。 */
class ImportMaskTest {
    private fun masked(text: String): String = ImportMask().mask(text)

    @Test
    fun `every way of writing a phone becomes one code and comes back unchanged`() {
        val phones = listOf(
            "0912345678", "0912-345-678", "0912 345 678", "0912.345.678", "0912／345／678", "０９１２３４５６７８", "912345678",
            "+886 912 345 678", "886-2-2712-3456", "(02)2712-3456", "（02）27123456 分機 12", "02-27123456#301", "2712 3456",
            "零九一二三四五六七八", "0912_345_678", "0912~345~678",
        )
        for (phone in phones) {
            val mask = ImportMask()
            val text = "陳老闆 $phone 下週再打"
            val out = mask.mask(text)
            assertEquals("陳老闆 〔電話1〕 下週再打", out, phone)
            assertEquals(text, mask.unmask(out), phone)
        }
    }

    @Test
    fun `two numbers in one cell stay two codes and the same number keeps its code`() {
        val mask = ImportMask()
        assertEquals("〔電話1〕、〔電話2〕", mask.mask("0912345678、0922333444"))
        assertEquals("打 〔電話2〕", mask.mask("打 0922333444"))
    }

    @Test
    fun `a date, a time or a row number next to a phone is not part of the phone`() {
        for ((text, out) in listOf(
            "0912-345-678 11/28 拜訪過" to "〔電話1〕 11/28 拜訪過",
            "11/28 0912-345-678" to "11/28 〔電話1〕",
            "2026/10/27 0912345678" to "2026/10/27 〔電話1〕",
            "0912345678 2026-10-27" to "〔電話1〕 2026-10-27",
            "02-2712-3456 10:30 打" to "〔電話1〕 10:30 打",
            "0912 345 678 2 位" to "〔電話1〕 2 位",
            "+886 912 345 678 12/1" to "〔電話1〕 12/1",
            "3. 0912345678" to "3. 〔電話1〕",
            "11/28\n0912345678" to "11/28\n〔電話1〕",
        )) {
            val mask = ImportMask()
            assertEquals(out, mask.mask(text), text)
            assertEquals(text, mask.unmask(out), text)
        }
        assertEquals("11/28 拜訪過", cloudSafe("0912-345-678 11/28 拜訪過"))
    }

    @Test
    fun `what follows a landline is not part of it`() {
        for ((text, out) in listOf(
            "02-2712-3456 0912-345-678" to "〔電話1〕 〔電話2〕",
            "02-2712-3456 3家分店" to "〔電話1〕 3家分店",
            "02 2712 3456 3家" to "〔電話1〕 3家",
            "(02)2712-3456 12 箱" to "〔電話1〕 12 箱",
            "03-345-6789 2位" to "〔電話1〕 2位",
            "03 345 6789 2位" to "〔電話1〕 2位",
            "037 123456 0912345678" to "〔電話1〕 〔電話2〕",
            "2712-3456 0912-345-678" to "〔電話1〕 〔電話2〕",
            "0912345678 02-2712-3456" to "〔電話1〕 〔電話2〕",
            "+886 912 345 678打" to "〔電話1〕打",
        )) {
            val mask = ImportMask()
            assertEquals(out, mask.mask(text), text)
            assertEquals(text, mask.unmask(out), text)
        }
    }

    @Test
    fun `eight digits written as one block are left for the model to judge by the column`() {
        assertEquals("〔號碼1〕", masked("27123456"))
        assertEquals("〔號碼1〕", masked("20261103"))
        assertEquals("電話 〔電話1〕", masked("電話 27123456"))
        assertEquals("〔電話1〕", masked("2712-3456"))
        assertEquals("打 找他", cloudSafe("打 27123456 找他"))
    }

    @Test
    fun `a local number before a surname that is also a unit stays on the phone`() {
        assertEquals("找 萬小姐", cloudSafe("找 2712-3456 萬小姐"))
    }

    @Test
    fun `only an email that carries a phone stays on the phone`() {
        for (held in listOf("0912345678@example.com", "a0912-345-678@example.com", "886912345678@example.com", "912345678@example.com", "0227123456@example.com", "27123456@example.com")) {
            assertTrue(emailCarriesPhone(held), held)
        }
        for (kept in listOf("wang19850312@example.com", "member20261103@example.com", "a1234567@example.com", "amy@example.com")) {
            assertFalse(emailCarriesPhone(kept), kept)
        }
    }

    @Test
    fun `long numbers that may not be phones still leave as codes, dates and short amounts stay`() {
        assertEquals("統編 〔號碼1〕", masked("統編 12345678"))
        assertEquals("2026-10-28 拜訪，預算 300 萬、50000 元", masked("2026-10-28 拜訪，預算 300 萬、50000 元"))
        val mask = ImportMask()
        assertEquals("預算 〔號碼1〕 元", mask.mask("預算 1,500,000 元"))
        assertEquals("預算 1,500,000 元", mask.unmask("預算 〔號碼1〕 元"))
    }

    @Test
    fun `text that already looks like a code is restored as typed`() {
        val mask = ImportMask()
        val text = "〔電話1〕和 0912345678"
        assertEquals(text, mask.unmask(mask.mask(text)))
    }

    @Test
    fun `what goes back to the cloud drops phone numbers and keeps everything else`() {
        for ((before, after) in listOf(
            "公司電話 02-2712-3456" to "公司電話",
            "王經理（0912-345-678）" to "王經理",
            "打 27123456 找他" to "打 找他",
            "電話912345678" to "電話",
            "禮盒 兩款，0912345678" to "禮盒 兩款",
            "0912345678" to "",
        )) {
            assertEquals(after, cloudSafe(before), before)
        }
        for (kept in listOf("預算 1,500,000 元", "統編 12345678", "匯款帳號 1234567890123", "2026-10-28 拜訪", "NT$ 2500000", "3 家分店，月訂 12 箱", "7-11 通路")) {
            assertEquals(kept, cloudSafe(kept), kept)
        }
    }

    @Property(seed = "442")
    fun `no written phone survives masking or cloud cleaning`(@ForAll("texts") sample: Sample) {
        val mask = ImportMask()
        val out = mask.mask(sample.text)
        val cleaned = cloudSafe(sample.text)
        assertFalse(sample.core in digits(out)) { "送出的名單帶著號碼：$out" }
        assertFalse(sample.core in digits(cleaned)) { "寫回雲端的字帶著號碼：$cleaned" }
        assertEquals(sample.text, mask.unmask(out))
    }

    data class Sample(val text: String, val core: String)

    private fun digits(text: String): String =
        text.replace(Regex("〔(?:電話|號碼)\\d+〕"), "|").mapNotNull { char ->
            when {
                char.isDigit() -> Character.getNumericValue(char).toString()
                char == '|' -> "|"
                else -> null
            }
        }.joinToString("")

    @Provide
    fun texts(): Arbitrary<Sample> {
        val separators = Arbitraries.of("", " ", "-", ".", "/", "‧", "·", "－", "　", " - ", "_")
        val tail = Arbitraries.strings().numeric().ofLength(8)
        val words = Arbitraries.of("", "陳老闆", "公司電話", "電話：", "聯絡 ", "山嵐茶行 ", "（手機）")
        val extension = Arbitraries.of("", " 分機 12", "#301", " 轉 8")
        return Combinators.combine(tail, separators, words, words, extension, Arbitraries.integers().between(0, 5)).`as` { d, s, before, after, ext, form ->
            val (a, b) = d.take(4) to d.drop(4)
            val phone = when (form) {
                0 -> "09${d.take(2)}$s${d.substring(2, 5)}$s${d.drop(5)}"
                1 -> "+886${s}9${d.take(2)}$s${d.substring(2, 5)}$s${d.drop(5)}"
                2 -> "02$s$a$s$b"
                3 -> "(07)$s$a$s$b"
                4 -> "9${d.take(2)}$s${d.substring(2, 5)}$s${d.drop(5)}"
                else -> "2${d.substring(1, 4)}$s$b"
            }
            val core = if (form == 5) "2${d.drop(1)}" else d.takeLast(8)
            Sample("$before $phone$ext $after", core)
        }
    }
}
