package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandImportContact
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.contact.Contact
import com.toptomcruise.missy.v2.data.contact.ContactDraft
import com.toptomcruise.missy.v2.data.contact.ContactMatcher
import com.toptomcruise.missy.v2.data.contact.ContactOrigin
import com.toptomcruise.missy.v2.data.contact.ContactRules
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.timeline.NOTE_MAX_CHARS
import java.text.Normalizer
import java.time.LocalDate
import java.util.Locale

/** 名單裡的一位聯絡人。電話三欄只留在手機；`emailHeld`＝Email 裡夾著號碼，不上傳。 */
data class ImportedContact(
    val name: String,
    val title: String = "",
    val email: String = "",
    val phone: String = "",
    val companyPhone: String = "",
    val extension: String = "",
    val emailHeld: Boolean = false,
)

enum class ImportKind { NEW, EXISTING, UNSURE }

/** 預覽清單的一家。`targets`＝看不懂時可以併入的名稱。 */
data class ImportItem(
    val id: Int,
    val name: String,
    val contacts: List<ImportedContact>,
    val note: String,
    val unsure: Boolean = false,
    val sheet: String = "",
    val kind: ImportKind = ImportKind.NEW,
    val brandId: String? = null,
    val targets: List<String> = emptyList(),
    val excluded: Boolean = false,
    /** 會拿掉、又沒放進任何電話欄的號碼：只在手機上給使用者看。 */
    val heldNumbers: List<String> = emptyList(),
    /** 票 #443：檔案寫到的商機、往來與待辦。 */
    val deals: List<ImportedDeal> = emptyList(),
    /** 這一家出自名單的哪幾列，原文（只在手機上）。 */
    val sources: List<String> = emptyList(),
) {
    /** 有東西沒帶上，預覽不能把這一家收起來。 */
    val leftBehind: Boolean get() = heldNumbers.isNotEmpty() || contacts.any { it.emailHeld }
}

/** 看不懂的一列，原樣給使用者看（只在手機上）。 */
data class UnclearRow(val row: Int, val sheet: String, val text: String)

data class ImportDraft(
    val items: List<ImportItem>,
    val unclear: List<UnclearRow>,
    /** 這些品牌在雲端已經有的商機。 */
    val known: List<KnownDeal> = emptyList(),
    /** 過期的待辦要不要留；null＝還沒回答。 */
    val keepOverdue: Boolean? = null,
)

/** 送雲端的版本：每一格與工作表名稱都換過代號。 */
fun maskRows(rows: List<SourceRow>, mask: ImportMask): List<SourceRow> =
    rows.map { row -> row.copy(sheet = mask.mask(row.sheet), cells = row.cells.map(mask::mask)) }

private fun squeezed(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKC).filterNot(Char::isWhitespace)

private fun within(value: String, row: SourceRow): Boolean {
    val wanted = squeezed(value)
    return wanted.isNotEmpty() && row.cells.any { wanted in squeezed(it) }
}

private val PHONE_EXTENSION = Regex("^(.*?)\\s*(?:分機|轉接|轉|[Ee][Xx][Tt]\\.?|#)\\s*(\\d{1,6})$")

private fun isMobile(number: String): Boolean {
    val digits = phoneDigits(number)
    return digits.length == 10 && digits.startsWith("09") || digits.length == 9 && digits.startsWith("9") || digits.startsWith("8869")
}

/** 兩支手機時第二支放公司電話欄：寧可欄位不準，不把號碼丟掉。 */
private fun ImportedContact.with(number: String): ImportedContact {
    val split = PHONE_EXTENSION.find(number)
    val bare = split?.groupValues?.get(1) ?: number
    val extension = split?.groupValues?.get(2).orEmpty()
    return when {
        phone.isEmpty() && isMobile(bare) -> copy(phone = number)
        companyPhone.isEmpty() -> copy(companyPhone = bare, extension = extension)
        phone.isEmpty() -> copy(phone = number)
        else -> this
    }
}

private fun ImportedContact.numbers() = listOf(phone, companyPhone).filter { it.isNotEmpty() }.map(::phoneDigits)

