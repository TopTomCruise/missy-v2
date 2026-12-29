package com.toptomcruise.missy.v2.data.contact

/** 通話配對來源（票 #232）：只存在手機的 Vault，不進雲端草稿或請求。 */
enum class CallSource { PHONE_CALL, LINE_CALL }
enum class CallMatchedBy { PHONE, LINE_NAME }

/** 票 #541：通話草稿自動預填狀態（只留手機）。 */
enum class CallPrefillState {
    NONE,
    AUTO_CREATED,
    AUTO_DISAMBIGUATE,
    USER_CONFIRMED,
    USER_UNDONE,
    USER_DECLINED,
    USER_OVERRIDDEN;

    fun isTerminalByUser(): Boolean =
        this == USER_CONFIRMED || this == USER_UNDONE || this == USER_DECLINED || this == USER_OVERRIDDEN

    companion object {
        fun fromStored(raw: String?): CallPrefillState =
            entries.firstOrNull { it.name == raw } ?: NONE
    }
}

/** 一通的通話配對結果；電話／LINE 正規化值只在待記住時暫留，選擇不記或原音到期就清掉。 */
data class LocalCallMatchRecord(
    val recordingId: String, val source: CallSource, val matchedContactId: String? = null,
    val matchedBy: CallMatchedBy? = null, val phoneNorm: String? = null, val lineNameNorm: String? = null,
    val candidateBrandIds: List<String> = emptyList(), val chosenBrandId: String? = null,
    val rememberPrompted: Boolean = false, val rememberedContactId: String? = null, val brandOverrideFrom: String? = null,
    val prefillState: CallPrefillState = CallPrefillState.NONE,
    val brandAutoPrefilled: Boolean = false,
    val suggestedName: String? = null,
    val suggestedOptions: List<String> = emptyList(),
    val candidateContactIds: List<String> = emptyList(),
    val contactInitialName: String? = null,
    val contactInitialHash: String? = null,
)

/** 票 #232：電話／LINE 名稱配對；公司電話只用來認品牌，不認人。 */
object CallMatchRules {
    data class Outcome(
        val source: CallSource, val normalizedPhone: String?, val normalizedLine: String?,
        val matchedContactId: String?, val matchedBy: CallMatchedBy, val candidateBrandIds: List<String>,
        val pendingPhone: String?, val pendingLine: String?,
    )

    fun cleanLineName(raw: String?): String? {
        val text = raw?.trim()?.replace(Regex("\\s+"), " ")?.takeIf { it.isNotEmpty() } ?: return null
        return text.takeUnless { t -> t.any { it.isISOControl() } }?.take(64)
    }

    fun match(contacts: List<Contact>, source: CallSource, rawPhone: String?, rawLineName: String?, liveBrandIds: Set<String>): Outcome? =
        when (source) {
            CallSource.PHONE_CALL -> {
                val wanted = ContactMatcher.normalizePhone(rawPhone) ?: return null
                val brands = when (val r = ContactMatcher.matchPhone(contacts, rawPhone.orEmpty(), liveBrandIds = liveBrandIds)) {
                    is ContactBrandMatch.Single -> listOf(r.brandId)
                    is ContactBrandMatch.Multiple -> r.brandIds
                    ContactBrandMatch.NotFound -> emptyList()
                }
                Outcome(
                    source, wanted, null,
                    contacts.singleOrNull { ContactMatcher.normalizePhone(it.phone) == wanted }?.id,
                    CallMatchedBy.PHONE, brands, wanted.takeIf { brands.isEmpty() }, null,
                )
            }
            CallSource.LINE_CALL -> {
                val wanted = ContactMatcher.normalizeLine(cleanLineName(rawLineName)) ?: return null
                val matched = contacts.filter { ContactMatcher.normalizeLine(it.lineName) == wanted }
                val brands = when (val r = ContactMatcher.matchLine(contacts, wanted, liveBrandIds)) {
                    is ContactBrandMatch.Single -> listOf(r.brandId)
                    is ContactBrandMatch.Multiple -> r.brandIds
                    ContactBrandMatch.NotFound -> emptyList()
                }
                Outcome(
                    source, null, wanted, matched.singleOrNull()?.id, CallMatchedBy.LINE_NAME,
                    brands, null, wanted.takeIf { brands.isEmpty() },
                )
            }
        }

    /**
     * 這一位是 Missy 從某一通建的、而使用者把那一通的品牌改正過：回改正後的品牌（票 #541）。
     * 還在 4 秒窗、改回原品牌、或已復原的都不算。
     */
    fun correctedBrand(matches: List<LocalCallMatchRecord>, contactId: String?): String? = matches.firstOrNull {
        contactId != null && it.rememberedContactId == contactId && it.contactInitialName != null &&
            it.brandOverrideFrom != null && it.brandOverrideFrom != it.chosenBrandId && it.prefillState != CallPrefillState.USER_UNDONE
    }?.chosenBrandId

    /** 同一位有好幾個品牌時只列候選、不代選；只有使用者改正過的那一個（[correctedBrandId]）可以直接選。 */
    fun toRecord(recordingId: String, outcome: Outcome, correctedBrandId: String? = null): LocalCallMatchRecord = LocalCallMatchRecord(
        recordingId = recordingId, source = outcome.source, matchedContactId = outcome.matchedContactId,
        matchedBy = outcome.matchedBy, phoneNorm = outcome.pendingPhone, lineNameNorm = outcome.pendingLine,
        candidateBrandIds = outcome.candidateBrandIds,
        chosenBrandId = outcome.candidateBrandIds.singleOrNull() ?: correctedBrandId?.takeIf { it in outcome.candidateBrandIds },
    )
}
