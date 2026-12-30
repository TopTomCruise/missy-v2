package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftAssignmentStatus
import com.toptomcruise.missy.v2.DraftAutoUndoScope
import com.toptomcruise.missy.v2.data.contact.CallPrefillRules
import com.toptomcruise.missy.v2.data.contact.CallPrefillState
import com.toptomcruise.missy.v2.data.contact.CallSource
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.LocalCallMatchRecord
import com.toptomcruise.missy.v2.data.contact.toDraft
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.launch

/** 票 #541：復原 Missy 自動預填後的結果。 */
data class CallPrefillUndoResult(
    val undone: Boolean,
    val deletedContact: Boolean,
    val keptContact: Boolean,
    val clearedBrand: Boolean,
    val errorMessage: String? = null,
)

private val pendingBrandEdits = Collections.synchronizedMap(
    WeakHashMap<MissyRepository, MutableMap<String, LocalCallMatchRecord>>(),
)

internal fun MissyRepository.rememberPendingBrandEdit(clientMutationId: String, previous: LocalCallMatchRecord) {
    synchronized(pendingBrandEdits) {
        pendingBrandEdits.getOrPut(this) { mutableMapOf() }[clientMutationId] = previous
    }
}

internal fun MissyRepository.takePendingBrandEdit(clientMutationId: String): LocalCallMatchRecord? =
    synchronized(pendingBrandEdits) { pendingBrandEdits[this]?.remove(clientMutationId) }

/** 反悔改品牌：只退回改品牌動到的欄位；4 秒內另外按過的（例如「先不要」記住）照留。 */
internal fun LocalCallMatchRecord.withBrandChoiceOf(before: LocalCallMatchRecord): LocalCallMatchRecord = copy(
    chosenBrandId = before.chosenBrandId, brandOverrideFrom = before.brandOverrideFrom, brandAutoPrefilled = before.brandAutoPrefilled,
    prefillState = if (prefillState == CallPrefillState.USER_OVERRIDDEN) before.prefillState else prefillState,
)

/** 票 #541：把雲端確認後的新品牌同步到本機配對列；若這通是 Missy 建的聯絡人，一併把舊品牌換成新品牌（保留使用者另外加的品牌）。 */
internal fun MissyRepository.reconcileCallMatchWithBrand(match: LocalCallMatchRecord, newBrandId: String): LocalCallMatchRecord {
    val previous = match.chosenBrandId
    val moved = match.copy(
        chosenBrandId = newBrandId,
        brandOverrideFrom = match.brandOverrideFrom ?: previous?.takeIf { it != newBrandId },
    )
    var updatedMatch = moved
    val contactId = match.rememberedContactId?.takeIf { match.contactInitialName != null }
    val corrected = if (contactId == null || previous == null || previous == newBrandId) null
    else contactCloud.edits.replaceBrand(contactId, previous, newBrandId) { before, after ->
        val untouched = match.prefillState == CallPrefillState.AUTO_CREATED &&
            CallPrefillRules.contactSnapshotHash(before) == match.contactInitialHash
        if (untouched) updatedMatch = moved.copy(contactInitialHash = CallPrefillRules.contactSnapshotHash(after))
        vault.updateLocalCallMatch(updatedMatch)
    }
    if (corrected == null) vault.updateLocalCallMatch(updatedMatch) else syncCallContactOnline(corrected)
    return updatedMatch
}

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

/** 票 #541：背景把本機自動建立／改品牌的聯絡人同步到雲端（直接沿用 ContactEdits.save，只送雲端欄位，絕不送電話／LINE）。 */
internal fun MissyRepository.syncAutoCreatedContactIfOnline(contact: Contact) = syncCallContactOnline(contact)

internal fun MissyRepository.syncCallContactOnline(contact: Contact) {
    if (!connectivity.isOnlineNow() || cloudApi == null) return
    scope.launch { uploadCallContactNow(contact.id) }
}

private suspend fun MissyRepository.uploadCallContactNow(contactId: String) {
    val current = vault.contact(contactId) ?: return
    if (current.name.isBlank()) return
    runCatching {
        if (current.cloudContactId != null) contactCloud.edits.sendUnsent(contactId)
        else contactCloud.edits.save(
            contactId, null, current.toDraft(),
            // 內容本來就在手機上：路上又改的不能被送出那一刻的內容蓋掉。
            localWrite = { id, _ -> vault.contact(id)?.let { ContactWriteResult.Saved(it) } ?: ContactWriteResult.NotFound },
            uploadIfLocal = true,
        )
    }
}