/** 號碼裡沒進任何聯絡人電話欄的那些。 */
private fun unplaced(numbers: List<String>, contacts: List<ImportedContact>): List<String> {
    val placed = contacts.flatMap { listOf(it.phone, it.companyPhone, it.companyPhone + it.extension) }.filter { it.isNotEmpty() }
    val digits = placed.map(::phoneDigits).toSet()
    val phones = placed.mapNotNull(ContactMatcher::normalizePhone).toSet()
    return numbers.filter { it.isNotEmpty() && phoneDigits(it) !in digits && ContactMatcher.normalizePhone(it) !in phones }
        .distinctBy(::phoneDigits)
}

/**
 * 使用者在預覽裡改完一家：夾電話的 Email、寫進文字欄的號碼在這裡就拿掉，
 * 畫面上看到的就是會寫出去的，沒帶上的列得出來。
 */
fun checkedEdit(before: ImportItem, after: ImportItem, today: LocalDate = LocalDate.now()): ImportItem {
    val contacts = after.contacts.map {
        val checked = it.copy(name = cloudSafe(it.name), title = cloudSafe(it.title))
        when {
            emailCarriesPhone(it.email) -> checked.copy(email = "", emailHeld = true)
            it.email.isNotEmpty() -> checked.copy(emailHeld = false)
            else -> checked
        }
    }
    val typed = listOf(after.name, after.note) + after.contacts.flatMap { listOf(it.name, it.title) } +
        after.deals.flatMap { deal -> listOf(deal.name) + (deal.notes + deal.todos).map { it.text } }
    return after.copy(
        deals = after.deals.map { it.writable(today) },
        name = cloudSafe(after.name),
        note = cloudSafe(after.note),
        contacts = contacts,
        heldNumbers = unplaced(before.heldNumbers + typed.flatMap(::numbersRemoved), contacts),
    )
}

/**
 * 雲端回覆對回原列。雲端已經核對過一次，手機再核一次：值要在那一列裡、代號要屬於那一列；
 * 之後把號碼換回來，要寫回雲端的字全部拿掉電話。
 */
