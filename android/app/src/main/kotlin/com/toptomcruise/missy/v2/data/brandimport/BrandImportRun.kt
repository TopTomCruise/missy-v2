package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandImportRow
import com.toptomcruise.missy.v2.GenerateImportOpportunitiesRequest
import com.toptomcruise.missy.v2.ImportOpportunityCandidate
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.ContactSyncCoordinator
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.timeline.NoteWriteResult
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import java.time.LocalDate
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

private fun List<EntryRecord>.marked(index: Int, id: String = "", sent: Boolean = true) =
    map { if (it.index == index) it.copy(id = id, sent = sent) else it }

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
    private val deals: DealCoordinator? = null,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val online: () -> Boolean,
) {
    fun session(): ImportSession? = vault.setting(SESSION_KEY)?.let(ImportSession::read)

    fun save(session: ImportSession) = vault.setSetting(SESSION_KEY, session.toJson())

    fun clear() = vault.clearSetting(SESSION_KEY)

    fun brands() = catalog.cached()

    fun allContacts() = vault.allContacts()

    /** 日期換算與「過期了沒」用的今天（手機時區）。 */
    fun day(): LocalDate = today()

    /** 電話在這裡換成代號才送出去；回來對回原列，再和剛讀到的品牌、聯絡人比。 */
    suspend fun analyze(session: ImportSession): ImportAnalyzed {
        val client = api?.takeIf { online() } ?: return ImportAnalyzed.Failed(OFFLINE)
        return try {
            val mask = ImportMask()
            val masked = maskRows(session.rows, mask)
            val request = BrandImportRequest.newBuilder()
                .addAllRows(masked.map { BrandImportRow.newBuilder().setRow(it.row).setSheet(it.sheet).addAllCells(it.cells).build() })
                .setWithDeals(deals != null)
                .build()
            val response = client.analyzeBrandList(request)
            // 讀不到現有的品牌就不比：拿舊清單比會重複建立。
            if (!refresh()) return ImportAnalyzed.Failed(OFFLINE)
            val draft = readImport(response, session.rows, masked, mask, today())
            // 名單寫到案子才需要現有的商機：要拿它比「補到哪一個」和「是不是寫過了」。
            val known = if (draft.items.any { it.deals.isNotEmpty() }) loadKnown(client, touched(draft.items)) else emptyList()
            val matched = matchImport(draft.items, brands(), allContacts(), known, today())
            val ready = session.copy(stage = ImportStage.PREVIEW, draft = draft.copy(items = matched, known = known))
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

    /** 這幾家可能寫到的品牌：名稱對得上的，和預覽裡可以併進去的。 */
    private fun touched(items: List<ImportItem>): Set<String> {
        val brands = brands()
        return items.filter { it.deals.isNotEmpty() }.flatMap { item ->
            val names = item.targets + item.name
            brands.filter { brand -> names.any { looksAlike(brand.displayName, it) } }.map { it.brandId }
        }.toSet()
    }

    /** 每個商機的名稱都讀（預覽裡改了歸屬也挑得到）；往來與待辦只讀 [brandIds] 底下的。 */
    private suspend fun loadKnown(client: CloudApi, brandIds: Set<String>): List<KnownDeal> =
        client.workspaceDeals().dealsList.map { deal ->
            val snapshot = if (deal.brandId in brandIds) client.dealSnapshot(deal.dealId) else null
            KnownDeal(
                deal.dealId,
                deal.brandId,
                deal.shortName,
                snapshot?.notesList.orEmpty().map { ImportedEntry(it.text, it.occurredOn) },
                // 收掉的（含整批復原收回的）不算寫過，再匯一次列得出來。
                snapshot?.todosList.orEmpty().filter { it.state != TodoState.TODO_STATE_DISMISSED }
                    .map { ImportedEntry(it.text, it.due.dueDate) },
                deal.stage.toPhase(),
            )
        }

    /** 加入（或接著上次沒做完的）。斷網就停，做完的留著、沒做的下次補。 */
    suspend fun apply(start: ImportSession): ImportSession {
        var session = start.copy(stage = ImportStage.APPLIED)
        save(session)
        if (!online() || !refresh()) return session
        val known = mutableListOf<KnownDeal>()
        val dealing = session.draft.writable.filter { it.deals.isNotEmpty() }
        if (dealing.any { session.outcomes[it.id]?.done != true }) {
            // 加入前重讀：整理之後別處可能寫過了。讀不到就先不寫，免得寫兩份。
            val client = api ?: return session
            val brandIds = dealing.mapNotNull { it.brandId ?: session.outcomes[it.id]?.brandId }.toSet()
            try {
                known += loadKnown(client, brandIds)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return session
            }
        }
        for (item in session.draft.writable) {
            if (session.outcomes[item.id]?.done == true) continue
            fun keep(outcome: ItemOutcome) {
                session = session.copy(outcomes = session.outcomes + (item.id to outcome))
                save(session)
            }
            try {
                write(session.batch, session, item, session.outcomes[item.id]?.copy(message = "") ?: ItemOutcome(), known, ::keep)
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
        known: MutableList<KnownDeal>,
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
        if (item.deals.isNotEmpty()) {
            if (!outcome.dealsPlanned) {
                record(outcome.copy(deals = dealRecords(session.draft, item, brandId, known), dealsPlanned = true))
            }
            writeDeals(batch, item, brandId, outcome, known, ::record)
        }
        record(outcome.copy(done = true))
    }

    /** 動手前把這一家要寫的整份記下來：寫到一半斷線，接著做照這份，不因為雲端多了東西而重算。 */
    private fun dealRecords(draft: ImportDraft, item: ImportItem, brandId: String, known: List<KnownDeal>): List<DealRecord> {
        val opening = mutableListOf<DealRecord>()
        return planDeals(item.copy(brandId = brandId), known, draft.keepOverdue, today()).mapNotNull { planned ->
            val record = DealRecord(planned.index)
            fun entries(all: List<IndexedValue<ImportedEntry>>) = all.map { EntryRecord(it.index) }
            val target = when (val target = planned.target) {
                is DealTarget.NeedsPick -> return@mapNotNull null
                is DealTarget.Existing -> target.deal
                // 同一批另一列剛開過同名的：寫到那一個，不開第二個。
                is DealTarget.New -> known.firstOrNull { it.brandId == brandId && BrandNameRules.sameName(it.name, target.name) }
                    ?: return@mapNotNull record.copy(
                        name = target.name,
                        created = opening.none { BrandNameRules.sameName(it.name, target.name) },
                        notes = entries(planned.notes),
                        todos = entries(planned.todos),
                    ).also(opening::add)
            }
            val seen = Seen(target.notes.toMutableList(), target.todos.toMutableList())
            record.copy(
                dealId = target.dealId,
                name = target.name,
                notes = entries(planned.notes.filter { seen.takeNote(it.value) }),
                todos = entries(planned.todos.filter { seen.takeTodo(it.value) }),
            )
        }
    }

    private suspend fun writeDeals(
        batch: String,
        item: ImportItem,
        brandId: String,
        start: ItemOutcome,
        known: MutableList<KnownDeal>,
        record: (ItemOutcome) -> Unit,
    ) {
        var outcome = start
        fun change(at: Int, transform: (DealRecord) -> DealRecord) {
            outcome = outcome.copy(deals = outcome.deals.mapIndexed { index, it -> if (index == at) transform(it) else it })
            record(outcome)
        }
        val coordinator = deals ?: fail(FAILED)
        for (at in outcome.deals.indices) {
            val index = outcome.deals[at].index
            val deal = item.deals[index]
            if (outcome.deals[at].dealId.isEmpty()) {
                val name = outcome.deals[at].name
                change(at) { it.copy(sent = true) }
                val created = coordinator.createImportedDeal(
                    timeline.workspaceId, brandId, name, deal.stage, "imp_deal_${batch}_${item.id}_$index",
                )
                known += KnownDeal(created.dealId, brandId, created.shortName)
                // 同一家兩個同名的案子共用這一個。
                outcome = outcome.copy(
                    deals = outcome.deals.map { if (it.dealId.isEmpty() && BrandNameRules.sameName(it.name, name)) it.copy(dealId = created.dealId) else it },
                )
                record(outcome)
            }
            val dealId = outcome.deals[at].dealId
            fun learned(entry: ImportedEntry, note: Boolean) {
                val there = known.indexOfFirst { it.dealId == dealId }
                if (there < 0) return
                known[there] = known[there].let {
                    if (note) it.copy(notes = it.notes + entry) else it.copy(todos = it.todos + entry)
                }
            }
            for (noteIndex in outcome.deals[at].notes.filter { it.id.isEmpty() }.map { it.index }) {
                val note = deal.notes[noteIndex]
                change(at) { it.copy(notes = it.notes.marked(noteIndex, sent = true)) }
                val id = timeline.addImportedNote(dealId, note.text, note.date, noteMutation(batch, item.id, index, noteIndex))
                change(at) { it.copy(notes = it.notes.marked(noteIndex, id = id)) }
                learned(note, note = true)
            }
            for (todoIndex in outcome.deals[at].todos.filter { it.id.isEmpty() }.map { it.index }) {
                val todo = deal.todos[todoIndex]
                change(at) { it.copy(todos = it.todos.marked(todoIndex, sent = true)) }
                val saved = coordinator.createTodo(
                    timeline.workspaceId,
                    dealId,
                    todo.text,
                    todo.date,
                    todoMutation(batch, item.id, index, todoIndex),
                    imported = true,
                )
                change(at) { it.copy(todos = it.todos.marked(todoIndex, id = saved.todoId)) }
                learned(todo, note = false)
            }
        }
    }

    private fun noteMutation(batch: String, item: Int, deal: Int, note: Int) = "imp_dn_${batch}_${item}_${deal}_$note"

    private fun todoMutation(batch: String, item: Int, deal: Int, todo: Int) = "imp_td_${batch}_${item}_${deal}_$todo"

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
        // 商機底下的先收（待辦、往來），全部收完才收這次開的商機：同一個商機可能有兩列寫過。
        for (item in names.asReversed()) {
            val outcome = session.outcomes.getValue(item.id)
            if (outcome.wroteDeals) tally(item.name, undoEntries(session.batch, item, outcome) { keep(item.id, it) })
        }
        for (item in names.asReversed()) {
            val outcome = session.outcomes.getValue(item.id)
            for (record in outcome.deals.filter { it.created && it.notes.isEmpty() && it.todos.isEmpty() }) {
                val busy = session.outcomes.values.any { other ->
                    other.deals.any { it.dealId == record.dealId && (it.notes.isNotEmpty() || it.todos.isNotEmpty()) }
                }
                val result = if (busy) Undo.FAILED else undoDeal(session.batch, item, outcome.brandId, record)
                tally(item.name, result)
                if (result != Undo.FAILED) {
                    val now = session.outcomes.getValue(item.id)
                    keep(item.id, now.copy(deals = now.deals.filterNot { it.index == record.index }, done = false))
                }
            }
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
            if (outcome.createdBrand && outcome.contacts.isEmpty() && !outcome.wroteDeals) {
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

    /**
     * 收回這一家寫的待辦與往來。改過的留著（記下來、不再追）；斷網的下次再收。
     * 送出去卻沒收到回覆的，用同一個編號再送一次拿回它的編號，才收得到。
     */
    private suspend fun undoEntries(batch: String, item: ImportItem, start: ItemOutcome, keep: (ItemOutcome) -> Unit): Undo {
        val coordinator = deals ?: return Undo.FAILED
        var outcome = start
        var worst = Undo.DONE
        fun change(index: Int, transform: (DealRecord) -> DealRecord) {
            outcome = outcome.copy(deals = outcome.deals.map { if (it.index == index) transform(it) else it }, done = false)
            keep(outcome)
        }
        fun note(result: Undo) {
            if (result == Undo.FAILED || worst == Undo.DONE) worst = result
        }
        for (record in start.deals.asReversed()) {
            val dealId = record.dealId
            val deal = item.deals[record.index]
            for (entry in record.todos.asReversed()) {
                val result = attempt {
                    var id = entry.id
                    if (id.isEmpty() && entry.sent && dealId.isNotEmpty()) {
                        val todo = deal.todos[entry.index]
                        val mutation = todoMutation(batch, item.id, record.index, entry.index)
                        id = coordinator.createTodo(timeline.workspaceId, dealId, todo.text, todo.date, mutation).todoId
                    }
                    if (id.isNotEmpty()) coordinator.undoCreateTodo(id, removeDeal = false)
                }
                note(result)
                if (result != Undo.FAILED) change(record.index) { it.copy(todos = it.todos.filterNot { left -> left.index == entry.index }) }
            }
            for (entry in record.notes.asReversed()) {
                val result = attempt {
                    var id = entry.id
                    if (id.isEmpty() && entry.sent && dealId.isNotEmpty()) {
                        val written = deal.notes[entry.index]
                        val mutation = noteMutation(batch, item.id, record.index, entry.index)
                        id = timeline.addImportedNote(dealId, written.text, written.date, mutation)
                    }
                    if (id.isNotEmpty()) timeline.undoImportedNote(id)
                }
                note(result)
                if (result != Undo.FAILED) change(record.index) { it.copy(notes = it.notes.filterNot { left -> left.index == entry.index }) }
            }
        }
        return worst
    }

    private suspend fun undoDeal(batch: String, item: ImportItem, brandId: String, record: DealRecord): Undo {
        val coordinator = deals ?: return Undo.FAILED
        return attempt {
            var dealId = record.dealId
            if (dealId.isEmpty() && record.sent) {
                val stage = item.deals[record.index].stage
                val mutation = "imp_deal_${batch}_${item.id}_${record.index}"
                dealId = coordinator.createImportedDeal(timeline.workspaceId, brandId, record.name, stage, mutation).dealId
            }
            if (dealId.isNotEmpty()) coordinator.undoCreateDeal(dealId)
        }
    }

    /** 409＝之後動過了；404＝已經不在了。 */
    private suspend fun attempt(call: suspend () -> Unit): Undo = try {
        call()
        Undo.DONE
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: ApiException) {
        when (failure.status) {
            409 -> Undo.KEPT
            404 -> Undo.DONE
            else -> Undo.FAILED
        }
    } catch (_: Exception) {
        Undo.FAILED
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

    /** 票 #444：這次匯入完成的商機，組出遮蔽電話後的「近期有機會」分析請求；沒有任何商機就回 null。 */
    fun opportunityRequest(session: ImportSession): GenerateImportOpportunitiesRequest? {
        val mask = ImportMask()
        val candidates = session.draft.writable.flatMap { item ->
            val outcome = session.outcomes[item.id] ?: return@flatMap emptyList()
            if (!outcome.done || outcome.brandId.isBlank()) return@flatMap emptyList()
            val lines = item.sources.map(mask::mask).filter { it.isNotBlank() }
            if (lines.isEmpty()) return@flatMap emptyList()
            outcome.deals.filter { it.dealId.isNotBlank() }.map { record ->
                ImportOpportunityCandidate.newBuilder()
                    .setDealId(record.dealId)
                    .setBrandId(outcome.brandId)
                    .addAllSourceLines(lines)
                    .build()
            }
        }.distinctBy { it.dealId }
        if (candidates.isEmpty()) return null
        return GenerateImportOpportunitiesRequest.newBuilder()
            .setBatchId(session.batch)
            .setToday(today().toString())
            .addAllCandidates(candidates)
            .build()
    }

    private suspend fun undoBrand(brandId: String): Undo = attempt { catalog.undoCreate(brandId) }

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
