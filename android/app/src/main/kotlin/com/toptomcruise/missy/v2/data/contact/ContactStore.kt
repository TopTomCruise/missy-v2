package com.toptomcruise.missy.v2.data.contact

/** 票 #230：畫面的聯絡人動作只經過這一個介面；正式路徑接 Vault，測試可注入失敗。 */
interface ContactStore {
    fun allContacts(): List<Contact>
    fun contactsForBrand(brandId: String): List<Contact>
    fun contact(contactId: String): Contact?
    fun createContact(draft: ContactDraft): ContactWriteResult
    fun updateContact(contactId: String, draft: ContactDraft): ContactWriteResult
    fun deleteContact(contactId: String): Boolean
    fun restoreContact(contact: Contact): ContactWriteResult
}

data class KnownBrand(val id: String, val name: String)

/** 表單缺欄位與 Email 格式：跟 Vault 的規則同一個答案，畫面不自己另算一套。 */
object ContactRules {
    private val emailPattern = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun emailValid(raw: String): Boolean {
        val email = raw.trim()
        if (!emailPattern.matches(email)) return false
        val domain = email.substringAfter('@')
        return domain.isNotEmpty() && !domain.startsWith('.') && !domain.endsWith('.') && ".." !in domain
    }

    fun problems(name: String, brandIds: List<String>, phone: String, companyPhone: String, lineName: String, email: String): List<ContactProblem> {
        val out = mutableListOf<ContactProblem>()
        if (name.isBlank()) out += ContactProblem.NAME_REQUIRED
        if (brandIds.none { it.isNotBlank() }) out += ContactProblem.BRAND_REQUIRED
        if (listOf(phone, companyPhone, lineName, email).all { it.isBlank() }) out += ContactProblem.CONTACT_METHOD_REQUIRED
        if (email.isNotBlank() && !emailValid(email)) out += ContactProblem.EMAIL_INVALID
        return out
    }
}