fun readImport(
    response: BrandImportResponse,
    rows: List<SourceRow>,
    masked: List<SourceRow>,
    mask: ImportMask,
    today: LocalDate = LocalDate.now(),
): ImportDraft {
    val sent = masked.associateBy { it.row }
    val claimed = mutableSetOf<Int>()
    val items = mutableListOf<ImportItem>()

    fun verified(value: String, row: SourceRow) = if (within(value, row)) mask.unmask(value.trim()) else ""

    fun number(code: String, row: SourceRow): String {
        if (row.cells.none { code in it }) return ""
        val original = mask.unmask(code)
        return original.takeIf { phoneDigits(it).length >= 6 }.orEmpty()
    }

    fun person(entry: BrandImportContact, row: SourceRow): ImportedContact {
        val rawEmail = verified(entry.email, row)
        val held = emailCarriesPhone(rawEmail)
        val email = rawEmail.takeIf { !held && ContactRules.emailValid(it) }.orEmpty()
        var out = ImportedContact(cloudSafe(verified(entry.name, row)), cloudSafe(verified(entry.title, row)), email, emailHeld = held)
        for (code in entry.phonesList) number(code, row).takeIf { it.isNotEmpty() }?.let { out = out.with(it) }
        return out
    }

    for (company in response.companiesList) {
        val own = company.rowsList.mapNotNull { sent[it] }
        val source = own.firstOrNull { within(company.name, it) } ?: continue
        val name = cloudSafe(mask.unmask(company.name.trim()))
        if (name.isEmpty() || name.codePointCount(0, name.length) > BrandNameRules.MAX_CHARS) continue
        val contacts = company.contactsList.mapNotNull { entry ->
            val row = own.firstOrNull { it.row == entry.row } ?: return@mapNotNull null
            person(entry, row).takeIf { it != ImportedContact("") }
        }.distinct().toMutableList()
        val notes = company.notesList.mapNotNull { note ->
            own.firstOrNull { it.row == note.row }?.takeIf { within(note.text, it) }?.let { note.text }
        }

        /** 往來或待辦的一段：要在那一列裡；日期跟原列核對過。回「換回號碼的字」配日期。 */
        fun entry(sentEntry: BrandImportEntry, preferNearest: Boolean): ImportedEntry? {
            val row = own.firstOrNull { it.row == sentEntry.row } ?: return null
            if (!within(sentEntry.text, row)) return null
            val text = mask.unmask(sentEntry.text.trim())
            // 打成一串的日期（20261105）送出去是代號：換回原字再算。
            val cells = rows.first { it.row == row.row }.cells
            return ImportedEntry(text, entryDate(mask.unmask(sentEntry.date), text, cells, today, preferNearest))
        }
        val talks = company.dealsList.map { deal ->
            val row = own.firstOrNull { within(deal.name, it) }
            ImportedDeal(
                name = if (row == null) "" else mask.unmask(deal.name.trim()),
                stage = deal.stage.takeIf { it != DealStage.DEAL_STAGE_UNSPECIFIED }?.toPhase(),
                notes = deal.notesList.mapNotNull { entry(it, preferNearest = false) },
                todos = deal.todosList.mapNotNull { entry(it, preferNearest = true) },
            )
        }
        val dealTexts = talks.flatMap { deal -> listOf(deal.name) + (deal.notes + deal.todos).map { it.text } }
        // 模型指的電話，以及每一段會被拿掉號碼的字；最後沒進電話欄的要讓使用者看到。
        val mentioned = company.contactsList.flatMap { entry ->
            val row = own.firstOrNull { it.row == entry.row } ?: return@flatMap emptyList()
            entry.phonesList.map { number(it, row) } +
                listOf(entry.name, entry.title).flatMap { numbersRemoved(verified(it, row)) }
        } + (notes + company.name).flatMap { numbersRemoved(mask.unmask(it)) } + dealTexts.flatMap(::numbersRemoved)
        // 只寫在備註、往來、待辦裡的電話也不能丟：市話掛給第一位，手機號碼另存成還沒有名字的聯絡人。
        for (code in (notes + dealTexts.map(mask::mask)).flatMap { PHONE_CODE.findAll(it).map { match -> match.value } }) {
            val number = mask.unmask(code)
            if (number == code || contacts.any { phoneDigits(number.substringBefore("分機")) in it.numbers() }) continue
            val first = contacts.firstOrNull()
            if (first != null && first.companyPhone.isEmpty() && !isMobile(number)) contacts[0] = first.with(number)
            else contacts.add(ImportedContact("").with(number))
        }
        val writtenDeals = talks.map { it.writable(today) }
        // 打成一串的日期已經進了日期欄，不算沒帶上的號碼；未來往來清掉日期後要列出來。
        val dated = writtenDeals.flatMap { it.notes + it.todos }.mapTo(mutableSetOf()) { it.date }
        claimed += own.map { it.row }
        items += ImportItem(
            id = items.size,
            name = name,
            contacts = contacts,
            note = clipNote(notes.map { cloudSafe(mask.unmask(it)) }.filter { it.isNotEmpty() }.distinct().joinToString("\n")),
            unsure = company.unsure,
            sheet = rows.firstOrNull { it.row == source.row }?.sheet.orEmpty(),
            heldNumbers = unplaced(mentioned, contacts).filterNot { number -> importDate(number, today)?.let { "$it" in dated } == true },
            deals = writtenDeals,
            sources = own.map { row -> row.cells.filter(String::isNotEmpty).joinToString(" ") },
        )
    }
    val unclear = response.unclearRowsList.toSet() + response.companiesList.flatMap { it.rowsList }
    return ImportDraft(
        items,
        rows.filter { it.row in unclear && it.row !in claimed }.map { UnclearRow(it.row, it.sheet, it.cells.filter(String::isNotEmpty).joinToString(" ")) },
    )
}

private val PHONE_CODE = Regex("〔電話\\d+〕")

