package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.CreateContact
import com.toptomcruise.missy.v2.MutationRef
import java.util.Locale

/** 聯絡人來源（票 #232）：記住建立的姓名可空；手動新增仍必填姓名。 */
enum class ContactOrigin { CARD, MANUAL, PHONE_REMEMBER, LINE_REMEMBER, CHAT }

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
    val cloudContactId: String? = null,
    val cloudRevision: Long = 0,
    val cloudSyncProblem: String? = null,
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
    val cloudContactId: String? = null,
    val cloudRevision: Long = 0,
    val cloudSyncProblem: String? = null,
)

/** 雲端清單的一筆（GET /v1/contacts）：只有品牌、稱呼、Email、職稱，絕無電話。 */
data class CloudContact(
    val contactId: String,
    val brandIds: List<String>,
    val name: String,
    val email: String,
    val title: String,
    val revision: Long,
)

/**
 * 手機唯一產生雲端新增請求的純轉換：只複製 brandIds、name、email、title，
 * 電話、公司電話、分機、LINE、公司、統編與名片永遠不會進到請求本文。
 */
fun Contact.toCloudPayload(workspaceId: String, clientMutationId: String): CreateContact =
    CreateContact.newBuilder()
        .setMutation(
            MutationRef.newBuilder()
                .setWorkspaceId(workspaceId)
                .setClientMutationId(clientMutationId)
                .setEntityId(workspaceId)
                .setBaseRevision(0),
        )
        .addAllBrandIds(brandIds.map(String::trim).filter(String::isNotEmpty).distinct().sorted())
        .setName(name.trim())
        .setEmail(email.orEmpty().trim().lowercase(Locale.ROOT))
        .setTitle(title.orEmpty().trim())
        .build()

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
