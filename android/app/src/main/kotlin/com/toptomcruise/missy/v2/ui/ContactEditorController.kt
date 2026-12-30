package com.toptomcruise.missy.v2.ui

import android.content.Context
import android.net.Uri
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.contact.ContactStore
import com.toptomcruise.missy.v2.data.contact.ContactCloudBase
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactDeletes
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.ContactSyncCoordinator
import com.toptomcruise.missy.v2.data.contact.cloudBase
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.KnownBrand
import com.toptomcruise.missy.v2.data.contact.maskPhone
import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.deal.BrandNameResult
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.state.saveContactEdit
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.ocr.CardOcrErrorCode
import com.toptomcruise.missy.v2.ocr.CardOcrException
import com.toptomcruise.missy.v2.ocr.CardOcrFields
import com.toptomcruise.missy.v2.ocr.CardOcrFiles
import com.toptomcruise.missy.v2.ocr.CardOcrResult
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private sealed interface ContactSaveOutcome {
    data class BrandFailed(val message: String) : ContactSaveOutcome
    data class Failed(val message: String) : ContactSaveOutcome
    data class Store(val result: ContactWriteResult) : ContactSaveOutcome
    data class Stale(val cloud: Contact) : ContactSaveOutcome
    data object Gone : ContactSaveOutcome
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
    private val launchBound: (suspend () -> Unit) -> Job,
    private val isBoundTo: (MissyRepository) -> Boolean,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
    private val notifyUndo: (String, String) -> Unit,
    private val clearUndoNotice: (String) -> Unit,
    private val context: Context,
    private val recognizeCard: suspend (Uri) -> CardOcrResult,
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
    private var scanJob: Job? = null
    private var scanPhoto: File? = null
    private var scanAttempt = 0L

    /** 票 #375：既有聯絡人在卡片上點字就改；這裡的整頁表單只剩新增和名片核對。 */
    val cards = ContactCardController(repository, store, knownBrands, launchBound, rebuild)

    fun reset() {
        cards.reset()
        scanJob?.cancel()
        scanJob = null
        scanAttempt++
        scanPhoto?.let(CardOcrFiles::delete)
        scanPhoto = null
        runCatching { CardOcrFiles.deleteAll(context) }
        state = null
        original = null
        session++
        undo.clear()
        pendingNavigation = null
    }

    fun cardsForBrand(brandId: String, brandDisplayName: String): List<ContactCardView> {
        val current = store() ?: return emptyList()
        val brands = knownBrandViews(brandId, brandDisplayName)
        val deletes = repository()?.contactCloud?.deletes
        return current.contactsForBrand(brandId)
            .filterNot { deletes?.hides(it.id) == true }
            .map { toContactCard(it, brands).copy(deleteFailed = deletes?.failed(it.id) == true) }
    }

    /** 所有會換掉底頁的入口共用這一個閘門：沒變更直接關表單換頁；有變更先問，放棄才執行。 */
    fun runAfterGuard(navigation: () -> Unit) {
        val ed = state
        if (ed == null) {
            navigation()
            return
        }
        if (ed.saving) return
        if (hasUnsaved(ed)) {
            askToLeave(ed, navigation)
            return
        }
        leaveAfterCard(ed, navigation) {
            closeContactEditor()
            navigation()
        }
    }

    private fun askToLeave(ed: ContactEditorView, navigation: (() -> Unit)?) {
        pendingNavigation = navigation
        state = ed.copy(leaveConfirm = true)
        rebuild()
    }

    /** 卡片頁打了的字先存再走；存不成就留在頁面上讓他看到，再走一次才問要不要放棄。 */
    private fun leaveAfterCard(ed: ContactEditorView, navigation: (() -> Unit)? = null, leave: () -> Unit) {
        val id = ed.contactId?.takeIf { ed.scan == null }
        if (id == null || !cards.hasUnsaved(id)) return leave()
        if (cards.hasFailed(id)) return askToLeave(ed, navigation)
        launchBound {
            cards.flush(id)
            if (state?.contactId == id && !cards.hasUnsaved(id)) leave()
        }
    }

    fun undoDelete(clientMutationId: String): Boolean {
        if (clientMutationId.startsWith(ContactDeletes.MUTATION_PREFIX)) {
            if (repository()?.contactCloud?.deletes?.undo(clientMutationId) == true) {
                clearUndoNotice(clientMutationId)
                rebuild()
            } else {
                notify("沒有復原：已經超過 4${NO_BREAK_SPACE}秒")
            }
            return true
        }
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
            val restoredMutationId = o.optString("cloudMutationId").takeIf { it.isNotBlank() }
                ?: if (contactId == null) newContactMutationId() else ""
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
                cloudMutationId = restoredMutationId,
                cloudBase = o.optJSONObject("cloudBase")?.let(::cloudBaseFromJson) ?: base.cloudBase,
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
        val blank = blankEditor(brandId, name, brands).copy(cloudMutationId = newContactMutationId())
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
            val cleared = if (it.failed) it.copy(failed = false, failedTitle = null) else it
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
        when (ed.scan?.phase) {
            CardScanPhase.SOURCE -> { dismissScanSource(); return }
            CardScanPhase.RECOGNIZING -> { cancelScan(clearScan = true); return }
            CardScanPhase.PERMISSION_DENIED -> {
                state = ed.copy(scan = CardScanView(CardScanPhase.SOURCE))
                rebuild()
                return
            }
            CardScanPhase.UNREADABLE, CardScanPhase.FAILED -> { cancelScan(clearScan = true); return }
            CardScanPhase.REVIEW, null -> Unit
        }
        if (hasUnsaved(ed)) askToLeave(ed, null) else leaveAfterCard(ed) { closeContactEditor() }
    }

    // ---------------------------------------------------------------- 票 #192 掃描名片

    private fun hasUnsaved(ed: ContactEditorView): Boolean =
        ed.dirty || ed.scan?.phase == CardScanPhase.REVIEW

    private fun cancelScan(clearScan: Boolean) {
        scanJob?.cancel()
        scanJob = null
        scanAttempt++
        scanPhoto?.let(CardOcrFiles::delete)
        scanPhoto = null
        if (clearScan) {
            val ed = state
            if (ed != null) {
                state = ed.copy(scan = null)
                rebuild()
            }
        }
    }

    fun openScanSource() {
        val ed = state ?: return
        if (ed.saving) return
        // 卡片上剛改過的字已經寫進手機：掃名片要從現在這一版開始，不能拿打開頁面時的舊值蓋回去。
        val fresh = ed.contactId?.takeUnless { ed.dirty }?.let { store()?.contact(it) }?.let { contact ->
            editorFromContact(contact, ed.contextBrandId, ed.contextBrandName, knownBrandViews(ed.contextBrandId, ed.contextBrandName))
                .also { original = it }
        }
        state = refreshEditor(fresh ?: ed).copy(scan = CardScanView(CardScanPhase.SOURCE))
        rebuild()
    }

    fun dismissScanSource() {
        val ed = state ?: return
        if (ed.scan?.phase != CardScanPhase.SOURCE) return
        state = ed.copy(scan = null)
        rebuild()
    }

    fun useManualInput() {
        val ed = state ?: return
        if (ed.saving) return
        cancelScan(clearScan = false)
        state = ed.copy(scan = null)
        rebuild()
    }

    fun showCameraPermissionDenied() {
        val ed = state ?: return
        if (ed.scan == null) return
        state = ed.copy(scan = CardScanView(CardScanPhase.PERMISSION_DENIED))
        rebuild()
    }

    fun retryRecognition() {
        val ed = state ?: return
        if (ed.scan?.phase != CardScanPhase.FAILED) return
        val file = scanPhoto
        if (file == null || !file.isFile) {
            scanPhoto = null
            state = ed.copy(scan = CardScanView(CardScanPhase.UNREADABLE))
            rebuild()
            return
        }
        startRecognition(file, ed.scan.source ?: CardScanSource.PICKER)
    }

    fun finishPhotoPick(uri: Uri?) {
        val ed = state ?: return
        if (ed.saving || ed.scan == null) return
        if (uri == null) {
            state = ed.copy(scan = CardScanView(CardScanPhase.SOURCE))
            rebuild()
            return
        }
        cancelScan(clearScan = false)
        val attempt = scanAttempt
        state = ed.copy(scan = CardScanView(CardScanPhase.RECOGNIZING, source = CardScanSource.PICKER, progress = 0.08f))
        rebuild()
        launchCardRecognition(uri, CardScanSource.PICKER, attempt)
    }

    fun finishCameraCapture(success: Boolean, photoPath: String?) {
        val ed = state ?: return
        if (ed.scan == null) {
            photoPath?.let { CardOcrFiles.delete(File(it)) }
            return
        }
        if (!success || photoPath.isNullOrBlank()) {
            photoPath?.let { CardOcrFiles.delete(File(it)) }
            state = ed.copy(scan = CardScanView(CardScanPhase.SOURCE))
            rebuild()
            return
        }
        val file = File(photoPath)
        if (!file.isFile || file.length() == 0L) {
            CardOcrFiles.delete(file)
            state = ed.copy(scan = CardScanView(CardScanPhase.UNREADABLE))
            rebuild()
            return
        }
        startRecognition(file, CardScanSource.CAMERA)
    }

    private fun startRecognition(file: File, source: CardScanSource) {
        val ed = state ?: return
        val previous = scanPhoto
        scanJob?.cancel()
        scanJob = null
        scanAttempt++
        if (previous != null && previous.absolutePath != file.absolutePath) CardOcrFiles.delete(previous)
        scanPhoto = file
        val attempt = scanAttempt
        state = ed.copy(scan = CardScanView(CardScanPhase.RECOGNIZING, source = source, progress = 0.08f, imagePath = file.absolutePath))
        rebuild()
        launchCardRecognition(Uri.fromFile(file), source, attempt, existingFile = file)
    }

    private fun launchCardRecognition(uri: Uri, source: CardScanSource, attempt: Long, existingFile: File? = null) {
        scanJob = launchBound {
            coroutineScope {
            val token = session
            val progressJob = launch {
                var p = 0.08f
                while (isActive && p < 0.9f) {
                    delay(160)
                    p = (p + 0.05f).coerceAtMost(0.9f)
                    if (token == session && attempt == scanAttempt) {
                        val cur = state ?: break
                        if (cur.scan?.phase == CardScanPhase.RECOGNIZING) {
                            state = cur.copy(scan = cur.scan.copy(progress = p))
                            rebuild()
                        }
                    }
                }
            }
            try {
                val file = existingFile ?: withContext(Dispatchers.IO) { materialize(uri) }
                if (token != session || attempt != scanAttempt) {
                    if (existingFile == null) CardOcrFiles.delete(file)
                    return@coroutineScope
                }
                scanPhoto = file
                val current = state
                if (current != null && current.scan?.phase == CardScanPhase.RECOGNIZING) {
                    state = current.copy(scan = current.scan.copy(imagePath = file.absolutePath))
                    rebuild()
                }
                val result = withContext(Dispatchers.IO) { recognizeCard(Uri.fromFile(file)) }
                progressJob.cancel()
                if (token != session || attempt != scanAttempt) {
                    if (existingFile == null) CardOcrFiles.delete(file)
                    return@coroutineScope
                }
                applyRecognition(file, source, result.fields)
            } catch (c: CancellationException) {
                progressJob.cancel()
                throw c
            } catch (e: CardOcrException) {
                progressJob.cancel()
                if (token != session || attempt != scanAttempt) return@coroutineScope
                onRecognitionFailed(e, source)
            } catch (e: Exception) {
                progressJob.cancel()
                if (token != session || attempt != scanAttempt) return@coroutineScope
                onRecognitionFailed(CardOcrException(CardOcrErrorCode.INFERENCE_FAILED, "Card OCR failed", e), source)
            }
            }
        }
    }

    private fun materialize(uri: Uri): File {
        val scheme = uri.scheme
        if (scheme == "file") {
            val path = uri.path
            if (path != null) {
                val file = File(path).canonicalFile
                val root = File(context.cacheDir, "ocr-card").canonicalFile
                if (file.path.startsWith(root.path + File.separator) && file.isFile) return file
            }
        }
        val target = CardOcrFiles.createTempCardFile(context)
        try {
            val source = when (scheme) {
                "content" -> context.contentResolver.openInputStream(uri)
                "file" -> uri.path?.let { File(it).inputStream() }
                else -> null
            } ?: throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Cannot open card image")
            source.use { input -> target.outputStream().use { out -> input.copyTo(out) } }
            if (target.length() == 0L) throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Empty card image")
            return target
        } catch (e: CardOcrException) {
            CardOcrFiles.delete(target)
            throw e
        } catch (e: Exception) {
            CardOcrFiles.delete(target)
            throw CardOcrException(CardOcrErrorCode.IMAGE_UNREADABLE, "Cannot read card image", e)
        }
    }

    private fun applyRecognition(file: File, source: CardScanSource, f: CardOcrFields) {
        val ed = state ?: return
        val anyField = listOf(f.name, f.title, f.company, f.email, f.phone, f.mobile, f.extension, f.lineName, f.taxId).any { it != null }
        val next = ed.copy(
            name = f.name?.value.orEmpty(),
            phone = f.mobile?.value.orEmpty(),
            lineName = f.lineName?.value.orEmpty(),
            email = f.email?.value.orEmpty(),
            company = f.company?.value.orEmpty(),
            title = f.title?.value.orEmpty(),
            companyPhone = f.phone?.value.orEmpty(),
            phoneExtension = f.extension?.value.orEmpty(),
            taxId = f.taxId?.value.orEmpty(),
            origin = ContactOrigin.CARD,
            scan = CardScanView(
                phase = CardScanPhase.REVIEW,
                source = source,
                progress = 1f,
                imagePath = file.absolutePath,
                noFieldsRecognized = !anyField,
            ),
        )
        state = refreshEditor(next)
        rebuild()
    }

    private fun onRecognitionFailed(error: CardOcrException, source: CardScanSource) {
        val ed = state ?: return
        if (error.code == CardOcrErrorCode.IMAGE_UNREADABLE) {
            scanPhoto?.let(CardOcrFiles::delete)
            scanPhoto = null
            state = ed.copy(scan = CardScanView(CardScanPhase.UNREADABLE, source = source))
        } else {
            state = ed.copy(
                scan = CardScanView(
                    phase = CardScanPhase.FAILED,
                    source = source,
                    imagePath = scanPhoto?.absolutePath,
                ),
            )
        }
        rebuild()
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
        state?.contactId?.takeIf { state?.scan == null }?.let(cards::discard)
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
        val mutationId = ed.cloudMutationId.ifBlank { if (isAdd) newContactMutationId() else "" }
        state = ed.copy(saving = true, failed = false, saveError = null, leaveConfirm = false, cloudMutationId = mutationId)
        persistContactEditor()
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
                    val result = if (isAdd) {
                        when (val outcome = repo.createContactOnline(draft, mutationId) { candidate -> currentStore.saveCloudCreatedContact(candidate) }) {
                            is ContactCreateOutcome.Saved -> ContactSaveOutcome.Store(ContactWriteResult.Saved(outcome.contact))
                            is ContactCreateOutcome.Existing -> ContactSaveOutcome.Store(ContactWriteResult.Existing(outcome.contact))
                            is ContactCreateOutcome.Failed -> ContactSaveOutcome.Failed(outcome.message)
                            ContactCreateOutcome.Abandoned -> ContactSaveOutcome.Failed("")
                        }
                    } else {
                        when (val edit = repo.saveContactEdit(ed.contactId!!, ed.cloudBase, draft, currentStore::updateContact)) {
                            is ContactEditResult.Written -> ContactSaveOutcome.Store(edit.result)
                            is ContactEditResult.Stale -> ContactSaveOutcome.Stale(edit.cloud)
                            ContactEditResult.Gone -> ContactSaveOutcome.Gone
                            is ContactEditResult.Failed -> ContactSaveOutcome.Failed(edit.message)
                        }
                    }
                    result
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
                        is ContactSaveOutcome.Failed -> {
                            state = current.copy(saving = false, failed = true, saveError = value.message.ifBlank { null })
                            persistContactEditor()
                            rebuild()
                        }
                        is ContactSaveOutcome.Stale -> showCloudVersion(current, value.cloud)
                        ContactSaveOutcome.Gone -> {
                            state = current.copy(saving = false, goneElsewhere = true, cloudNotice = null)
                            repo.clearContactEditorDraft()
                            rebuild()
                        }
                        is ContactSaveOutcome.Store -> when (val r = value.result) {
                            is ContactWriteResult.Saved -> {
                                // 改得成代表使用者已經不打算刪它了：沒送出去的刪除一併收掉。
                                repo.contactCloud.deletes.dismiss(r.contact.id)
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
                                val provided = toContactCard(r.contact, current.knownBrands)
                                // 雲端已把這個衝突回執綁在舊 mutation id：換新 id，改欄位後才送得出新內容。
                                val rotated = if (isAdd) newContactMutationId() else current.cloudMutationId
                                val refreshed = refreshEditor(
                                    current.copy(
                                        saving = false,
                                        existing = provided,
                                        existingReason = reason,
                                        cloudMutationId = rotated,
                                    ),
                                )
                                state = if (refreshed.existing == null) refreshed.copy(existing = provided, existingReason = reason) else refreshed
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
        if (deleting.cloudContactId != null) {
            deleteUploaded(ed, deleting)
            return
        }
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

    /** 已上雲的聯絡人（票 #292）：連網才刪，4 秒內可以復原，雲端收下才移除手機那一列。 */
    private fun deleteUploaded(ed: ContactEditorView, deleting: Contact) {
        val repo = repository() ?: return
        // 頁面上看到的就是手機現在這一版（卡片即時更新）。
        val undoId = repo.contactCloud.deletes.start(deleting, deleting.cloudRevision)
        if (undoId == null) {
            state = ed.copy(failed = true, failedTitle = "沒有刪除", saveError = ContactSyncCoordinator.NO_NETWORK)
            rebuild()
            return
        }
        closeContactEditor()
        notifyUndo("已刪除聯絡人 ${deleting.name}", undoId)
    }

    /** 別的手機先改過：沒動過的欄位換成雲端現在的，打過的字與手機上的電話保留，讓使用者看完再決定。 */
    private fun showCloudVersion(current: ContactEditorView, cloud: Contact) {
        val seen = current.cloudBase
        val brands = current.knownBrands
        fun merge(typed: String, before: String?, now: String) = if (before != null && typed.trim() == before.trim()) now else typed
        original = editorFromContact(cloud, current.contextBrandId, current.contextBrandName, brands)
        state = refreshEditor(
            current.copy(
                saving = false,
                name = merge(current.name, seen?.name, cloud.name),
                email = merge(current.email, seen?.email, cloud.email.orEmpty()),
                title = merge(current.title, seen?.title, cloud.title.orEmpty()),
                selectedBrandIds = if (seen != null && current.selectedBrandIds.toSet() == seen.brandIds.toSet()) cloud.brandIds else current.selectedBrandIds,
                cloudBase = cloud.cloudBase(),
                cloudNotice = cloud.toCloudNotice(brands),
            ),
        )
        persistContactEditor()
        rebuild()
    }

    private fun closeContactEditor() {
        scanJob?.cancel()
        scanJob = null
        scanAttempt++
        scanPhoto?.let(CardOcrFiles::delete)
        scanPhoto = null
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
            cloudBase = contact.cloudBase(),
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
        val deletes = repository()?.contactCloud?.deletes
        val match = currentStore.allContacts().firstOrNull { existing ->
            existing.id != ed.contactId && deletes?.hides(existing.id) != true && wanted.any { it in ContactMatcher.identityKeys(existing.phone, existing.email) }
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

    private fun newContactMutationId(): String =
        "cm_contact_" + java.util.UUID.randomUUID().toString().replace("-", "")

    private fun persistContactEditor() {
        val ed = state ?: return
        // 票 #192：名片候選只在記憶體，未按儲存前不寫進任何本機草稿。
        if (ed.scan != null) return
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
            .put("cloudMutationId", ed.cloudMutationId)
            .put("brands", JSONArray(ed.selectedBrandIds))
        val pendingArray = JSONArray()
        ed.pendingNewBrands.forEach { pending ->
            pendingArray.put(JSONObject().put("name", pending.name).put("requestId", pending.requestId))
        }
        json.put("newBrands", pendingArray)
        ed.cloudBase?.let { json.put("cloudBase", cloudBaseToJson(it)) }
        repo.setContactEditorDraftJson(json.toString())
    }

    private fun cloudBaseToJson(base: ContactCloudBase): JSONObject = JSONObject()
        .put("revision", base.revision)
        .put("name", base.name)
        .put("email", base.email)
        .put("title", base.title)
        .put("brands", JSONArray(base.brandIds))

    private fun cloudBaseFromJson(o: JSONObject): ContactCloudBase {
        val brands = o.optJSONArray("brands")
        return ContactCloudBase(
            revision = o.optLong("revision"),
            name = o.optString("name"),
            email = o.optString("email"),
            title = o.optString("title"),
            brandIds = if (brands == null) emptyList() else (0 until brands.length()).map(brands::getString),
        )
    }
}

/** 票 #292：衝突時給使用者看的雲端內容；表單、信稿補 Email、通話補姓名共用。 */
internal fun Contact.toCloudNotice(brands: List<KnownBrandView>) = ContactCloudNoticeView(
    name = name,
    title = title.orEmpty(),
    email = email.orEmpty(),
    brandNames = brandIds.mapNotNull { id -> brands.firstOrNull { it.id == id }?.name },
)