/** 要寫回雲端的樣子：拿掉電話；太長的待辦改記成往來，太長的往來拆成幾筆，不截掉字。 */
private fun ImportedDeal.writable(today: LocalDate): ImportedDeal {
    fun safe(entries: List<ImportedEntry>) = entries.map { it.copy(text = cloudSafe(it.text).trim()) }.filter { it.text.isNotEmpty() }
    val (long, short) = safe(todos).partition { it.text.codePointCount(0, it.text.length) > IMPORT_TODO_MAX_CHARS }
    // 往來是發生過的事：日期在未來的不照抄。
    val talks = safe(notes).map { if (it.date > today.toString()) it.copy(date = "") else it }
    return copy(
        name = clipDealName(cloudSafe(name)),
        notes = (talks + long.map { it.copy(date = "") }).flatMap { note -> noteChunks(note.text).map { note.copy(text = it) } },
        todos = short,
    )
}

internal const val IMPORT_TODO_MAX_CHARS = 120
internal const val IMPORT_DEAL_NAME_MAX_CHARS = 24

internal fun clipDealName(name: String): String =
    clipped(name.replace(Regex("\\p{Cntrl}+"), " ").trim(), IMPORT_DEAL_NAME_MAX_CHARS).trim()

private fun clipped(text: String, max: Int): String =
    if (text.codePointCount(0, text.length) <= max) text else text.substring(0, text.offsetByCodePoints(0, max))

private fun noteChunks(text: String): List<String> {
    val out = mutableListOf<String>()
    var rest = text
    while (rest.isNotEmpty()) {
        val head = clipNote(rest)
        out += head
        rest = rest.substring(head.length)
    }
    return out
}

/**
 * 看不懂的一列由使用者指定品牌：號碼留在手機另存成聯絡人，其餘的字當備註。
 * 這裡沒有模型看欄名，連成一串的八碼也當市話；使用者加入前看得到、改得掉。
 */
fun unclearItem(id: Int, name: String, row: UnclearRow): ImportItem {
    val mask = ImportMask()
    val phones = PHONE_CODE.findAll(mask.mask(row.text)).map { mask.unmask(it.value) }.toList()
    val removed = numbersRemoved(row.text)
    val landlines = removed.filter { isBareEightDigits(PHONE_EXTENSION.find(it)?.groupValues?.get(1) ?: it) }
    val contacts = (phones + landlines).map { ImportedContact("").with(it) }.distinct()
    return ImportItem(
        id,
        name.trim(),
        contacts,
        clipNote(cloudSafe(row.text)),
        sheet = row.sheet,
        heldNumbers = unplaced(removed, contacts),
    )
}

internal fun clipNote(note: String): String = clipped(note, NOTE_MAX_CHARS)

// ── 跟手機上已有的比 ──────────────────────────────────────────────────────

/** 一位名單聯絡人要做的事；null＝手機上已經有，沒有空欄位可補。 */
sealed interface ContactStep {
    val draft: ContactDraft

    data class Create(override val draft: ContactDraft) : ContactStep

    /** `filled`＝原本空白、這次補上的欄位名稱；復原只清這幾欄。 */
    data class Fill(val contact: Contact, override val draft: ContactDraft, val filled: List<String>) : ContactStep
}

/** 兩邊都有名字、而且誰也不包含誰：是兩個人。 */
private fun differentNames(a: String, b: String): Boolean {
    val (x, y) = a.trim() to b.trim()
    return x.isNotEmpty() && y.isNotEmpty() && !x.contains(y, ignoreCase = true) && !y.contains(x, ignoreCase = true)
}

/** 一個 Email 只能掛一位聯絡人：已經在別人身上就回空字串，新增不帶、補空欄位也不補。 */
private fun unclaimedEmail(email: String, contacts: List<Contact>, ownerId: String? = null): String {
    val keys = ContactMatcher.identityKeys(null, email)
    return email.takeIf { contacts.none { it.id != ownerId && ContactMatcher.identityKeys(null, it.email).any(keys::contains) } }.orEmpty()
}

