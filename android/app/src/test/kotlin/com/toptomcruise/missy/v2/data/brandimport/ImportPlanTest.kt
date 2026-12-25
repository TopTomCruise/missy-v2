package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.Brand
import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportContact
import com.toptomcruise.missy.v2.BrandImportNote
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.data.contact.Contact
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** 票 #442：雲端的整理結果對回原列，再和手機上已有的品牌、聯絡人比：要加入、已經有了、看不懂。 */
class ImportPlanTest {
    private fun rows(vararg cells: List<String>) = cells.mapIndexed { i, row -> SourceRow(i + 1, "", row) }

    private fun brand(id: String, name: String, note: String = "") =
        Brand.newBuilder().setBrandId(id).setDisplayName(name).setNote(note).setRevision(1).build()

    private fun contact(
        name: String,
        brandId: String,
        phone: String? = null,
        email: String? = null,
        title: String? = null,
        companyPhone: String? = null,
        phoneName: String = name,
    ) = Contact(id = "ct_$phoneName", name = name, brandIds = listOf(brandId), phone = phone, email = email, title = title, companyPhone = companyPhone)

    private fun company(name: String, rows: List<Int>, vararg contacts: BrandImportContact, notes: List<Pair<Int, String>> = emptyList(), unsure: Boolean = false) =
        BrandImportCompany.newBuilder()
            .setName(name)
            .addAllRows(rows)
            .addAllContacts(contacts.toList())
            .addAllNotes(notes.map { BrandImportNote.newBuilder().setRow(it.first).setText(it.second).build() })
            .setUnsure(unsure)
            .build()

    private fun person(row: Int, name: String = "", title: String = "", email: String = "", vararg phones: String) =
        BrandImportContact.newBuilder().setRow(row).setName(name).setTitle(title).setEmail(email).addAllPhones(phones.toList()).build()

    private fun response(vararg companies: BrandImportCompany, unclear: List<Int> = emptyList()) =
        BrandImportResponse.newBuilder().addAllCompanies(companies.toList()).addAllUnclearRows(unclear).build()

    private fun read(rows: List<SourceRow>, answer: (List<SourceRow>) -> BrandImportResponse): ImportDraft {
        val mask = ImportMask()
        val masked = maskRows(rows, mask)
        return readImport(answer(masked), rows, masked, mask)
    }

    @Test
    fun `phones come back on the phone, mobiles and landlines in their own fields`() {
        val draft = read(rows(listOf("山嵐茶行", "陳怡君", "0912-345-678", "(02)2712-3456 分機 12"))) {
            response(company("山嵐茶行", listOf(1), person(1, "陳怡君", phones = arrayOf("〔電話1〕", "〔電話2〕"))))
        }
        val person = draft.items.single().contacts.single()
        assertEquals("0912-345-678", person.phone)
        assertEquals("(02)2712-3456", person.companyPhone)
        assertEquals("12", person.extension)
    }

    @Test
    fun `a value the model made up or a code from another row is dropped on the device too`() {
        val draft = read(rows(listOf("山嵐茶行", "陳怡君"), listOf("晨光烘焙", "0912345678"))) {
            response(company("山嵐茶行", listOf(1), person(1, "陳怡君", "董事長", "fake@example.com", "〔電話1〕")))
        }
        val person = draft.items.single().contacts.single()
        assertEquals(ImportedContact("陳怡君"), person)
    }

    @Test
    fun `nothing that goes back to the cloud carries a phone`() {
        val draft = read(rows(listOf("山嵐茶行 0912345678", "王經理（0933-222-111）", "0912345678@example.com", "公司電話 02-2712-3456，週三送"))) {
            val cells = it[0].cells
            response(
                company(cells[0], listOf(1), person(1, cells[1], email = cells[2]), notes = listOf(1 to cells[3])),
            )
        }
        val item = draft.items.single()
        assertEquals("山嵐茶行", item.name)
        assertEquals("王經理", item.contacts.first().name)
        assertEquals("", item.contacts.first().email)
        assertTrue(item.contacts.first().emailHeld)
        assertEquals("公司電話，週三送", item.note)
        // 備註裡的市話掛到第一位沒有公司電話的聯絡人，只留手機。
        assertEquals("02-2712-3456", item.contacts.first().companyPhone)
    }

