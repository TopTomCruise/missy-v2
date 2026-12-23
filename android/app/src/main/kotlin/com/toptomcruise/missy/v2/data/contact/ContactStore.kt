package com.toptomcruise.missy.v2.data.contact

/** 票 #230：畫面的聯絡人動作只經過這一個介面；正式路徑接 Vault，測試可注入失敗。 */
interface ContactStore {
    fun allContacts(): List<Contact>
    fun contactsForBrand(brandId: String): List<Contact>
    fun contact(contactId: String): Contact?
    fun createContact(draft: ContactDraft): ContactWriteResult
    /** 雲端剛建立成功要寫回本機：同一個 cloud_contact_id 若已被背景 Pull 寫入，同一交易補回本機欄位而不是重插。 */
    fun saveCloudCreatedContact(draft: ContactDraft): ContactWriteResult = createContact(draft)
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

    fun problems(
        name: String,
        brandIds: List<String>,
        phone: String,
        companyPhone: String,
        lineName: String,
        email: String,
        origin: ContactOrigin = ContactOrigin.MANUAL,
    ): List<ContactProblem> {
        val out = mutableListOf<ContactProblem>()
        if (name.isBlank() && !origin.allowsBlankName) out += ContactProblem.NAME_REQUIRED
        if (brandIds.none { it.isNotBlank() }) out += ContactProblem.BRAND_REQUIRED
        if (origin.requiresContactMethod && listOf(phone, companyPhone, lineName, email).all { it.isBlank() }) out += ContactProblem.CONTACT_METHOD_REQUIRED
        if (email.isNotBlank() && !emailValid(email)) out += ContactProblem.EMAIL_INVALID
        return out
    }
}


/** 記住建立的通話聯絡人姓名可之後再補，不阻擋儲存；手動新增仍要姓名。 */
val ContactOrigin.allowsBlankName: Boolean
    get() = this == ContactOrigin.PHONE_REMEMBER || this == ContactOrigin.LINE_REMEMBER

/** 票 #375：對話裡只說得出名字也先建，聯絡方式之後點卡片補。 */
val ContactOrigin.requiresContactMethod: Boolean
    get() = this != ContactOrigin.CHAT
