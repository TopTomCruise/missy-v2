package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.data.contact.CallPrefillRules
import com.toptomcruise.missy.v2.data.contact.CallPrefillState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import kotlinx.coroutines.launch

/** 票 #541：復原 Missy 自動預填後的結果。 */
data class CallPrefillUndoResult(
    val undone: Boolean,
    val deletedContact: Boolean,
    val keptContact: Boolean,
    val clearedBrand: Boolean,
)

/** 票 #541：單一本機交易內決定並寫入預填結果（連點、重送、重開都只會建出一位聯絡人）。 */
internal fun MissyRepository.applyCallPrefillAtomically(
    recordingId: String,
    draft: Draft,
    isPersonal: Boolean,
): LocalCallMatchRecord? {
    var result: LocalCallMatchRecord? = null
    var createdToUpload: Contact? = null
    vault.transaction {
        val match = vault.localCallMatch(recordingId) ?: return@transaction
        val action = CallPrefillRules.plan(
            match = match,
            draft = draft,
            existingContacts = vault.allContacts(),
            liveBrandIds = vault.liveBrandIds(),
            isPersonal = isPersonal,
        )
        when (action) {
            CallPrefillRules.PrefillAction.None -> result = match
            is CallPrefillRules.PrefillAction.UpdateMatch -> {
                vault.updateLocalCallMatch(action.updated)
                result = action.updated
            }
            is CallPrefillRules.PrefillAction.LinkExistingContact -> {
                vault.updateLocalCallMatch(action.updatedMatch)
                result = action.updatedMatch
            }
            is CallPrefillRules.PrefillAction.AutoCreateContact -> {
                val contact = when (val write = vault.createContact(action.draft)) {
                    is ContactWriteResult.Saved -> write.contact
                    is ContactWriteResult.Existing -> write.contact
                    else -> return@transaction
                }
                val hash = CallPrefillRules.contactSnapshotHash(contact)
                val updated = action.updatedMatch.copy(
                    rememberedContactId = contact.id,
                    contactInitialName = contact.name,
                    contactInitialHash = hash,
                )
                vault.updateLocalCallMatch(updated)
                result = updated
                if (contact.cloudContactId == null && contact.name.isNotBlank()) {
                    createdToUpload = contact
                }
            }
        }
    }
    if (result != null) {
        notifyCallPrefillChanged()
    }
    createdToUpload?.let { syncAutoCreatedContactIfOnline(it) }
    return result
}

/** 票 #541：背景把本機剛自動建立的聯絡人補傳到雲端（直接沿用 ContactEdits.firstUpload，只送雲端欄位，絕不送電話／LINE）。 */
internal fun MissyRepository.syncAutoCreatedContactIfOnline(contact: Contact) {
    if (!connectivity.isOnlineNow() || cloudApi == null) return
    scope.launch {
        val current = vault.contact(contact.id) ?: return@launch
        if (current.cloudContactId != null || current.name.isBlank()) return@launch
        val draft = ContactDraft(
            name = current.name, brandIds = current.brandIds, phone = current.phone,
            companyPhone = current.companyPhone, phoneExtension = current.phoneExtension,
            lineName = current.lineName, email = current.email, company = current.company,
            title = current.title, taxId = current.taxId, origin = current.origin,
        )
        runCatching {
            contactCloud.edits.save(current.id, null, draft, vault::updateContact, uploadIfLocal = true)
        }
    }
}

