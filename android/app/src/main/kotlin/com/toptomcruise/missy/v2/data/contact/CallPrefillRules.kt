package com.toptomcruise.missy.v2.data.contact

import com.toptomcruise.missy.v2.CounterpartConfidence
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * 票 #541：通話草稿品牌／商機／對方聯絡人自動預填的純規則。
 * 所有「要不要填、要不要問、要不要留空、復原時該刪還是留」都只寫在這裡，資料層與測試共用同一份。
 */
object CallPrefillRules {
    private const val MAX_NAME_CHARS = 40
    private const val MAX_OPTIONS = 4

    /**
     * 只有「非私人、LINE 通話、本機聯絡人比對不到、使用者還沒拒絕／復原／覆寫」時，
     * 才把 LINE 顯示名稱暫時帶進「整理這份草稿」的請求給模型判斷一次。
     * 電話號碼永遠不走這裡、永遠不上雲。
     */
    fun lineNameForDraftRequest(
        match: LocalCallMatchRecord?,
        judgementOutcome: CallJudgementOutcome?,
        draftDeleted: Boolean,
        skipHeld: Boolean,
    ): String? {
        if (match == null) return null
        if (match.source != CallSource.LINE_CALL) return null
        if (draftDeleted || skipHeld) return null
        if (judgementOutcome == CallJudgementOutcome.PERSONAL || judgementOutcome == CallJudgementOutcome.SKIP_RULE) return null
        // 已存聯絡人比對得到的照舊以手機比對為準，不送 LINE 名稱。
        if (match.matchedContactId != null || match.candidateBrandIds.isNotEmpty()) return null
        if (match.prefillState.isTerminalByUser() || match.rememberPrompted) return null
        return CallMatchRules.cleanLineName(match.lineNameNorm)
    }

    /** 姓名／稱呼正規化：NFKC、壓縮空白、小寫，用來偵測「同一品牌已有同名或同稱呼的人」。 */
    fun normalizeName(raw: String?): String =
        raw?.let { Normalizer.normalize(it, Normalizer.Form.NFKC) }
            ?.trim()
            ?.replace(Regex("\\s+"), " ")
            ?.lowercase(Locale.ROOT)
            .orEmpty()

