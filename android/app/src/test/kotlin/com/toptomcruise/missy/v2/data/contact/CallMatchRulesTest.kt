package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 票 #232：電話／LINE 名稱配對只回答候選品牌；公司電話只用來認品牌，不認人。 */
class CallMatchRulesTest {
    private val live = setOf("brand_a", "brand_b", "brand_c")

    @Test
    fun `手機號碼配到剛好一個品牌與同一位聯絡人`() {
        val lin = Contact(id = "c_lin", name = "林彥廷", brandIds = listOf("brand_a"), phone = "0912-345-678")
        val out = CallMatchRules.match(listOf(lin), CallSource.PHONE_CALL, "+886 912 345 678", null, live)!!
        assertEquals(listOf("brand_a"), out.candidateBrandIds)
        assertEquals("c_lin", out.matchedContactId)
        assertEquals(CallMatchedBy.PHONE, out.matchedBy)
        assertNull(out.pendingPhone)
    }

    @Test
    fun `公司電話只用來認品牌不算同一位也不進待記住`() {
        val a = Contact(id = "c_a", name = "業務甲", brandIds = listOf("brand_a"), companyPhone = "02-2345-6789")
        val b = Contact(id = "c_b", name = "業務乙", brandIds = listOf("brand_b"), companyPhone = "0223456789")
        val out = CallMatchRules.match(listOf(a, b), CallSource.PHONE_CALL, "+886 2 2345 6789", null, live)!!
        assertEquals(listOf("brand_a", "brand_b"), out.candidateBrandIds)
        assertNull(out.matchedContactId, "公司電話不是同一位")
        assertNull(out.pendingPhone, "公司電話已認品牌，不問記住")
        assertEquals(ContactBrandMatch.Multiple(listOf("brand_a", "brand_b")), ContactMatcher.matchPhone(listOf(a, b), "02-2345-6789", liveBrandIds = live))
    }

    @Test
    fun `同一支手機屬於多個品牌時列候選且已存聯絡人`() {
        val lin = Contact(id = "c_lin", name = "林彥廷", brandIds = listOf("brand_b", "brand_a"), phone = "0912-345-678")
        val out = CallMatchRules.match(listOf(lin), CallSource.PHONE_CALL, "0912-345-678", null, live)!!
        assertEquals(listOf("brand_a", "brand_b"), out.candidateBrandIds)
        assertEquals("c_lin", out.matchedContactId)
    }

    @Test
    fun `沒存過的號碼沒有候選只留手機待記住`() {
        val out = CallMatchRules.match(emptyList(), CallSource.PHONE_CALL, "0900-000-123", null, live)!!
        assertEquals(emptyList<String>(), out.candidateBrandIds)
        assertNull(out.matchedContactId)
        assertEquals("0900000123", out.pendingPhone)
        assertNull(out.pendingLine)
    }

    @Test
    fun `LINE 名稱正規化後配對可屬多個品牌且可重複`() {
        val a = Contact(id = "c_a", name = "甲", brandIds = listOf("brand_a"), lineName = " 小周 ")
        val b = Contact(id = "c_b", name = "乙", brandIds = listOf("brand_b"), lineName = "小周")
        val out = CallMatchRules.match(listOf(a, b), CallSource.LINE_CALL, null, "  小周  ", live)!!
        assertEquals(listOf("brand_a", "brand_b"), out.candidateBrandIds)
        assertNull(out.matchedContactId, "同一 LINE 名稱有兩位，不猜是哪位")
        assertEquals(CallMatchedBy.LINE_NAME, out.matchedBy)
        assertNull(out.pendingLine)
    }

    @Test
    fun `LINE 名稱只有一位時配到該品牌與姓名`() {
        val lin = Contact(id = "c_lin", name = "林彥廷", brandIds = listOf("brand_a"), lineName = "彥廷 Lin")
        val out = CallMatchRules.match(listOf(lin), CallSource.LINE_CALL, null, " 彥廷 Lin ", live)!!
        assertEquals(listOf("brand_a"), out.candidateBrandIds)
        assertEquals("c_lin", out.matchedContactId)
    }

    @Test
    fun `沒存的 LINE 名稱留名稱待記住且空白不算`() {
        val out = CallMatchRules.match(emptyList(), CallSource.LINE_CALL, null, " 小周 ", live)!!
        assertEquals(emptyList<String>(), out.candidateBrandIds)
        assertEquals("小周", out.pendingLine)
        assertNull(CallMatchRules.match(emptyList(), CallSource.LINE_CALL, null, "   ", live))
        assertNull(CallMatchRules.match(emptyList(), CallSource.PHONE_CALL, "123", null, live))
    }

    @Test
    fun `記住建立姓名可空但手動新增仍要姓名`() {
        val vault = testVault()
        val saved = vault.createContact(
            ContactDraft(name = "", brandIds = listOf("brand_a"), phone = "0900-000-123", origin = ContactOrigin.PHONE_REMEMBER),
        ) as ContactWriteResult.Saved
        assertEquals("", saved.contact.name)
        assertEquals(ContactOrigin.PHONE_REMEMBER, vault.contact(saved.contact.id)?.origin)
        assertEquals(
            ContactWriteResult.Invalid(ContactProblem.NAME_REQUIRED),
            vault.createContact(ContactDraft(name = "", brandIds = listOf("brand_a"), phone = "0900-000-124")),
        )
        val line = vault.createContact(
            ContactDraft(name = "", brandIds = listOf("brand_a"), lineName = "小周", origin = ContactOrigin.LINE_REMEMBER),
        ) as ContactWriteResult.Saved
        assertEquals("小周", vault.contact(line.contact.id)?.lineName)
    }
}