/** 票 #541：同名／同稱呼確認「是這一位」→ 補上電話／LINE（只補空欄），不建新聯絡人。 */
fun MissyRepository.confirmDisambiguatedContact(draftId: String, contactId: String): Contact? {
    var linked: Contact? = null
    vault.transaction {
        val row = vault.draftRow(draftId) ?: return@transaction
        val match = vault.localCallMatch(row.recording_id) ?: return@transaction
        val existing = vault.contact(contactId) ?: return@transaction
        val merged = CallPrefillRules.mergeMethodIntoExisting(existing, match)
        val updated = when (val write = vault.updateContact(contactId, merged)) {
            is ContactWriteResult.Saved -> write.contact
            else -> existing
        }
        vault.updateLocalCallMatch(
            match.copy(
                matchedContactId = updated.id,
                rememberPrompted = true,
                phoneNorm = null,
                lineNameNorm = null,
                prefillState = CallPrefillState.USER_CONFIRMED,
                suggestedName = null,
                suggestedOptions = emptyList(),
                candidateContactIds = emptyList(),
            ),
        )
        linked = updated
    }
    if (linked != null) notifyCallPrefillChanged()
    return linked
}

/** 票 #541：同名／同稱呼選擇「另一個人」或點低把握選項 → 建立新聯絡人。 */
fun MissyRepository.createCallContactWithName(draftId: String, rawName: String): Contact? {
    val cleanName = rawName.trim()
    if (cleanName.isEmpty()) return null
    var created: Contact? = null
    vault.transaction {
        val row = vault.draftRow(draftId) ?: return@transaction
        val match = vault.localCallMatch(row.recording_id) ?: return@transaction
        val brandId = match.chosenBrandId ?: return@transaction
        if (match.phoneNorm == null && match.lineNameNorm == null) return@transaction
        val origin = if (match.source == CallSource.PHONE_CALL) ContactOrigin.PHONE_REMEMBER else ContactOrigin.LINE_REMEMBER
        val draft = ContactDraft(
            name = cleanName, brandIds = listOf(brandId),
            phone = match.phoneNorm, lineName = match.lineNameNorm, origin = origin,
        )
        val contact = when (val write = vault.createContact(draft)) {
            is ContactWriteResult.Saved -> write.contact
            is ContactWriteResult.Existing -> write.contact
            else -> return@transaction
        }
        vault.updateLocalCallMatch(
            match.copy(
                rememberPrompted = true,
                rememberedContactId = contact.id,
                phoneNorm = null,
                lineNameNorm = null,
                prefillState = CallPrefillState.USER_CONFIRMED,
                suggestedName = null,
                suggestedOptions = emptyList(),
                candidateContactIds = emptyList(),
            ),
        )
        created = contact
    }
    created?.let {
        notifyCallPrefillChanged()
        if (it.cloudContactId == null) syncAutoCreatedContactIfOnline(it)
    }
    return created
}

/** 票 #541：按復原 → 只收回 Missy 建且未改過的聯絡人與自動品牌歸屬，改過的留下，之後重整不再填回。 */
fun MissyRepository.undoCallPrefill(draftId: String): CallPrefillUndoResult {
    var deleteTarget: Contact? = null
    var decision: CallPrefillRules.UndoDecision? = null
    vault.transaction {
        val row = vault.draftRow(draftId) ?: return@transaction
        val match = vault.localCallMatch(row.recording_id) ?: return@transaction
        val currentContact = match.rememberedContactId?.let(vault::contact)
        val plan = CallPrefillRules.planUndo(match, currentContact)
        decision = plan
        if (plan.deleteContactId != null) {
            deleteTarget = currentContact
            if (currentContact?.cloudContactId == null) vault.deleteContact(plan.deleteContactId)
        }
        vault.updateLocalCallMatch(plan.updatedMatch)
    }
    val d = decision ?: return CallPrefillUndoResult(false, false, false, false)
    deleteTarget?.takeIf { it.cloudContactId != null }?.let { target ->
        scope.launch { runCatching { contactCloud.deletes.now(target) } }
    }
    notifyCallPrefillChanged()
    return CallPrefillUndoResult(
        undone = true,
        deletedContact = d.deleteContactId != null,
        keptContact = d.keepContact,
        clearedBrand = d.clearAutoBrand,
    )
}

internal fun MissyRepository.isPersonalCall(recordingId: String): Boolean =
    vault.callJudgement(recordingId)?.result == CallJudgementOutcome.PERSONAL

