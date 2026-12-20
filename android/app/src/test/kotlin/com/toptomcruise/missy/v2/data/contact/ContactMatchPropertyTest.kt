package com.toptomcruise.missy.v2.data.contact

import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import org.junit.jupiter.api.Assertions.assertEquals
import kotlin.random.Random

/** 配對規則的隨機測試：固定種子，寫法不同或新增順序不同都不能改變答案。 */
class ContactMatchPropertyTest {
    @Property(tries = 80, seed = "20261220")
    fun `同一支電話不同寫法配對結果一定相同`(
        @ForAll @IntRange(min = 10000000, max = 99999999) subscriber: Int,
        @ForAll @IntRange(min = 0, max = 8) styleA: Int,
        @ForAll @IntRange(min = 0, max = 8) styleB: Int,
    ) {
        val local = "09$subscriber"
        val phoneA = formatMobile(local, styleA)
        val phoneB = formatMobile(local, styleB)
        val live = setOf("brand_a")

        assertEquals(local, ContactMatcher.normalizePhone(phoneA), "寫法 $styleA 要收斂成同一支")
        assertEquals(local, ContactMatcher.normalizePhone(phoneB), "寫法 $styleB 要收斂成同一支")
        val storedA = Contact(id = "c_a", name = "甲", brandIds = listOf("brand_a"), phone = phoneA)
        val storedB = Contact(id = "c_b", name = "甲", brandIds = listOf("brand_a"), phone = phoneB)
        val resultA = ContactMatcher.matchPhone(listOf(storedA), phoneB, liveBrandIds = live)
        val resultB = ContactMatcher.matchPhone(listOf(storedB), phoneA, liveBrandIds = live)
        assertEquals(ContactBrandMatch.Single("brand_a"), resultA)
        assertEquals(resultA, resultB)
    }

    @Property(tries = 60, seed = "20261221")
    fun `聯絡人新增順序不影響配對結果`(@ForAll @IntRange(min = 0, max = 9999) orderSeed: Int) {
        val contacts = listOf(
            Contact(
                id = "c1",
                name = "甲",
                brandIds = listOf("brand_b"),
                companyPhone = "02-2345-6789",
                phoneExtension = "101",
            ),
            Contact(
                id = "c2",
                name = "乙",
                brandIds = listOf("brand_c", "brand_a"),
                companyPhone = "0223456789",
                phoneExtension = "102",
            ),
            Contact(id = "c3", name = "丙", brandIds = listOf("brand_a"), lineName = "  Amy  "),
            Contact(id = "c4", name = "丁", brandIds = listOf("brand_d"), email = "Ding@Example.com"),
        )
        val live = setOf("brand_a", "brand_b", "brand_c", "brand_d", "brand_deleted")
        val shuffled = contacts.shuffled(Random(orderSeed))
        fun results(list: List<Contact>): List<ContactBrandMatch> = listOf(
            ContactMatcher.matchPhone(list, "+886 2 2345 6789", liveBrandIds = live),
            ContactMatcher.matchPhone(list, "02-2345-6789", "102", live),
            ContactMatcher.matchLine(list, "  Amy  ", live),
            ContactMatcher.matchEmail(list, "ding@example.com", live),
            ContactMatcher.matchEmail(list, "missing@example.com", live),
        )

        val expected = listOf(
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_b", "brand_c")),
            ContactBrandMatch.Multiple(listOf("brand_a", "brand_c")),
            ContactBrandMatch.Single("brand_a"),
            ContactBrandMatch.Single("brand_d"),
            ContactBrandMatch.NotFound,
        )
        assertEquals(expected, results(contacts))
        assertEquals(expected, results(shuffled), "新增順序（$orderSeed）不能改變答案")
    }

    private fun formatMobile(local: String, style: Int): String {
        val national = local.substring(1)
        return when (style) {
            0 -> local
            1 -> "${local.substring(0, 4)}-${local.substring(4, 7)}-${local.substring(7)}"
            2 -> "${local.substring(0, 4)} ${local.substring(4, 7)} ${local.substring(7)}"
            3 -> "(${local.substring(0, 4)}) ${local.substring(4, 7)}-${local.substring(7)}"
            4 -> "+886 ${national.substring(0, 3)} ${national.substring(3, 6)} ${national.substring(6)}"
            5 -> "+886-${national.substring(0, 3)}-${national.substring(3, 6)}-${national.substring(6)}"
            6 -> "+886 (0)${national.substring(0, 3)}-${national.substring(3, 6)}-${national.substring(6)}"
            7 -> "＋８８６ " + fullwidth(national.substring(0, 3)) + " " + fullwidth(national.substring(3, 6)) + " " + fullwidth(national.substring(6))
            else -> "${local.substring(0, 4)}.${local.substring(4, 7)}.${local.substring(7)}"
        }
    }

    private fun fullwidth(digits: String): String =
        digits.map { ('０'.code + (it - '0')).toChar() }.joinToString("")
}