/** 票 #541：連網同步聯絡人前，先補送回應遺失的新增與還沒送到的修改、清掉已被復原的雲端孤兒，再補傳還沒上雲的自動聯絡人（避免 Pull 產生無電話副本）。 */
internal suspend fun MissyRepository.flushPendingAutoContacts() {
    if (!connectivity.isOnlineNow() || cloudApi == null) return
    contactCloud.edits.flushOutbox()
    contactCloud.edits.flushOrphanDeletes()
    vault.allLocalCallMatches()
        .filter { it.prefillState != CallPrefillState.USER_UNDONE }
        .mapNotNull { it.rememberedContactId }
        .distinct()
        .filter { vault.contact(it)?.cloudContactId == null }
        .forEach { uploadCallContactNow(it) }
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

/** 票 #541：按復原 → 只有真正刪掉雲端聯絡人與撤回 #508 自動歸屬後才改本機狀態；沒網路或失敗就照實回報、保留原狀可重試。 */
suspend fun MissyRepository.undoCallPrefillOnline(draftId: String): CallPrefillUndoResult {
    val row = vault.draftRow(draftId) ?: return CallPrefillUndoResult(false, false, false, false)
    fun planned(): Pair<CallPrefillRules.UndoDecision, Contact?>? = vault.localCallMatch(row.recording_id)?.let { match ->
        val contact = match.rememberedContactId?.let(vault::contact)
        CallPrefillRules.planUndo(match, contact) to contact
    }
    fun failed(message: String) = CallPrefillUndoResult(false, false, false, false, errorMessage = message)

    val (firstPlan, firstContact) = planned() ?: return CallPrefillUndoResult(false, false, false, false)
    val needsCloudAssignUndo = vault.draft(draftId)?.autoAssignmentState ==
        com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED
    val needsCloudDelete = firstPlan.deleteContactId != null && firstContact?.cloudContactId != null
    if ((needsCloudDelete || needsCloudAssignUndo) && !connectivity.isOnlineNow()) return failed("沒有網路，連上後才能復原")
    // 先撤回歸屬、最後才刪聯絡人：刪掉救不回來，前一步沒成就什麼都還在；撤回過的再按一次會跳過這一步。
    if (needsCloudAssignUndo) {
        val mutId = "call_prefill_undo_" + java.util.UUID.randomUUID().toString().replace("-", "")
        when (val outcome = undoDraftAutoAction(draftId, DraftAutoUndoScope.DRAFT_AUTO_UNDO_SCOPE_ASSIGNMENT, "", mutId)) {
            is DraftAutoUndoOutcome.Applied -> Unit
            is DraftAutoUndoOutcome.Conflict -> return failed("沒有復原：後面已經改過")
            is DraftAutoUndoOutcome.Failed -> return failed(outcome.message)
        }
    }
    // 等雲端的時候聯絡人可能剛拿到雲端編號、或被改過：照現在的樣子重新決定。
    val (plan, contact) = planned() ?: return CallPrefillUndoResult(false, false, false, false)
    if (plan.deleteContactId != null && contact?.cloudContactId != null) {
        val deleted = runCatching { contactCloud.deletes.now(contact) }.getOrDefault(false)
        if (!deleted) return failed(if (needsCloudAssignUndo) "已復原歸屬，聯絡人還沒移除，再試一次" else "沒有移除聯絡人，再試一次")
    }
    vault.transaction {
        if (plan.deleteContactId != null && contact?.cloudContactId == null) vault.deleteContact(plan.deleteContactId)
        vault.updateLocalCallMatch(plan.updatedMatch)
    }
    notifyCallPrefillChanged()
    // 新增可能已經送到雲端、只是回應遺失：現在就拿回編號刪掉，沒網路就等下次同步。
    if (plan.deleteContactId != null) scope.launch { runCatching { flushPendingAutoContacts() } }
    return CallPrefillUndoResult(
        undone = true,
        deletedContact = plan.deleteContactId != null,
        keptContact = plan.keepContact,
        clearedBrand = plan.clearAutoBrand,
    )
}

/** 同步復原入口（僅供未上雲本機聯絡人與無 #508 雲端歸屬時使用；需打雲端且離線／未確認時會照實回 undone=false 不清狀態）。 */
fun MissyRepository.undoCallPrefill(draftId: String): CallPrefillUndoResult {
    var result: CallPrefillUndoResult? = null
    vault.transaction {
        val row = vault.draftRow(draftId) ?: return@transaction
        val match = vault.localCallMatch(row.recording_id) ?: return@transaction
        val draft = vault.draft(draftId)
        val currentContact = match.rememberedContactId?.let(vault::contact)
        val plan = CallPrefillRules.planUndo(match, currentContact)
        val needsCloudDelete = plan.deleteContactId != null && currentContact?.cloudContactId != null
        val needsCloudAssignUndo = draft != null &&
            draft.autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED
        if (needsCloudDelete || needsCloudAssignUndo) {
            result = CallPrefillUndoResult(
                false, false, false, false,
                errorMessage = if (!connectivity.isOnlineNow()) "沒有網路，連上後才能復原" else "沒有移除聯絡人，再試一次",
            )
            return@transaction
        }
        if (plan.deleteContactId != null) {
            vault.deleteContact(plan.deleteContactId)
        }
        vault.updateLocalCallMatch(plan.updatedMatch)
        result = CallPrefillUndoResult(
            undone = true,
            deletedContact = plan.deleteContactId != null,
            keptContact = plan.keepContact,
            clearedBrand = plan.clearAutoBrand,
        )
    }
    val out = result ?: return CallPrefillUndoResult(false, false, false, false)
    if (out.undone) notifyCallPrefillChanged()
    return out
}

internal fun MissyRepository.isPersonalCall(recordingId: String): Boolean =
    vault.callJudgement(recordingId)?.result == CallJudgementOutcome.PERSONAL

internal fun shouldSkipCallReconcile(match: LocalCallMatchRecord, draft: Draft): Boolean =
    match.prefillState == CallPrefillState.USER_UNDONE &&
        draft.autoAssignmentState == com.toptomcruise.missy.v2.DraftAutoAssignmentState.DRAFT_AUTO_ASSIGNMENT_STATE_APPLIED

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