    /** 聯絡人當下所有欄位的指紋：復原時用來判斷使用者有沒有改過名字或補過任何資料。 */
    fun contactSnapshotHash(contact: Contact): String {
        val raw = listOf(
            contact.name.trim(),
            contact.brandIds.map(String::trim).filter(String::isNotEmpty).distinct().sorted().joinToString(","),
            contact.phone.orEmpty().trim(),
            contact.companyPhone.orEmpty().trim(),
            contact.phoneExtension.orEmpty().trim(),
            contact.lineName.orEmpty().trim(),
            contact.email.orEmpty().trim().lowercase(Locale.ROOT),
            contact.company.orEmpty().trim(),
            contact.title.orEmpty().trim(),
            contact.taxId.orEmpty().trim(),
        ).joinToString("\u001f")
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    sealed interface PrefillAction {
        /** 不做任何自動修改（已配對、使用者處理過、私人通話、或沒有可填資料）。 */
        data object None : PrefillAction

        /** 只更新 match 列（例如：知道人不知道品牌先暫存姓名、自動填了品牌但姓名留空、或存低把握選項）。 */
        data class UpdateMatch(val updated: LocalCallMatchRecord) : PrefillAction

        /** 自動建立一位新聯絡人並更新 match 列（必須在同一本機交易內執行）。 */
        data class AutoCreateContact(
            val draft: ContactDraft,
            val updatedMatch: LocalCallMatchRecord,
        ) : PrefillAction

        /** 已經有一位同電話／同 LINE 名稱的聯絡人：直接連結，不建重複。 */
        data class LinkExistingContact(
            val contactId: String,
            val updatedMatch: LocalCallMatchRecord,
        ) : PrefillAction
    }

    fun plan(
        match: LocalCallMatchRecord,
        draft: Draft,
        existingContacts: List<Contact>,
        liveBrandIds: Set<String>,
        isPersonal: Boolean = false,
    ): PrefillAction {
        // 1. 電話或 LINE 名稱已對到已存聯絡人 → 一律以手機比對為準，模型猜的不同也不蓋過。
        if (match.matchedContactId != null || match.candidateBrandIds.isNotEmpty()) return PrefillAction.None
        // 2. 使用者改過、復原過、確認過或按過「先不要」→ 不再自動填回。
        if (match.prefillState.isTerminalByUser()) return PrefillAction.None
        if (match.rememberedContactId != null) return PrefillAction.None
        if (match.rememberPrompted && match.prefillState == CallPrefillState.NONE) return PrefillAction.None
        // 3. 私人通話 → 不建聯絡人，不自動填品牌。
        if (isPersonal) return PrefillAction.None

        // 4. 品牌決定：已有 chosenBrandId 沿用；否則模型有把握的既有／#510 新建品牌直接填。
        var nextBrandId = match.chosenBrandId
        var brandAutoPrefilled = match.brandAutoPrefilled
        val modelBrandValid = draft.brandId.isNotBlank() &&
            draft.brandDisplayName.isNotBlank() &&
            draft.brandDisplayName != "未命名品牌" &&
            draft.brandAssignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED &&
            (liveBrandIds.isEmpty() || draft.brandId in liveBrandIds)
        if (nextBrandId == null && modelBrandValid) {
            nextBrandId = draft.brandId
            brandAutoPrefilled = true
        }

        // 5. 模型給的對方姓名／把握程度／選項（也接續先前「知道人、不知道品牌」暫存的 suggestedName）。
        val suggested = if (draft.hasSuggestedCounterpart()) draft.suggestedCounterpart else null
        val highName = suggested
            ?.takeIf { it.confidence == CounterpartConfidence.COUNTERPART_CONFIDENCE_HIGH && it.optionsCount == 0 }
            ?.name?.trim()?.take(MAX_NAME_CHARS)?.takeIf { it.isNotEmpty() }
            ?: match.suggestedName?.trim()?.take(MAX_NAME_CHARS)?.takeIf { it.isNotEmpty() }
        val options = suggested
            ?.optionsList
            .orEmpty()
            .map { it.trim().take(MAX_NAME_CHARS) }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_OPTIONS)

        val baseUpdated = match.copy(
            chosenBrandId = nextBrandId,
            brandAutoPrefilled = brandAutoPrefilled,
        )

        // 6. 知道人、不知道品牌 → 先存下姓名，等使用者選好品牌後自動建立，不用再按一次。
        if (nextBrandId == null) {
            val nextSuggestedName = highName ?: match.suggestedName
            val nextOptions = if (options.isNotEmpty()) options else match.suggestedOptions
            val next = baseUpdated.copy(suggestedName = nextSuggestedName, suggestedOptions = nextOptions)
            return if (next != match) PrefillAction.UpdateMatch(next) else PrefillAction.None
        }

        // 7. 若已有相同電話或 LINE 名稱的聯絡人（例如重送／他機已建）→ 直接連結，不建第二位。
        val existingByMethod = findExistingByMethod(existingContacts, match)
        if (existingByMethod != null) {
            val linked = baseUpdated.copy(
                matchedContactId = existingByMethod.id,
                rememberPrompted = true,
                prefillState = CallPrefillState.USER_CONFIRMED,
                phoneNorm = null,
                lineNameNorm = null,
                suggestedName = null,
                suggestedOptions = emptyList(),
                candidateContactIds = emptyList(),
            )
            return PrefillAction.LinkExistingContact(existingByMethod.id, linked)
        }

        // 8. 矛盾或低把握有選項 → 不硬填，留下選項給使用者按。
        if (options.isNotEmpty()) {
            val next = baseUpdated.copy(
                suggestedName = null,
                suggestedOptions = options,
                candidateContactIds = emptyList(),
            )
            return if (next != match) PrefillAction.UpdateMatch(next) else PrefillAction.None
        }

        // 9. 模型沒回姓名或把握不夠（也沒有暫存高把握姓名）→ 留空，照舊「記住這支電話？」。
        if (highName == null) {
            return if (baseUpdated != match) PrefillAction.UpdateMatch(baseUpdated) else PrefillAction.None
        }

        // 10. 同一品牌已有同名或同稱呼的人 → 不新建、不自動合併；問「是不是這一位？」。
        val wantedNorm = normalizeName(highName)
        val sameNameContacts = existingContacts.filter { contact ->
            nextBrandId in contact.brandIds && normalizeName(contact.name) == wantedNorm
        }
        if (sameNameContacts.isNotEmpty()) {
            val next = baseUpdated.copy(
                prefillState = CallPrefillState.AUTO_DISAMBIGUATE,
                suggestedName = highName,
                suggestedOptions = emptyList(),
                candidateContactIds = sameNameContacts.map { it.id },
            )
            return if (next != match) PrefillAction.UpdateMatch(next) else PrefillAction.None
        }

        // 11. 必須還有可留存的電話或 LINE 名稱，才自動建立並掛在這個品牌下。
        if (match.phoneNorm == null && match.lineNameNorm == null) {
            return if (baseUpdated != match) PrefillAction.UpdateMatch(baseUpdated) else PrefillAction.None
        }

        val origin = if (match.source == CallSource.PHONE_CALL) ContactOrigin.PHONE_REMEMBER else ContactOrigin.LINE_REMEMBER
        val contactDraft = ContactDraft(
            name = highName,
            brandIds = listOf(nextBrandId),
            phone = match.phoneNorm,
            lineName = match.lineNameNorm,
            origin = origin,
        )
        val updatedMatch = baseUpdated.copy(
            rememberPrompted = true,
            prefillState = CallPrefillState.AUTO_CREATED,
            phoneNorm = null,
            lineNameNorm = null,
            suggestedName = null,
            suggestedOptions = emptyList(),
            candidateContactIds = emptyList(),
            contactInitialName = highName,
        )
        return PrefillAction.AutoCreateContact(contactDraft, updatedMatch)
    }

