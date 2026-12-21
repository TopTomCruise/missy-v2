package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.contact.ContactStore
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.KnownBrand
import com.toptomcruise.missy.v2.data.contact.maskPhone
import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.deal.BrandNameResult
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private sealed interface ContactSaveOutcome {
    data class BrandFailed(val message: String) : ContactSaveOutcome
    data class Store(val result: ContactWriteResult) : ContactSaveOutcome
}

/** 票 #230：聯絡人表單的狀態與規則（由 T1Presenter 接線）。 */
internal class ContactEditorController(
    private val repository: () -> MissyRepository?,
    private val store: () -> ContactStore?,
    private val knownBrands: () -> List<KnownBrand>,
    private val brandPageName: (String) -> String,
    private val currentScreen: () -> T1Screen,
    private val currentBrandId: () -> String,
    private val currentOpenedDealId: () -> String?,
    private val restoreOrigin: (T1Screen, String, String?) -> Unit,
    private val launchBound: (suspend () -> Unit) -> Unit,
    private val isBoundTo: (MissyRepository) -> Boolean,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
    private val notifyUndo: (String, String) -> Unit,
    private val clearUndoNotice: (String) -> Unit,
) {
    var state: ContactEditorView? = null
        private set
    private var original: ContactEditorView? = null
    private var session = 0L
    private var originScreen = T1Screen.Deal
    private var originBrandId = ""
    private var originDealId: String? = null
    private val undo = mutableMapOf<String, Contact>()
    private var undoCounter = 0L
    private var pendingNavigation: (() -> Unit)? = null

    fun reset() {
        state = null
        original = null
        session++
        undo.clear()
        pendingNavigation = null
    }

    fun cardsForBrand(brandId: String, brandDisplayName: String): List<ContactCardView> {
        val current = store() ?: return emptyList()
        val brands = knownBrandViews(brandId, brandDisplayName)
        return current.contactsForBrand(brandId).map { toContactCard(it, brands) }
    }

    /** 所有會換掉底頁的入口共用這一個閘門：沒變更直接關表單換頁；有變更先問，放棄才執行。 */
    fun runAfterGuard(navigation: () -> Unit) {
        val ed = state
        if (ed == null) {
            navigation()
            return
        }
        if (ed.saving) return
        if (ed.dirty) {
            pendingNavigation = navigation
            state = ed.copy(leaveConfirm = true)
            rebuild()
            return
        }
        closeContactEditor()
        navigation()
    }

    fun undoDelete(clientMutationId: String): Boolean {
        if (!clientMutationId.startsWith("contact-delete:")) return false
        val deleted = undo.remove(clientMutationId)
        val result = deleted?.let { runCatching { store()?.restoreContact(it) }.getOrNull() }
        if (result !is ContactWriteResult.Saved) {
            notify("沒有復原：可能超過 4${NO_BREAK_SPACE}秒，或後來已存了同一位")
            return true
        }
        clearUndoNotice(clientMutationId)
        rebuild()
        return true
    }

    fun restoreDraft(repo: MissyRepository) {
        val raw = repo.contactEditorDraftJson() ?: return
        val current = store() ?: return
        runCatching {
            val o = JSONObject(raw)
            val contactId = o.optString("contactId").takeIf { it.isNotBlank() }
            val bId = o.optString("brandId")
            val bName = o.optString("brandName")
            val brands = knownBrandViews(bId, bName)
            val originalContact = contactId?.let { current.contact(it) }
            if (contactId != null && originalContact == null) {
                repo.clearContactEditorDraft()
                return
            }
            val base = if (originalContact != null) {
                editorFromContact(originalContact, bId, bName, brands)
            } else {
                blankEditor(bId, bName, brands)
            }
            val array = o.optJSONArray("brands")
            val restoredBrands = buildList {
                if (array != null) for (i in 0 until array.length()) array.optString(i).takeIf { it.isNotBlank() }?.let(::add)
            }
            val pendingArray = o.optJSONArray("newBrands")
            val restoredPending = buildList {
                if (pendingArray != null) for (i in 0 until pendingArray.length()) {
                    val entry = pendingArray.optJSONObject(i) ?: continue
                    val pendingName = entry.optString("name")
                    val requestId = entry.optString("requestId")
                    if (pendingName.isNotBlank() && requestId.isNotBlank()) add(PendingNewBrandView(pendingName, requestId))
                }
            }
            val restored = base.copy(
                name = o.optString("name"),
                phone = o.optString("phone"),
                lineName = o.optString("lineName"),
                email = o.optString("email"),
                company = o.optString("company"),
                title = o.optString("title"),
                companyPhone = o.optString("companyPhone"),
                phoneExtension = o.optString("phoneExtension"),
                taxId = o.optString("taxId"),
                moreExpanded = o.optBoolean("moreExpanded", false),
                selectedBrandIds = restoredBrands,
                pendingNewBrands = restoredPending,
            )
            if (sameForm(restored, base)) {
                repo.clearContactEditorDraft()
                return
            }
            originScreen = runCatching { T1Screen.valueOf(o.optString("screen")) }.getOrDefault(T1Screen.Home)
            originBrandId = bId
            originDealId = o.optString("dealId").takeIf { it.isNotBlank() }
            if (originScreen == T1Screen.Deal || originScreen == T1Screen.Brand) {
                restoreOrigin(originScreen, bId, if (originScreen == T1Screen.Deal) originDealId else null)
            }
            original = base
            session++
            state = refreshEditor(restored)
            rebuild()
        }.onFailure { repo.clearContactEditorDraft() }
    }

    fun openAdd(brandId: String) {
        val name = brandNameOf(brandId)
        val brands = knownBrandViews(brandId, name)
        val blank = blankEditor(brandId, name, brands)
        openEditor(blank, blank, currentScreen(), brandId.ifBlank { currentBrandId() }, currentOpenedDealId())
    }

    fun openEdit(contactId: String) {
        val current = store() ?: return
        val contact = current.contact(contactId) ?: return
        val contextBrand = currentBrandId().ifBlank { contact.brandIds.firstOrNull().orEmpty() }
        val name = brandNameOf(contextBrand)
        val brands = knownBrandViews(contextBrand, name)
        val ed = editorFromContact(contact, contextBrand, name, brands)
        openEditor(ed, ed, currentScreen(), contextBrand, currentOpenedDealId())
    }

    fun changeField(field: ContactField, value: String) {
        updateEditor {
            val cleared = if (it.failed) it.copy(failed = false) else it
            when (field) {
                ContactField.NAME -> cleared.copy(name = value)
                ContactField.PHONE -> cleared.copy(phone = value)
                ContactField.LINE_NAME -> cleared.copy(lineName = value)
                ContactField.EMAIL -> cleared.copy(email = value)
                ContactField.COMPANY -> cleared.copy(company = value)
                ContactField.TITLE -> cleared.copy(title = value)
                ContactField.COMPANY_PHONE -> cleared.copy(companyPhone = value)
                ContactField.EXTENSION -> cleared.copy(phoneExtension = value)
                ContactField.TAX_ID -> cleared.copy(taxId = value)
            }
        }
    }

    fun toggleMore() {
        updateEditor { it.copy(moreExpanded = !it.moreExpanded) }
    }

    fun toggleBrand(brandId: String) {
        if (brandId.isBlank()) return
        updateEditor {
            val next = if (brandId in it.selectedBrandIds) it.selectedBrandIds - brandId else it.selectedBrandIds + brandId
            it.copy(selectedBrandIds = next)
        }
    }

    /** 票 #246：選「＋ 新增『X』」只先記在畫面（含這次儲存要用的 request_id），還不呼叫雲端。 */
    fun stageNewBrand(rawName: String) {
        val ed = state ?: return
        if (ed.saving) return
        val normalized = when (val checked = BrandNameRules.normalize(rawName)) {
            is BrandNameResult.Ok -> checked.name
            is BrandNameResult.Invalid -> return
        }
        if (ed.pendingNewBrands.any { BrandNameRules.sameName(it.name, normalized) }) return
        val requestId = "brand_req_" + java.util.UUID.randomUUID().toString().replace("-", "")
        updateEditor {
            it.copy(
                pendingNewBrands = it.pendingNewBrands + PendingNewBrandView(normalized, requestId),
                failed = false,
                saveError = null,
            )
        }
    }

    /** 雲端品牌目錄補拉後把新品牌名稱帶進已開著的面板，不丟掉目前選取與打的字。 */
    fun syncKnownBrands() {
        val ed = state ?: return
        val latest = knownBrandViews(ed.contextBrandId, ed.contextBrandName)
        if (latest != ed.knownBrands) state = ed.copy(knownBrands = latest)
    }

    fun back() {
        val ed = state ?: return
        if (ed.saving) return
        if (ed.dirty) {
            pendingNavigation = null
            state = ed.copy(leaveConfirm = true)
            rebuild()
        } else {
            closeContactEditor()
        }
    }

    fun dismissLeave() {
        val ed = state ?: return
        if (!ed.leaveConfirm) return
        pendingNavigation = null
        state = ed.copy(leaveConfirm = false)
        rebuild()
    }

    fun discardLeave() {
        if (state == null) return
        val navigation = pendingNavigation
        pendingNavigation = null
        closeContactEditor()
        navigation?.invoke()
    }

    fun showExisting() {
        val ed = state ?: return
        val existing = ed.existing ?: return
        state = ed.copy(existingDetail = existing).also { persistContactEditor() }
        rebuild()
    }

    fun dismissExisting() {
        val ed = state ?: return
        if (ed.existingDetail == null) return
        state = ed.copy(existingDetail = null).also { persistContactEditor() }
        rebuild()
    }

    fun save() {
        val ed = state ?: return
        if (ed.saving || ed.problems.isNotEmpty() || ed.existing != null) return
        val repo = repository() ?: return
        val currentStore = store() ?: return
        val token = session
        val isAdd = ed.contactId == null
        val pendingBrands = ed.pendingNewBrands
        val baseSelectedIds = ed.selectedBrandIds
        state = ed.copy(saving = true, failed = false, saveError = null, leaveConfirm = false)
        rebuild()
        launchBound {
            val outcome = runCatching {
                withContext(Dispatchers.IO) {
                    // 先依序建立新品牌（同一個 request_id 重試不多建），全部成功才存聯絡人。
                    val resolvedBrandIds = mutableListOf<String>()
                    for (pending in pendingBrands) {
                        when (val created = repo.createBrand(pending.requestId, pending.name)) {
                            is BrandCreateResult.Failed -> return@withContext ContactSaveOutcome.BrandFailed(created.message)
                            is BrandCreateResult.Created -> resolvedBrandIds += created.brand.brandId
                        }
                    }
                    val brandIds = (baseSelectedIds + resolvedBrandIds)
                        .map { it.trim() }
                        .filter { it.isNotBlank() }
                        .distinct()
                    if (brandIds.isEmpty()) return@withContext ContactSaveOutcome.BrandFailed("請至少選一個品牌")
                    val draft = ContactDraft(
                        name = ed.name,
                        brandIds = brandIds,
                        phone = ed.phone.ifBlank { null },
                        companyPhone = ed.companyPhone.ifBlank { null },
                        phoneExtension = ed.phoneExtension.ifBlank { null },
                        lineName = ed.lineName.ifBlank { null },
                        email = ed.email.ifBlank { null },
                        company = ed.company.ifBlank { null },
                        title = ed.title.ifBlank { null },
                        taxId = ed.taxId.ifBlank { null },
                        origin = ed.origin,
                    )
                    val result = if (isAdd) currentStore.createContact(draft) else currentStore.updateContact(ed.contactId!!, draft)
                    ContactSaveOutcome.Store(result)
                }
            }
            if (!isBoundTo(repo) || session != token) return@launchBound
            val current = state ?: return@launchBound
            outcome.fold(
                onSuccess = { value ->
                    when (value) {
                        is ContactSaveOutcome.BrandFailed -> {
                            state = current.copy(saving = false, failed = true, saveError = value.message)
                            persistContactEditor()
                            rebuild()
                        }
                        is ContactSaveOutcome.Store -> when (val r = value.result) {
                            is ContactWriteResult.Saved -> {
                                closeContactEditor()
                                notify(if (isAdd) "已新增聯絡人 ${r.contact.name}" else "已更新聯絡人 ${r.contact.name}")
                            }
                            is ContactWriteResult.Existing -> {
                                val reason = when {
                                    ContactMatcher.normalizePhone(current.phone)?.let { p ->
                                        ContactMatcher.normalizePhone(r.contact.phone) == p
                                    } == true && ContactMatcher.normalizeEmail(current.email)?.let { e ->
                                        ContactMatcher.normalizeEmail(r.contact.email) == e
                                    } == true -> "手機或 Email"
                                    ContactMatcher.normalizePhone(current.phone)?.let { p ->
                                        ContactMatcher.normalizePhone(r.contact.phone) == p
                                    } == true -> "手機"
                                    else -> "Email"
                                }
                                state = refreshEditor(
                                    current.copy(saving = false, existing = toContactCard(r.contact, current.knownBrands), existingReason = reason),
                                )
                                persistContactEditor()
                                rebuild()
                            }
                            is ContactWriteResult.Invalid -> {
                                state = refreshEditor(current.copy(saving = false))
                                rebuild()
                            }
                            else -> {
                                state = current.copy(saving = false, failed = true, saveError = null)
                                persistContactEditor()
                                rebuild()
                            }
                        }
                    }
                },
                onFailure = {
                    // 品牌可能已建好、聯絡人本機寫入失敗：留著畫面與內容，再按儲存沿用同一個 request_id。
                    state = current.copy(saving = false, failed = true, saveError = null)
                    persistContactEditor()
                    rebuild()
                },
            )
        }
    }

    fun delete() {
        val ed = state ?: return
        if (ed.saving) return
        val contactId = ed.contactId ?: return
        val currentStore = store() ?: return
        val deleting = runCatching { currentStore.contact(contactId) }.getOrNull() ?: return
        val deleted = runCatching { currentStore.deleteContact(contactId) }.getOrDefault(false)
        if (!deleted) {
            state = ed.copy(failed = true)
            rebuild()
            return
        }
        undoCounter++
        val undoId = "contact-delete:$undoCounter"
        undo[undoId] = deleting
        val repo = repository()
        launchBound {
            delay(MissySnackbarTiming.UNDOABLE_MILLIS)
            if (repository() === repo) undo.remove(undoId)
        }
        closeContactEditor()
        notifyUndo("已刪除聯絡人 ${deleting.name}", undoId)
    }

    private fun closeContactEditor() {
        state = null
        original = null
        session++
        pendingNavigation = null
        repository()?.clearContactEditorDraft()
        rebuild()
    }

    private fun knownBrandViews(extraId: String = "", extraName: String = ""): List<KnownBrandView> {
        val out = knownBrands().map { KnownBrandView(it.id, it.name) }.toMutableList()
        if (extraId.isNotBlank() && extraName.isNotBlank() && out.none { it.id == extraId }) {
            out += KnownBrandView(extraId, extraName)
        }
        return out
    }

    private fun brandNameOf(id: String): String {
        if (id.isBlank()) return ""
        knownBrands().firstOrNull { it.id == id }?.let { return it.name }
        brandPageName(id).let { if (it.isNotBlank()) return it }
        return ""
    }

    private fun toContactCard(contact: Contact, brands: List<KnownBrandView>): ContactCardView = ContactCardView(
        id = contact.id,
        name = contact.name,
        title = contact.title.orEmpty(),
        company = contact.company.orEmpty(),
        brandNames = contact.brandIds.mapNotNull { id -> brands.firstOrNull { it.id == id }?.name },
        phoneMasked = maskPhone(contact.phone).orEmpty(),
        email = contact.email.orEmpty(),
        companyPhoneMasked = maskPhone(contact.companyPhone).orEmpty(),
        phoneExtension = contact.phoneExtension.orEmpty(),
        lineName = contact.lineName.orEmpty(),
        taxId = contact.taxId.orEmpty(),
        brandIds = contact.brandIds,
    )

    private fun editorFromContact(contact: Contact, brandId: String, brandName: String, brands: List<KnownBrandView>) =
        ContactEditorView(
            contactId = contact.id,
            contextBrandId = brandId,
            contextBrandName = brandName,
            name = contact.name,
            phone = contact.phone.orEmpty(),
            lineName = contact.lineName.orEmpty(),
            email = contact.email.orEmpty(),
            company = contact.company.orEmpty(),
            title = contact.title.orEmpty(),
            companyPhone = contact.companyPhone.orEmpty(),
            phoneExtension = contact.phoneExtension.orEmpty(),
            taxId = contact.taxId.orEmpty(),
            origin = contact.origin,
            selectedBrandIds = contact.brandIds,
            knownBrands = brands,
        )

    private fun blankEditor(brandId: String, brandName: String, brands: List<KnownBrandView>) =
        ContactEditorView(
            contactId = null,
            contextBrandId = brandId,
            contextBrandName = brandName,
            selectedBrandIds = if (brandId.isBlank()) emptyList() else listOf(brandId),
            knownBrands = brands,
        )

    private fun sameForm(a: ContactEditorView, b: ContactEditorView): Boolean =
        a.name == b.name && a.phone == b.phone && a.lineName == b.lineName && a.email == b.email &&
            a.company == b.company && a.title == b.title && a.companyPhone == b.companyPhone &&
            a.phoneExtension == b.phoneExtension && a.taxId == b.taxId &&
            a.selectedBrandIds.toSet() == b.selectedBrandIds.toSet() &&
            a.pendingNewBrands.map { it.requestId to it.name } == b.pendingNewBrands.map { it.requestId to it.name }

    private fun duplicateOf(ed: ContactEditorView): Pair<Contact, String>? {
        val wanted = ContactMatcher.identityKeys(ed.phone, ed.email)
        if (wanted.isEmpty()) return null
        val currentStore = store() ?: return null
        val match = currentStore.allContacts().firstOrNull { existing ->
            existing.id != ed.contactId && wanted.any { it in ContactMatcher.identityKeys(existing.phone, existing.email) }
        } ?: return null
        val phoneMatch = ContactMatcher.normalizePhone(ed.phone)?.let { p ->
            ContactMatcher.normalizePhone(match.phone) == p
        } == true
        val emailMatch = ContactMatcher.normalizeEmail(ed.email)?.let { e ->
            ContactMatcher.normalizeEmail(match.email) == e
        } == true
        val reason = when {
            phoneMatch && emailMatch -> "手機或 Email"
            phoneMatch -> "手機"
            else -> "Email"
        }
        return match to reason
    }

    private fun refreshEditor(ed: ContactEditorView): ContactEditorView {
        // 還沒建立的新品牌也算已選品牌：至少有一個就能存（建立是儲存時的事）。
        val effectiveBrandIds = ed.selectedBrandIds + ed.pendingNewBrands.map { "pending:${it.requestId}" }
        val problems = ContactRules.problems(ed.name, effectiveBrandIds, ed.phone, ed.companyPhone, ed.lineName, ed.email, ed.origin)
        val dup = duplicateOf(ed)
        val existing = dup?.let { (contact, _) -> toContactCard(contact, ed.knownBrands) }
        val dirty = original?.let { !sameForm(ed, it) } ?: false
        return ed.copy(
            problems = problems,
            existing = existing,
            existingReason = dup?.second.orEmpty(),
            dirty = dirty,
        )
    }

    private fun updateEditor(transform: (ContactEditorView) -> ContactEditorView): ContactEditorView? {
        val current = state ?: return null
        val next = refreshEditor(transform(current))
        state = next
        persistContactEditor()
        rebuild()
        return next
    }

    private fun openEditor(ed: ContactEditorView, original: ContactEditorView, originScreen: T1Screen, originBrand: String, originDeal: String?) {
        session++
        this.originScreen = if (originScreen == T1Screen.Deal) T1Screen.Deal else if (originScreen == T1Screen.Brand) T1Screen.Brand else T1Screen.Home
        originBrandId = originBrand
        originDealId = originDeal
        this.original = original
        state = refreshEditor(ed)
        rebuild()
    }

    private fun persistContactEditor() {
        val ed = state ?: return
        val repo = repository() ?: return
        if (!ed.dirty) {
            repo.clearContactEditorDraft()
            return
        }
        val json = JSONObject()
            .put("contactId", ed.contactId.orEmpty())
            .put("brandId", ed.contextBrandId)
            .put("brandName", ed.contextBrandName)
            .put("screen", originScreen.name)
            .put("dealId", originDealId.orEmpty())
            .put("name", ed.name)
            .put("phone", ed.phone)
            .put("lineName", ed.lineName)
            .put("email", ed.email)
            .put("company", ed.company)
            .put("title", ed.title)
            .put("companyPhone", ed.companyPhone)
            .put("phoneExtension", ed.phoneExtension)
            .put("taxId", ed.taxId)
            .put("moreExpanded", ed.moreExpanded)
            .put("brands", JSONArray(ed.selectedBrandIds))
        val pendingArray = JSONArray()
        ed.pendingNewBrands.forEach { pending ->
            pendingArray.put(JSONObject().put("name", pending.name).put("requestId", pending.requestId))
        }
        json.put("newBrands", pendingArray)
        repo.setContactEditorDraftJson(json.toString())
    }
}
