package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactCreateOutcome
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactEditResult
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.contact.ContactStore
import com.toptomcruise.missy.v2.data.contact.ContactWriteResult
import com.toptomcruise.missy.v2.data.contact.KnownBrand
import com.toptomcruise.missy.v2.data.contact.allowsBlankName
import com.toptomcruise.missy.v2.data.contact.cloudBase
import com.toptomcruise.missy.v2.data.contact.requiresContactMethod
import com.toptomcruise.missy.v2.data.state.saveContactEdit
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.localContactId
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * 點卡片上的字就改（票 #375）。寫入走聯絡人頁原本那一條（[MissyRepository.createContactOnline]、`contactCloud.edits`、
 * `contactCloud.deletes`），這裡只管「哪一欄正在打字、打了什麼、存成了沒」。
 */
internal class ContactCardController(
    private val repository: () -> MissyRepository?,
    private val store: () -> ContactStore?,
    private val knownBrands: () -> List<KnownBrand>,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
) : ContactCardActions {
    private class Edit(var before: String, var text: String) {
        var saving = false
        var error: String? = null
        var failed: String? = null
        var host: String? = null
        var job: Job? = null
    }

    private val edits = LinkedHashMap<Pair<String, ContactField>, Edit>()
    private val brandEdits = HashMap<String, ContactBrandEditView>()
    private val brandJobs = HashMap<String, Job>()
    private val expanded = mutableSetOf<String>()
    private var focused: Pair<String, ContactField>? = null
    private var restoredFor: MissyRepository? = null
    /** 同一時間只寫一欄：下一欄要讀到上一欄寫完的那一版。 */
    private val writing = Mutex()

    /** 換帳號整組清掉（打到一半的字跟著原帳號的手機資料走）。 */
    fun reset() {
        edits.clear()
        brandEdits.clear()
        brandJobs.clear()
        expanded.clear()
        focused = null
        restoredFor = null
    }

    /** 票 #419：查詢拿出的聯絡人手機沒有時，跟雲端重讀聯絡人。 */
    suspend fun fetch(data: MissyRepository): CloudRead = if (data.syncContacts()) CloudRead.DONE else CloudRead.FAILED

    /** 查詢拿出的那一位（雲端 id）；手機上還沒有回 null。 */
    fun cloudState(cloudId: String): ContactCardState? = repository()?.localContactId(cloudId)?.let(::state)

    /** 手機上這一位在雲端的編號；還沒上雲是 null。 */
    fun cloudId(contactId: String): String? = contact(contactId)?.cloudContactId

    fun contact(contactId: String): Contact? {
        val hidden = repository()?.contactCloud?.deletes?.hides(contactId) == true
        return if (hidden) null else store()?.contact(contactId)
    }

    fun state(contactId: String): ContactCardState? {
        restore()
        val contact = contact(contactId) ?: return null
        return ContactCardState(
            contactId = contactId,
            values = ContactField.entries.associateWith(contact::value),
            edits = edits.filterKeys { it.first == contactId }.map { (key, edit) ->
                key.second to ContactFieldEditView(edit.text, edit.saving, edit.error, focused == key, edit.host)
            }.toMap(),
            brandIds = contact.brandIds,
            knownBrands = knownBrands().map { KnownBrandView(it.id, it.name) },
            brandEdit = brandEdits[contactId],
            expanded = contactId in expanded,
        )
    }

    /** 有沒有打了還沒存成的字（正在存、存不成也算）。 */
    fun hasUnsaved(contactId: String): Boolean {
        restore()
        return contactId in brandEdits || edits.any { (key, edit) ->
            key.first == contactId && (edit.saving || edit.text.trim() != edit.before.trim())
        }
    }

    /** 試過、沒存成，字也沒再改。 */
    fun hasFailed(contactId: String): Boolean = brandEdits[contactId]?.error != null ||
        edits.any { (key, edit) -> key.first == contactId && !edit.saving && edit.failed == edit.text }

    /** 放棄這一位沒存的字。 */
    fun discard(contactId: String) {
        edits.entries.removeAll { it.key.first == contactId && !it.value.saving }
        if (brandEdits[contactId]?.saving != true) brandEdits.remove(contactId)
        if (focused?.first == contactId) focused = null
        persist()
        rebuild()
    }

    /** 要離開聯絡人頁：把打了的字都送出去，等它們有結果。 */
    suspend fun flush(contactId: String) {
        edits.keys.filter { it.first == contactId }.forEach { commit(it, asked = false) }
        val running = edits.filterKeys { it.first == contactId }.values.mapNotNull { it.job } + listOfNotNull(brandJobs[contactId])
        running.joinAll()
    }

    override fun edit(contactId: String, field: ContactField, host: String) {
        val contact = contact(contactId) ?: return
        val key = contactId to field
        // 上一欄還開著：等於離開它。
        focused?.takeIf { it != key }?.let { commit(it, asked = false) }
        edits.getOrPut(key) { contact.value(field).let { Edit(it, it) } }.host = host
        focused = key
        rebuild()
    }

    override fun type(contactId: String, field: ContactField, text: String) {
        val edit = edits[contactId to field] ?: return
        if (edit.saving) return
        edit.text = text
        edit.error = null
        persist()
        rebuild()
    }

    override fun leave(contactId: String, field: ContactField, host: String) {
        val key = contactId to field
        // 換到同一位的另一張卡上打：原本那張收起來不算離開。
        if (otherCard(edits[key]?.host, host)) return
        commit(key, asked = false)
    }

    override fun save(contactId: String, field: ContactField) = commit(contactId to field, asked = true)

    override fun cancel(contactId: String, field: ContactField) {
        val key = contactId to field
        if (edits[key]?.saving == true) return
        edits.remove(key)
        if (focused == key) focused = null
        persist()
        rebuild()
    }

    override fun toggleMore(contactId: String) {
        if (!expanded.remove(contactId)) expanded += contactId
        rebuild()
    }

    private fun commit(key: Pair<String, ContactField>, asked: Boolean) {
        val edit = edits[key] ?: return
        if (focused == key) focused = null
        if (edit.saving || (!asked && edit.failed == edit.text)) return
        val repo = repository() ?: return
        val contacts = store() ?: return
        if (edit.text.trim() == edit.before.trim()) {
            edits.remove(key)
            persist()
            rebuild()
            return
        }
        edit.saving = true
        edit.error = null
        rebuild()
        edit.job = launchBound {
            val problem = writing.withLock {
                guarded { write(repo, contacts, key.first, key.second, edit) }
            }
            if (repository() !== repo || edits[key] !== edit) return@launchBound
            if (problem == null) {
                edits.remove(key)
            } else {
                edit.saving = false
                edit.error = problem
                edit.failed = edit.text
            }
            persist()
            rebuild()
        }
    }

    /** null＝存好了；否則是要讓使用者看到的那句話，打的字留著。 */
    private suspend fun write(repo: MissyRepository, contacts: ContactStore, contactId: String, field: ContactField, edit: Edit): String? {
        var retried = false
        while (true) {
            val current = withContext(Dispatchers.IO) { contacts.contact(contactId) } ?: return GONE
            val now = current.value(field)
            val wanted = edit.text.trim()
            if (now.trim() == wanted) return null
            // 打開之後別處改過：先讓他看到，再按一次才蓋過去。
            if (now.trim() != edit.before.trim()) {
                edit.before = now
                return changedElsewhere(now)
            }
            problemWith(contacts, current, field, wanted)?.let { return it }
            val result = withContext(Dispatchers.IO) {
                repo.saveContactEdit(contactId, current.cloudBase(), current.toDraft().with(field, wanted), contacts::updateContact)
            }
            when (result) {
                is ContactEditResult.Written -> return written(repo, result.result)
                // 雲端現在的內容已經併進手機：這一欄沒被動到就用新版本再送一次。
                is ContactEditResult.Stale -> if (retried) return changedElsewhere(result.cloud.value(field)) else retried = true
                ContactEditResult.Gone -> return GONE
                is ContactEditResult.Failed -> return result.message.ifBlank { NOT_SAVED }
            }
        }
    }

    private fun written(repo: MissyRepository, result: ContactWriteResult): String? = when (result) {
        is ContactWriteResult.Saved -> {
            // 改得成代表使用者已經不打算刪它了。
            repo.contactCloud.deletes.dismiss(result.contact.id)
            null
        }
        is ContactWriteResult.Existing -> "這個 Email 或手機已有聯絡人「${result.contact.name}」。"
        else -> NOT_SAVED
    }

    private fun problemWith(contacts: ContactStore, current: Contact, field: ContactField, wanted: String): String? {
        val methods = listOf(ContactField.PHONE, ContactField.COMPANY_PHONE, ContactField.LINE_NAME, ContactField.EMAIL)
        return when {
            field == ContactField.NAME && wanted.isEmpty() && !current.origin.allowsBlankName -> "姓名要留著。"
            field == ContactField.NAME && wanted.length > MAX_NAME -> "姓名最多 $MAX_NAME 字。"
            field == ContactField.TITLE && wanted.length > MAX_TITLE -> "職稱最多 $MAX_TITLE 字。"
            field == ContactField.EMAIL && wanted.isNotEmpty() && !ContactRules.emailValid(wanted) -> "Email 格式不對。"
            field in methods && wanted.isEmpty() && current.origin.requiresContactMethod &&
                methods.all { it == field || current.value(it).isBlank() } -> "手機、LINE 名稱或 Email 至少留一項。"
            field == ContactField.PHONE || field == ContactField.EMAIL -> duplicate(
                contacts,
                phone = wanted.takeIf { field == ContactField.PHONE },
                email = wanted.takeIf { field == ContactField.EMAIL },
                except = current.id,
            )?.let { (other, reason) -> "這個${reason}已有聯絡人「${other.name}」。" }
            else -> null
        }
    }

    override fun setBrands(contactId: String, brandIds: List<String>, newNames: List<String>) {
        if (brandEdits[contactId]?.saving == true) return
        val repo = repository() ?: return
        val contacts = store() ?: return
        val before = contacts.contact(contactId) ?: return
        if (newNames.isEmpty() && brandIds.toSet() == before.brandIds.toSet()) {
            brandEdits.remove(contactId)
            rebuild()
            return
        }
        val wanted = ContactBrandEditView(brandIds, newNames, saving = true)
        brandEdits[contactId] = wanted
        rebuild()
        brandJobs[contactId] = launchBound {
            val problem = writing.withLock { guarded { writeBrands(repo, contacts, contactId, brandIds, newNames) } }
            if (repository() !== repo) return@launchBound
            if (problem == null) brandEdits.remove(contactId) else brandEdits[contactId] = wanted.copy(saving = false, error = problem)
            rebuild()
        }
    }

    private suspend fun writeBrands(
        repo: MissyRepository,
        contacts: ContactStore,
        contactId: String,
        brandIds: List<String>,
        newNames: List<String>,
    ): String? = withContext(Dispatchers.IO) {
        val created = newNames.map { name ->
            // 同一位、同一個名稱重試是同一個編號，不會多建一家。
            when (val result = repo.createBrand("brand_req_" + digest("$contactId\u0000$name"), name)) {
                is BrandCreateResult.Failed -> return@withContext result.message
                is BrandCreateResult.Created -> result.brand.brandId
            }
        }
        val all = (brandIds + created).distinct()
        if (all.isEmpty()) return@withContext "請至少選一個品牌。"
        val current = contacts.contact(contactId) ?: return@withContext GONE
        val draft = current.toDraft().copy(brandIds = all)
        when (val result = repo.saveContactEdit(contactId, current.cloudBase(), draft, contacts::updateContact)) {
            is ContactEditResult.Written -> written(repo, result.result)
            is ContactEditResult.Stale -> "這位聯絡人剛在別處改過，再按一次。"
            ContactEditResult.Gone -> GONE
            is ContactEditResult.Failed -> result.message.ifBlank { NOT_SAVED }
        }
    }

    override fun cancelBrands(contactId: String) {
        if (brandEdits[contactId]?.saving == true) return
        brandEdits.remove(contactId)
        rebuild()
    }

    /** 同一家底下同名的那幾位。 */
    fun sameName(brandId: String, name: String): List<Contact> {
        val wanted = nameKey(name)
        val deletes = repository()?.contactCloud?.deletes
        return store()?.contactsForBrand(brandId).orEmpty()
            .filter { deletes?.hides(it.id) != true && nameKey(it.name) == wanted }
    }

    /** 手機或 Email 已經是哪一位的；第二個值是「手機」或「Email」。 */
    fun duplicate(phone: String?, email: String?): Pair<Contact, String>? = store()?.let { duplicate(it, phone, email, except = null) }

    private fun duplicate(contacts: ContactStore, phone: String?, email: String?, except: String?): Pair<Contact, String>? {
        val wanted = ContactMatcher.identityKeys(phone, email)
        if (wanted.isEmpty()) return null
        val deletes = repository()?.contactCloud?.deletes
        val match = contacts.allContacts().firstOrNull { existing ->
            existing.id != except && deletes?.hides(existing.id) != true &&
                ContactMatcher.identityKeys(existing.phone, existing.email).any { it in wanted }
        } ?: return null
        val samePhone = ContactMatcher.normalizePhone(phone)?.let { it == ContactMatcher.normalizePhone(match.phone) } == true
        return match to if (samePhone) "手機" else "Email"
    }

    /** 對話建立走聯絡人頁新增的同一條：有姓名的先上雲，雲端收下才寫手機。 */
    suspend fun create(draft: ContactDraft, clientMutationId: String): ContactCreateOutcome {
        val repo = repository() ?: return ContactCreateOutcome.Abandoned
        val contacts = store() ?: return ContactCreateOutcome.Abandoned
        return withContext(Dispatchers.IO) { repo.createContactOnline(draft, clientMutationId, contacts::saveCloudCreatedContact) }
    }

    /** 收回剛建的那一位；回傳有沒有刪掉。 */
    suspend fun remove(contactId: String): Boolean {
        val repo = repository() ?: return false
        val contacts = store() ?: return false
        val contact = contacts.contact(contactId) ?: return true
        return withContext(Dispatchers.IO) {
            if (contact.cloudContactId == null) contacts.deleteContact(contactId) else repo.contactCloud.deletes.now(contact)
        }
    }

    private suspend fun guarded(block: suspend () -> String?): String? = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        NOT_SAVED
    }

    /** 打到一半 App 被關掉：重開讀回來，那一欄照樣開著、字還在。 */
    private fun restore() {
        val repo = repository() ?: return
        if (restoredFor === repo) return
        restoredFor = repo
        val saved = runCatching { JSONArray(repo.contactCloud.fieldDrafts.read() ?: return) }.getOrNull() ?: return
        for (index in 0 until saved.length()) {
            val item = saved.optJSONObject(index) ?: continue
            val field = ContactField.entries.firstOrNull { it.name == item.optString("field") } ?: continue
            val key = item.optString("id") to field
            edits.getOrPut(key) { Edit(item.optString("before"), item.optString("text")) }.host = item.optString("host").ifEmpty { null }
        }
    }

    private fun persist() {
        val repo = repository() ?: return
        val typed = edits.entries.filter { it.value.text.trim() != it.value.before.trim() }
        val json = JSONArray()
        typed.forEach { (key, edit) ->
            json.put(JSONObject().put("id", key.first).put("field", key.second.name).put("before", edit.before).put("text", edit.text).put("host", edit.host))
        }
        repo.contactCloud.fieldDrafts.write(json.toString().takeIf { typed.isNotEmpty() })
    }

    private companion object {
        /** 與雲端同一組上限（cloud/src/contacts.ts）。 */
        const val MAX_NAME = 80
        const val MAX_TITLE = 40
        const val GONE = "這位聯絡人已經刪掉了。"
        const val NOT_SAVED = "沒有存成，請再試一次。"

        fun changedElsewhere(now: String) =
            if (now.isBlank()) "剛在別處清空了。再按「完成」就用你打的。" else "剛在別處改成「$now」。再按「完成」就用你打的。"

        fun nameKey(name: String) = name.filterNot(Char::isWhitespace).lowercase()

        fun digest(text: String): String = MessageDigest.getInstance("SHA-256")
            .digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(32)
    }
}