    @Test
    fun `a mobile found only in a note stays on the phone as a nameless contact`() {
        val draft = read(rows(listOf("山嵐茶行", "陳怡君", "助理 0933222111"))) {
            response(company("山嵐茶行", listOf(1), person(1, "陳怡君"), notes = listOf(1 to it[0].cells[2])))
        }
        val contacts = draft.items.single().contacts
        assertEquals("", contacts[1].name)
        assertEquals("0933222111", contacts[1].phone)
        assertEquals("助理", draft.items.single().note)
    }

    @Test
    fun `rows nobody claimed are shown as they were written`() {
        val draft = read(rows(listOf("山嵐茶行"), listOf("記得買電池", "0912345678"))) {
            response(company("山嵐茶行", listOf(1)), unclear = listOf(2))
        }
        assertEquals(listOf(UnclearRow(2, "", "記得買電池 0912345678")), draft.unclear)
    }

    private fun item(name: String, vararg contacts: ImportedContact, note: String = "", unsure: Boolean = false, id: Int = 0) =
        ImportItem(id = id, name = name, contacts = contacts.toList(), note = note, unsure = unsure)

    @Test
    fun `same name is the same brand, the same list again adds nothing`() {
        val brands = listOf(brand("b1", "Mango Studio", note = "舊備註"))
        val saved = listOf(contact("陳怡君", "b1", phone = "0912345678"), contact("", "b1", companyPhone = "02-27123456", phoneName = "nameless"))
        val matched = matchImport(
            listOf(item("mango studio", ImportedContact("陳怡君", phone = "0912-345-678"), ImportedContact("", companyPhone = "(02)2712-3456"), note = "新備註")),
            brands,
            saved,
        ).single()
        assertEquals(ImportKind.EXISTING, matched.kind)
        assertEquals("b1", matched.brandId)
        assertTrue(additionsOf(matched, brands, saved).isEmpty)
    }

    @Test
    fun `only blank fields are filled, what the user typed stays`() {
        val brands = listOf(brand("b1", "山嵐茶行", note = "我自己寫的"))
        val saved = listOf(contact("陳怡君", "b1", phone = "0912345678", title = "老闆娘"))
        val imported = ImportedContact("陳小姐", title = "經理", email = "amy@example.com", phone = "0912345678", companyPhone = "02-27123456")
        val step = contactStep(imported, "b1", saved) as ContactStep.Fill
        assertEquals("陳怡君", step.draft.name)
        assertEquals("老闆娘", step.draft.title)
        assertEquals("amy@example.com", step.draft.email)
        assertEquals("02-27123456", step.draft.companyPhone)
        assertEquals("0912345678", step.draft.phone)
        val matched = matchImport(listOf(item("山嵐茶行", imported, note = "匯入備註")), brands, saved).single()
        val additions = additionsOf(matched, brands, saved)
        assertEquals("", additions.note)
        assertEquals(1, additions.contacts)
    }

    @Test
    fun `a name that only looks alike is left for the user to choose`() {
        val brands = listOf(brand("b1", "山嵐茶行"))
        val matched = matchImport(listOf(item("山嵐茶行股份有限公司", ImportedContact("林美華"))), brands, emptyList()).single()
        assertEquals(ImportKind.UNSURE, matched.kind)
        assertEquals(listOf("山嵐茶行"), matched.targets)
    }

    @Test
    fun `a row the model could not tell apart is left to the user`() {
        val matched = matchImport(
            listOf(item("山嵐茶行", unsure = false, id = 0), item("山嵐茶業", unsure = true, id = 1)),
            emptyList(),
            emptyList(),
        )
        assertEquals(listOf(ImportKind.NEW, ImportKind.UNSURE), matched.map { it.kind })
    }

    @Test
    fun `a contact known by phone joins the brand instead of being made twice`() {
        val saved = listOf(contact("陳怡君", "b0", phone = "0912345678"))
        val step = contactStep(ImportedContact("Amy", phone = "0912345678"), null, saved) as ContactStep.Fill
        assertEquals("ct_陳怡君", step.contact.id)
        assertNull(contactStep(ImportedContact(""), "b0", saved))
    }
}