/** 同一個人：手機相同；Email 相同且名字不衝突（共用信箱是兩個人）；同一個品牌裡同名；沒有名字的看同一支公司電話。 */
private fun samePerson(imported: ImportedContact, brandId: String?, contacts: List<Contact>): Contact? {
    val byPhone = ContactMatcher.identityKeys(imported.phone, null)
    contacts.firstOrNull { ContactMatcher.identityKeys(it.phone, null).any(byPhone::contains) }?.let { return it }
    val byEmail = ContactMatcher.identityKeys(null, imported.email)
    contacts.firstOrNull { !differentNames(imported.name, it.name) && ContactMatcher.identityKeys(null, it.email).any(byEmail::contains) }
        ?.let { return it }
    val inBrand = contacts.filter { brandId != null && brandId in it.brandIds }
    if (imported.name.isNotBlank()) return inBrand.firstOrNull { it.name.trim().equals(imported.name.trim(), ignoreCase = true) }
    val numbers = listOfNotNull(ContactMatcher.normalizePhone(imported.phone), ContactMatcher.normalizePhone(imported.companyPhone))
    return inBrand.firstOrNull {
        ContactMatcher.normalizePhone(it.phone) in numbers || ContactMatcher.normalizePhone(it.companyPhone) in numbers
    }
}

/** `brandId` 為 null＝品牌這次才要建，認得的人一定要掛上去。只補空欄位。 */
fun contactStep(imported: ImportedContact, brandId: String?, contacts: List<Contact>): ContactStep? {
    // 沒有姓名也沒有任何聯絡方式（只剩職稱、或 Email 是號碼被拿掉）：不是一位聯絡人，手機與雲端都不收。
    if (listOf(imported.name, imported.phone, imported.companyPhone, imported.email).all { it.isBlank() }) return null
    val brandIds = listOfNotNull(brandId)
    val known = samePerson(imported, brandId, contacts) ?: run {
        val email = unclaimedEmail(imported.email, contacts)
        val reachable = listOf(imported.phone, imported.companyPhone, email).any { it.isNotEmpty() }
        return ContactStep.Create(
            ContactDraft(
                name = imported.name,
                brandIds = brandIds,
                phone = imported.phone.ifEmpty { null },
                companyPhone = imported.companyPhone.ifEmpty { null },
                phoneExtension = imported.extension.ifEmpty { null },
                email = email.ifEmpty { null },
                title = imported.title.ifEmpty { null },
                origin = when {
                    !reachable -> ContactOrigin.CHAT
                    imported.name.isEmpty() -> ContactOrigin.PHONE_REMEMBER
                    else -> ContactOrigin.MANUAL
                },
            ),
        )
    }
    val filled = mutableListOf<String>()
    fun fill(field: String, current: String?, value: String): String? {
        if (!current.isNullOrBlank() || value.isEmpty()) return current
        filled += field
        return value
    }
    val samePhone = imported.phone.isNotEmpty() && ContactMatcher.normalizePhone(known.companyPhone) == ContactMatcher.normalizePhone(imported.phone)
    val sameCompanyPhone = imported.companyPhone.isNotEmpty() &&
        ContactMatcher.normalizePhone(known.phone) == ContactMatcher.normalizePhone(imported.companyPhone)
    val companyPhone = fill("companyPhone", known.companyPhone, if (sameCompanyPhone) "" else imported.companyPhone)
    val draft = ContactDraft(
        name = fill("name", known.name, imported.name).orEmpty(),
        brandIds = (known.brandIds + brandIds).distinct(),
        phone = fill("phone", known.phone, if (samePhone) "" else imported.phone),
        companyPhone = companyPhone,
        phoneExtension = if ("companyPhone" in filled) fill("phoneExtension", known.phoneExtension, imported.extension) else known.phoneExtension,
        lineName = known.lineName,
        email = fill("email", known.email, unclaimedEmail(imported.email, contacts, known.id)),
        company = known.company,
        title = fill("title", known.title, imported.title),
        taxId = known.taxId,
        origin = known.origin,
        cloudContactId = known.cloudContactId,
        cloudRevision = known.cloudRevision,
        cloudSyncProblem = known.cloudSyncProblem,
    )
    val joins = brandId == null || brandId !in known.brandIds
    return if (filled.isEmpty() && !joins) null else ContactStep.Fill(known, draft, filled)
}

