package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandImportRow
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.ContactSyncCoordinator
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.timeline.NoteWriteResult
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import kotlinx.coroutines.CancellationException

private const val SESSION_KEY = "brand_import_session"

sealed interface ImportAnalyzed {
    data class Ready(val session: ImportSession) : ImportAnalyzed
    /** 什麼都還沒寫；名單留著可以重試。 */
    data class Failed(val message: String) : ImportAnalyzed
}

/** 復原之後：`kept`＝後來改過所以留著的，`failed`＝這次沒收回、可以再按的。 */
data class ImportUndone(val session: ImportSession?, val kept: List<String>, val failed: List<String>)

/** 這一家要寫的東西（不含使用者拿掉與還沒決定的）。 */
val ImportDraft.writable: List<ImportItem> get() = items.filter { !it.excluded && it.kind != ImportKind.UNSURE }

private class ItemFailed(message: String) : Exception(message)
private class Offline : Exception()

private enum class Undo { DONE, KEPT, FAILED }

/**
 * 匯入名單的整理、寫入與整批復原（票 #442）。只走連網；寫入用品牌、聯絡人、備註既有的路徑，
 * 每個動作的 id 由批次編號組成，重送不會多一份。
 */
class BrandImportRun(
    private val vault: Vault,
    private val api: CloudApi?,
    private val catalog: BrandCatalog,
    private val timeline: TimelineWrites,
    private val contacts: ContactCloud,
    private val online: () -> Boolean,
) {
    fun session(): ImportSession? = vault.setting(SESSION_KEY)?.let(ImportSession::read)

    fun save(session: ImportSession) = vault.setSetting(SESSION_KEY, session.toJson())

    fun clear() = vault.clearSetting(SESSION_KEY)

    fun brands() = catalog.cached()

    fun allContacts() = vault.allContacts()

    /** 電話在這裡換成代號才送出去；回來對回原列，再和剛讀到的品牌、聯絡人比。 */
    suspend fun analyze(session: ImportSession): ImportAnalyzed {
        val client = api?.takeIf { online() } ?: return ImportAnalyzed.Failed(OFFLINE)
        return try {
            val mask = ImportMask()
            val masked = maskRows(session.rows, mask)
            val request = BrandImportRequest.newBuilder()
                .addAllRows(masked.map { BrandImportRow.newBuilder().setRow(it.row).setSheet(it.sheet).addAllCells(it.cells).build() })
                .build()
            val response = client.analyzeBrandList(request)
            // 讀不到現有的品牌就不比：拿舊清單比會重複建立。
            if (!refresh()) return ImportAnalyzed.Failed(OFFLINE)
            val draft = readImport(response, session.rows, masked, mask)
            val ready = session.copy(stage = ImportStage.PREVIEW, draft = draft.copy(items = matchImport(draft.items, brands(), allContacts())))
            // 整理途中放棄或換了一份：不能把它存回來。
            if (this.session()?.batch != session.batch) return ImportAnalyzed.Failed(FAILED)
            save(ready)
            ImportAnalyzed.Ready(ready)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ApiException) {
            ImportAnalyzed.Failed(if (failure.code == ApiException.CODE_NETWORK || failure.isTimeout) OFFLINE else failure.message.ifBlank { FAILED })
        } catch (_: Exception) {
            ImportAnalyzed.Failed(FAILED)
        }
    }

    private suspend fun refresh(): Boolean = catalog.refresh() && contacts.sync.pullContacts()

    /** 加入（或接著上次沒做完的）。斷網就停，做完的留著、沒做的下次補。 */
    suspend fun apply(start: ImportSession): ImportSession {
        var session = start.copy(stage = ImportStage.APPLIED)
        save(session)
        if (!online() || !refresh()) return session
        for (item in session.draft.writable) {
            if (session.outcomes[item.id]?.done == true) continue
            fun keep(outcome: ItemOutcome) {
                session = session.copy(outcomes = session.outcomes + (item.id to outcome))
                save(session)
            }
            try {
                write(session.batch, session, item, session.outcomes[item.id]?.copy(message = "") ?: ItemOutcome(), ::keep)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Offline) {
                break
            } catch (failure: Exception) {
                val network = failure is ApiException && (failure.code == ApiException.CODE_NETWORK || failure.isTimeout)
                if (network || !online()) break
                keep((session.outcomes[item.id] ?: ItemOutcome()).copy(message = failure.message.orEmpty().ifBlank { FAILED }))
            }
        }
        contacts.sync.changed()
        return session
    }

    private suspend fun write(
        batch: String,
        session: ImportSession,
        item: ImportItem,
        start: ItemOutcome,
        keep: (ItemOutcome) -> Unit,
    ) {
        var outcome = start
        fun record(next: ItemOutcome) {
            outcome = next
            keep(next)
        }
        if (outcome.brandId.isEmpty()) record(brandFor(batch, session, item, outcome))
        val brandId = outcome.brandId
        if (item.kind == ImportKind.EXISTING && !outcome.noteSaved) {
            val note = cloudSafe(item.note)
            val brand = brands().firstOrNull { it.brandId == brandId }
            if (outcome.noteBase < 0 && note.isNotEmpty() && brand != null && brand.note.isBlank()) {
                record(outcome.copy(noteWritten = note, noteBase = brand.revision))
            }
            if (outcome.noteBase >= 0) {
                when (val result = timeline.setBrandNote(brandId, outcome.noteWritten, outcome.noteBase, "imp_note_${batch}_${item.id}")) {
                    NoteWriteResult.Saved -> record(outcome.copy(noteSaved = true))
                    // 別處剛寫了備註：不蓋。
                    is NoteWriteResult.Conflict -> record(outcome.copy(noteWritten = "", noteBase = -1))
                    is NoteWriteResult.Failed -> fail(result.message)
                }
            }
        }
        item.contacts.forEachIndexed { index, raw ->
            if (outcome.contacts.none { it.index == index }) {
                writeContact("imp_ct_${batch}_${item.id}_$index", index, safe(raw), brandId)?.let {
                    record(outcome.copy(contacts = outcome.contacts + it))
                }
            }
        }
        record(outcome.copy(done = true))
    }

    private suspend fun brandFor(batch: String, session: ImportSession, item: ImportItem, outcome: ItemOutcome): ItemOutcome {
        if (item.kind == ImportKind.EXISTING) return outcome.copy(brandId = requireNotNull(item.brandId))
        val twins = session.draft.writable.filter { it.kind == ImportKind.NEW && BrandNameRules.sameName(it.name, item.name) }
        // 使用者把兩家併成同一個名字：只建一次。
        twins.firstNotNullOfOrNull { session.outcomes[it.id]?.takeIf { done -> done.createdBrand } }
            ?.let { return outcome.copy(brandId = it.brandId) }
        val name = cloudSafe(item.name).trim()
        if (name.isEmpty() || name.codePointCount(0, name.length) > BrandNameRules.MAX_CHARS) fail(NAME_PROBLEM)
        val note = clipNote(twins.map { cloudSafe(it.note) }.filter { it.isNotEmpty() }.distinct().joinToString("\n"))
        val brand = catalog.createImported("imp_${batch}_${item.id}", name, note)
        if (brand.brandId.isBlank()) fail(FAILED)
        return outcome.copy(brandId = brand.brandId, createdBrand = true)
    }

    /** 使用者在預覽裡改過的字，寫出去前再拿掉一次電話。 */
    private fun safe(contact: ImportedContact): ImportedContact = contact.copy(
        name = cloudSafe(contact.name),
        title = cloudSafe(contact.title),
        email = contact.email.takeUnless(::emailCarriesPhone).orEmpty(),
    )

    private suspend fun writeContact(mutationId: String, index: Int, imported: ImportedContact, brandId: String): ContactRecord? {
        // 第二輪：雲端說這個 Email 已經有人、或別處剛改過，讀回現況後重算要寫什麼。
        repeat(2) {
            when (val step = contactStep(imported, brandId, allContacts()) ?: return null) {
                is ContactStep.Create -> {
                    val draft = step.draft
                    val saved = if (draft.name.isBlank() && draft.email.isNullOrBlank()) {
                        (vault.createContact(draft) as? ContactWriteResult.Saved)?.contact
                    } else {
                        // 拿掉 Email 是另一份內容：沿用舊 id，雲端只會重放上次的拒絕。
                        val id = if (draft.email.isNullOrBlank() && imported.email.isNotEmpty()) "${mutationId}_noemail" else mutationId
                        when (val result = contacts.sync.createContact(draft, id, vault::saveCloudCreatedContact)) {
                            is ContactCreateOutcome.Saved -> result.contact
                            is ContactCreateOutcome.Existing -> null
                            is ContactCreateOutcome.Failed -> fail(result.message)
                            ContactCreateOutcome.Abandoned -> throw Offline()
                        }
                    }
                    if (saved != null) return ContactRecord(index, saved.id, created = true, values = saved.values())
                }
                is ContactStep.Fill -> {
                    when (val result = contacts.edits.save(step.contact.id, null, step.draft, vault::updateContact)) {
                        is ContactEditResult.Written -> when (val written = result.result) {
                            is ContactWriteResult.Saved -> {
                                val joined = if (brandId in step.contact.brandIds) "" else brandId
                                return ContactRecord(index, written.contact.id, created = false, step.filled, written.contact.values(), joined)
                            }
                            is ContactWriteResult.Existing -> Unit
                            else -> fail(FAILED)
                        }
                        is ContactEditResult.Failed -> fail(result.message)
                        is ContactEditResult.Stale, ContactEditResult.Gone -> Unit
                    }
                }
            }
        }
        // 兩輪都沒收下、還有東西沒寫：不能算完成。
        if (contactStep(imported, brandId, allContacts()) != null) fail(ContactSyncCoordinator.UNAVAILABLE)
        return null
    }

    private fun fail(message: String): Nothing =
        throw if (message == ContactSyncCoordinator.NO_NETWORK) Offline() else ItemFailed(message)

    /** 整批復原：先收聯絡人與備註，品牌最後（雲端只收回底下沒東西的品牌）。 */
    suspend fun undo(start: ImportSession): ImportUndone {
        val names = start.draft.items.filter { it.id in start.outcomes }
        if (!online() || !refresh()) return ImportUndone(start, emptyList(), names.map { it.name })
        // 開始收回就回不到「加入」：中途斷網只能接著收。
        var session = start.copy(stage = ImportStage.UNDOING).also(::save)
        val kept = linkedSetOf<String>()
        val failed = linkedSetOf<String>()
        fun keep(id: Int, outcome: ItemOutcome) {
            session = session.copy(outcomes = session.outcomes + (id to outcome))
            save(session)
        }
        fun tally(name: String, result: Undo) {
            if (result == Undo.KEPT) kept += name
            if (result == Undo.FAILED) failed += name
        }
        for (item in names.asReversed()) {
            var outcome = session.outcomes.getValue(item.id)
            for (record in outcome.contacts.asReversed()) {
                val result = undoContact(record)
                tally(item.name, result)
                if (result != Undo.FAILED) {
                    outcome = outcome.copy(contacts = outcome.contacts - record, done = false)
                    keep(item.id, outcome)
                }
            }
            if (outcome.noteSaved) {
                val result = undoNote(session.batch, item.id, outcome)
                tally(item.name, result)
                if (result != Undo.FAILED) keep(item.id, outcome.copy(noteSaved = false, noteBase = -1, done = false))
            }
        }
        for (item in names.asReversed()) {
            val outcome = session.outcomes.getValue(item.id)
            if (outcome.createdBrand && outcome.contacts.isEmpty()) {
                val result = undoBrand(outcome.brandId)
                tally(item.name, result)
                if (result != Undo.FAILED) keep(item.id, outcome.copy(createdBrand = false, done = false))
            }
        }
        contacts.sync.changed()
        if (failed.isEmpty()) {
            clear()
            return ImportUndone(null, kept.toList(), emptyList())
        }
        return ImportUndone(session, kept.toList(), failed.toList())
    }

    private suspend fun undoContact(record: ContactRecord): Undo {
        val current = vault.contact(record.contactId) ?: return Undo.DONE
        val now = current.values()
        if (record.created) {
            if (now != record.values) return Undo.KEPT
            val gone = if (current.cloudContactId != null) contacts.deletes.now(current) else vault.deleteContact(current.id)
            return if (gone) Undo.DONE else Undo.FAILED
        }
        fun untouched(field: String) = field in record.filled && now[field] == record.values[field]
        fun restored(field: String, value: String?) = if (untouched(field)) null else value
        val brandIds = if (record.joinedBrand.isNotEmpty() && current.brandIds.size > 1) current.brandIds - record.joinedBrand else current.brandIds
        val draft = ContactDraft(
            name = restored("name", current.name).orEmpty(),
            brandIds = brandIds,
            phone = restored("phone", current.phone),
            companyPhone = restored("companyPhone", current.companyPhone),
            phoneExtension = restored("phoneExtension", current.phoneExtension),
            lineName = current.lineName,
            email = restored("email", current.email),
            company = current.company,
            title = restored("title", current.title),
            taxId = current.taxId,
            origin = current.origin,
            cloudContactId = current.cloudContactId,
            cloudRevision = current.cloudRevision,
            cloudSyncProblem = current.cloudSyncProblem,
        )
        val changed = record.filled.any { !untouched(it) }
        return when (val result = contacts.edits.save(current.id, null, draft, vault::updateContact)) {
            is ContactEditResult.Written -> if (result.result is ContactWriteResult.Saved && !changed) Undo.DONE else Undo.KEPT
            is ContactEditResult.Failed -> Undo.FAILED
            is ContactEditResult.Stale, ContactEditResult.Gone -> Undo.FAILED
        }
    }

    private suspend fun undoNote(batch: String, itemId: Int, outcome: ItemOutcome): Undo {
        val brand = brands().firstOrNull { it.brandId == outcome.brandId } ?: return Undo.DONE
        if (brand.note != outcome.noteWritten) return Undo.KEPT
        return when (timeline.setBrandNote(brand.brandId, "", brand.revision, "imp_unnote_${batch}_${itemId}_${brand.revision}")) {
            NoteWriteResult.Saved -> Undo.DONE
            is NoteWriteResult.Conflict, is NoteWriteResult.Failed -> Undo.FAILED
        }
    }

    private suspend fun undoBrand(brandId: String): Undo = try {
        catalog.undoCreate(brandId)
        Undo.DONE
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: ApiException) {
        // 409＝底下已經有東西或改過名；404＝已經不在了。
        when (failure.status) {
            409 -> Undo.KEPT
            404 -> Undo.DONE
            else -> Undo.FAILED
        }
    } catch (_: Exception) {
        Undo.FAILED
    }

    companion object {
        const val OFFLINE = ContactSyncCoordinator.NO_NETWORK
        const val FAILED = "沒有成功，請再試一次"
        const val NAME_PROBLEM = "名稱空白或超過 ${BrandNameRules.MAX_CHARS} 字"
    }
}

/** 寫完那一刻的值；復原時一樣才收回。 */
private fun Contact.values(): Map<String, String> = mapOf(
    "name" to name,
    "title" to title.orEmpty(),
    "email" to email.orEmpty(),
    "phone" to phone.orEmpty(),
    "companyPhone" to companyPhone.orEmpty(),
    "phoneExtension" to phoneExtension.orEmpty(),
    "brands" to brandIds.sorted().joinToString(","),
)