internal fun Contact.value(field: ContactField): String = when (field) {
    ContactField.NAME -> name
    ContactField.PHONE -> phone.orEmpty()
    ContactField.LINE_NAME -> lineName.orEmpty()
    ContactField.EMAIL -> email.orEmpty()
    ContactField.COMPANY -> company.orEmpty()
    ContactField.TITLE -> title.orEmpty()
    ContactField.COMPANY_PHONE -> companyPhone.orEmpty()
    ContactField.EXTENSION -> phoneExtension.orEmpty()
    ContactField.TAX_ID -> taxId.orEmpty()
}

private fun Contact.toDraft() = ContactDraft(
    name = name, brandIds = brandIds, phone = phone, companyPhone = companyPhone, phoneExtension = phoneExtension,
    lineName = lineName, email = email, company = company, title = title, taxId = taxId, origin = origin,
)

private fun ContactDraft.with(field: ContactField, value: String): ContactDraft = when (field) {
    ContactField.NAME -> copy(name = value)
    ContactField.PHONE -> copy(phone = value.ifEmpty { null })
    ContactField.LINE_NAME -> copy(lineName = value.ifEmpty { null })
    ContactField.EMAIL -> copy(email = value.ifEmpty { null })
    ContactField.COMPANY -> copy(company = value.ifEmpty { null })
    ContactField.TITLE -> copy(title = value.ifEmpty { null })
    ContactField.COMPANY_PHONE -> copy(companyPhone = value.ifEmpty { null })
    ContactField.EXTENSION -> copy(phoneExtension = value.ifEmpty { null })
    ContactField.TAX_ID -> copy(taxId = value.ifEmpty { null })
}

/** 這一位現在的全部內容；建立當下記一份，跟現在不一樣就代表人改過了。 */
internal fun Contact.fingerprint(): String = JSONObject()
    .put("brands", JSONArray(brandIds.sorted()))
    .apply { ContactField.entries.forEach { put(it.name, value(it)) } }
    .toString()
