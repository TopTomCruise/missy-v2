package com.toptomcruise.missy.v2.ui

/** 聯絡人卡上的動作（票 #375）：對話和聯絡人頁是同一份。 */
interface ContactCardActions {
    /** 點了那一欄的字；[host] 是哪一張卡（「page」或「chat:訊息id」），只有那一張變成輸入框。 */
    fun edit(contactId: String, field: ContactField, host: String) = Unit
    fun type(contactId: String, field: ContactField, text: String) = Unit
    /** 離開那一欄就存；同一份字失敗過就不自己重送。 */
    fun leave(contactId: String, field: ContactField, host: String) = Unit
    /** 按「完成」或「再試一次」。 */
    fun save(contactId: String, field: ContactField) = Unit
    /** 不改了。 */
    fun cancel(contactId: String, field: ContactField) = Unit
    fun toggleMore(contactId: String) = Unit
    fun setBrands(contactId: String, brandIds: List<String>, newNames: List<String>) = Unit
    fun cancelBrands(contactId: String) = Unit

    object None : ContactCardActions
}

/** 一位聯絡人在卡片上的樣子；每個畫面讀同一份。 */
data class ContactCardState(
    val contactId: String,
    val values: Map<ContactField, String>,
    val edits: Map<ContactField, ContactFieldEditView> = emptyMap(),
    val brandIds: List<String> = emptyList(),
    val knownBrands: List<KnownBrandView> = emptyList(),
    val brandEdit: ContactBrandEditView? = null,
    val expanded: Boolean = false,
)

/** [focus]＝使用者剛點開這一欄，游標放進去。 */
data class ContactFieldEditView(
    val text: String,
    val saving: Boolean = false,
    val error: String? = null,
    val focus: Boolean = false,
    val host: String? = null,
)

/** 同一個畫面上的另一張卡（同一位在對話裡有兩張時）。換到另一個畫面不算，那邊要看得到沒存的字。 */
internal fun otherCard(owner: String?, host: String): Boolean =
    owner != null && owner != host && owner.substringBefore(':') == host.substringBefore(':')

data class ContactBrandEditView(
    val brandIds: List<String>,
    val newNames: List<String>,
    val saving: Boolean = false,
    val error: String? = null,
)