    private fun findExistingByMethod(contacts: List<Contact>, match: LocalCallMatchRecord): Contact? {
        val phone = ContactMatcher.normalizePhone(match.phoneNorm)
        if (phone != null) {
            contacts.firstOrNull { ContactMatcher.normalizePhone(it.phone) == phone }?.let { return it }
        }
        val line = ContactMatcher.normalizeLine(match.lineNameNorm)
        if (line != null) {
            contacts.firstOrNull { ContactMatcher.normalizeLine(it.lineName) == line }?.let { return it }
        }
        return null
    }

    data class UndoDecision(
        val deleteContactId: String?,
        val keepContact: Boolean,
        val clearAutoBrand: Boolean,
        val updatedMatch: LocalCallMatchRecord,
    )

    /**
     * 按復原：只收回 Missy 建且使用者還沒改過／補過資料的聯絡人，以及 Missy 填的品牌歸屬；
     * 之後重新整理這份草稿也不再自動填回。
     */
    fun planUndo(match: LocalCallMatchRecord, currentContact: Contact?): UndoDecision {
        val autoCreated = match.prefillState == CallPrefillState.AUTO_CREATED && match.rememberedContactId != null
        val untouched = autoCreated &&
            currentContact != null &&
            match.contactInitialHash != null &&
            contactSnapshotHash(currentContact) == match.contactInitialHash
        val deleteId = if (untouched) currentContact?.id else null
        val keepContact = autoCreated && currentContact != null && !untouched
        val clearAutoBrand = match.brandAutoPrefilled
        val updated = match.copy(
            chosenBrandId = if (clearAutoBrand) null else match.chosenBrandId,
            brandAutoPrefilled = false,
            rememberPrompted = true,
            rememberedContactId = if (deleteId != null) null else match.rememberedContactId,
            phoneNorm = null,
            lineNameNorm = null,
            prefillState = CallPrefillState.USER_UNDONE,
            suggestedName = null,
            suggestedOptions = emptyList(),
            candidateContactIds = emptyList(),
            contactInitialName = if (deleteId != null) null else match.contactInitialName,
            contactInitialHash = if (deleteId != null) null else match.contactInitialHash,
        )
        return UndoDecision(
            deleteContactId = deleteId,
            keepContact = keepContact,
            clearAutoBrand = clearAutoBrand,
            updatedMatch = updated,
        )
    }

    /** 把對方這次的電話／LINE 補到既有聯絡人，只補空欄，不覆寫既有值。 */
    fun mergeMethodIntoExisting(existing: Contact, match: LocalCallMatchRecord): ContactDraft = ContactDraft(
        name = existing.name,
        brandIds = existing.brandIds,
        phone = existing.phone ?: match.phoneNorm,
        companyPhone = existing.companyPhone,
        phoneExtension = existing.phoneExtension,
        lineName = existing.lineName ?: match.lineNameNorm,
        email = existing.email,
        company = existing.company,
        title = existing.title,
        taxId = existing.taxId,
        origin = existing.origin,
        cloudContactId = existing.cloudContactId,
        cloudRevision = existing.cloudRevision,
        cloudSyncProblem = existing.cloudSyncProblem,
    )
}
