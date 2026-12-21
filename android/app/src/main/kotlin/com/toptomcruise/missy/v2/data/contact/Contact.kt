package com.toptomcruise.missy.v2.data.contact

/** 聯絡人來源（票 #232）：記住建立的姓名可空；手動新增仍必填姓名。 */
enum class ContactOrigin { CARD, MANUAL, PHONE_REMEMBER, LINE_REMEMBER }

/** 都存在這支手機的 Vault（票 #191）：只以 brand_id 認品牌，顯示名稱改動不影響。 */
data class Contact(
    val id: String,
    val name: String,
    val brandIds: List<String>,
    val phone: String? = null,
    val companyPhone: String? = null,
    val phoneExtension: String? = null,
    val lineName: String? = null,
    val email: String? = null,
    val company: String? = null,
    val title: String? = null,
    val taxId: String? = null,
    val origin: ContactOrigin = ContactOrigin.MANUAL,
)

/** 新增或修改時呼叫端填的欄位；id 由 Vault 配。 */
data class ContactDraft(
    val name: String,
    val brandIds: List<String>,
    val phone: String? = null,
    val companyPhone: String? = null,
    val phoneExtension: String? = null,
    val lineName: String? = null,
    val email: String? = null,
    val company: String? = null,
    val title: String? = null,
    val taxId: String? = null,
    val origin: ContactOrigin = ContactOrigin.MANUAL,
)

enum class ContactProblem {
    NAME_REQUIRED,
    BRAND_REQUIRED,
    CONTACT_METHOD_REQUIRED,
    EMAIL_INVALID,
}

sealed interface ContactWriteResult {
    data class Saved(val contact: Contact) : ContactWriteResult
    data class Existing(val contact: Contact) : ContactWriteResult
    data class Invalid(val problem: ContactProblem) : ContactWriteResult
    data object NotFound : ContactWriteResult
}

/** 配對只回答三種：剛好一個品牌、多個候選（排序過、不代選）、找不到。 */
sealed interface ContactBrandMatch {
    data class Single(val brandId: String) : ContactBrandMatch
    data class Multiple(val brandIds: List<String>) : ContactBrandMatch
    data object NotFound : ContactBrandMatch
}