/** 已經有的那一家還能補什麼。 */
data class Additions(val note: String, val contacts: Int, val notes: Int = 0, val todos: Int = 0, val deals: Int = 0) {
    val isEmpty: Boolean get() = note.isEmpty() && contacts == 0 && notes == 0 && todos == 0 && deals == 0
}

fun additionsOf(item: ImportItem, brands: List<Brand>, contacts: List<Contact>, planned: List<PlannedDeal> = emptyList()): Additions {
    val brand = brands.firstOrNull { it.brandId == item.brandId }
    val note = if (brand != null && brand.note.isBlank()) item.note else ""
    val written = planned.filterNot { it.target is DealTarget.NeedsPick }
    return Additions(
        note,
        item.contacts.count { contactStep(it, item.brandId, contacts) != null },
        notes = written.sumOf { it.notes.size },
        todos = written.sumOf { it.todos.size },
        deals = written.map { it.target }.filterIsInstance<DealTarget.New>().distinct().size,
    )
}

private val COMPANY_SUFFIX = Regex("(股份有限公司|有限公司|公司|企業社|商行|工作室)$")

private fun nameKey(name: String) =
    name.lowercase(Locale.ROOT).replace(Regex("[\\s\\p{P}]"), "").replace(COMPANY_SUFFIX, "")

internal fun looksAlike(a: String, b: String): Boolean {
    val (x, y) = nameKey(a) to nameKey(b)
    return x == y || minOf(x.length, y.length) >= 2 && (x in y || y in x)
}

/** 名字一樣＝同一家；只是像，除非電話或 Email 對得上又沒有新東西，否則讓使用者選。 */
fun matchImport(
    items: List<ImportItem>,
    brands: List<Brand>,
    contacts: List<Contact>,
    known: List<KnownDeal> = emptyList(),
    today: LocalDate = LocalDate.now(),
): List<ImportItem> {
    val before = mutableListOf<ImportItem>()
    for (item in items) before += match(item, before, brands, contacts) { planDeals(it, known, null, today) }
    return before
}

private fun match(
    item: ImportItem,
    earlier: List<ImportItem>,
    brands: List<Brand>,
    contacts: List<Contact>,
    plan: (ImportItem) -> List<PlannedDeal>,
): ImportItem {
    fun existing(brand: Brand) = item.copy(kind = ImportKind.EXISTING, brandId = brand.brandId, targets = emptyList())
    fun unsure(targets: List<String>) = item.copy(kind = ImportKind.UNSURE, brandId = null, targets = targets.distinct())
    val exact = brands.filter { BrandNameRules.sameName(it.displayName, item.name) }
    exact.singleOrNull()?.let { return existing(it) }
    if (exact.isNotEmpty()) return unsure(exact.map { it.displayName })
    val near = brands.filter { looksAlike(it.displayName, item.name) }
    if (near.isNotEmpty()) {
        val only = near.singleOrNull()
        if (only != null) {
            val candidate = existing(only)
            val keys = item.contacts.flatMap { ContactMatcher.identityKeys(it.phone, it.email) }.toSet()
            val proven = contacts.any { only.brandId in it.brandIds && ContactMatcher.identityKeys(it.phone, it.email).any(keys::contains) }
            if (proven && additionsOf(candidate, brands, contacts, plan(candidate)).isEmpty) return candidate
        }
        return unsure(near.map { it.displayName })
    }
    val alike = earlier.filter { looksAlike(it.name, item.name) || item.unsure && nameKey(it.name).take(2) == nameKey(item.name).take(2) }
    if (item.unsure || alike.isNotEmpty()) return unsure(alike.map { it.name })
    return item.copy(kind = ImportKind.NEW, brandId = null, targets = emptyList())
}