internal fun shouldSkipCallReconcile(match: LocalCallMatchRecord, draft: Draft): Boolean =
    match.prefillState == CallPrefillState.USER_UNDONE &&
        draft.autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED

internal fun MissyRepository.dealIdToKeepForPrefill(match: LocalCallMatchRecord, draft: Draft, chosen: String): String =
    if (match.brandAutoPrefilled && draft.brandId == chosen &&
        draft.assignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED
    ) draft.dealId else ""

internal fun MissyRepository.buildCallMatchUi(
    recordingId: String,
    draftId: String,
    cross: com.toptomcruise.missy.v2.data.deal.CrossBrandAssignment?,
    allBrands: List<CallBrandUi>,
): CallMatchUi? {
    val match = runCatching { vault.localCallMatch(recordingId) }.getOrNull() ?: return null
    val draft = vault.draft(draftId) ?: return null
    val remembered = match.rememberedContactId != null
    val contact = (match.rememberedContactId ?: match.matchedContactId)?.let { id -> runCatching { vault.contact(id) }.getOrNull() }
    val lineName = if (match.source == CallSource.LINE_CALL) contact?.lineName?.takeIf { it.isNotBlank() } ?: match.lineNameNorm else null
    val candidates = match.candidateBrandIds.map { id -> CallBrandUi(id, vault.brandNameOf(id).orEmpty()) }
    val awaitingRemember = match.candidateBrandIds.isEmpty() && match.chosenBrandId != null &&
        !match.rememberPrompted && match.prefillState == CallPrefillState.NONE &&
        match.suggestedOptions.isEmpty() && (match.phoneNorm != null || match.lineNameNorm != null)
    val disambiguation = match.candidateContactIds.mapNotNull { cid ->
        runCatching { vault.contact(cid) }.getOrNull()?.let { CallContactOptionUi(it.id, it.name, it.title) }
    }
    val pendingChoice = cross?.phase == com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.WAITING_UNDO ||
        cross?.phase == com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.SENDING
    val suggested = draft.brandAssignmentStatus == DraftAssignmentStatus.DRAFT_ASSIGNMENT_STATUS_SUGGESTED
    return CallMatchUi(
        source = match.source, lineName = lineName,
        contactName = when { contact != null -> contact.name; remembered -> ""; else -> null },
        contactTitle = contact?.title, remembered = remembered, awaitingRemember = awaitingRemember,
        showCandidates = candidates.size > 1 && match.chosenBrandId == null && !pendingChoice &&
            cross?.phase != com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.FAILED,
        matched = match.candidateBrandIds.isNotEmpty(),
        suggestedBrandName = draft.brandDisplayName.takeIf { suggested && it.isNotBlank() && it != "未命名品牌" },
        candidateBrands = candidates, chosenBrandId = match.chosenBrandId,
        chosenBrandName = match.chosenBrandId?.let(vault::brandNameOf),
        canChangeBrand = match.chosenBrandId != null && !awaitingRemember, allBrands = allBrands,
        brandSending = cross?.phase == com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.SENDING,
        brandRetryId = cross?.takeIf { it.phase == com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.FAILED }?.clientMutationId,
        brandRejection = cross?.takeIf { it.phase == com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.FAILED }?.rejection,
        brandError = cross?.takeIf { it.newBrand && it.phase == com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.FAILED }?.failureMessage,
        pendingBrandId = cross?.takeIf { !it.newBrand && it.phase != com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.APPLIED }?.targetBrandId,
        pendingBrandName = cross?.takeIf { it.phase != com.toptomcruise.missy.v2.data.deal.CrossBrandPhase.APPLIED }?.targetBrandDisplayName?.takeIf { it.isNotBlank() },
        prefillState = match.prefillState, brandAutoPrefilled = match.brandAutoPrefilled,
        suggestedOptions = match.suggestedOptions, disambiguationContacts = disambiguation,
    )
}
