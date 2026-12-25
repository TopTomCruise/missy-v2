package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportContact
import com.toptomcruise.missy.v2.BrandImportDeal
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.DealFakeCloud
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.deal.DealCoordinator
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** 票 #443：商機、往來、待辦寫到雲端、斷線接著做、整批復原——正式的寫入路徑，假雲端照雲端規則。 */
class BrandImportDealsRunTest {
    private val clock = FixedClock(1_798_000_000_000)
    private val today = LocalDate.of(2026, 12, 25)
    private val vault = Vault(testDatabase(), clock, { ZoneId.of("Asia/Taipei") })
    private val api = DealFakeCloud()
    private val catalog = BrandCatalog(vault, api)
    private val contacts = ContactCloud(vault, api, "ws_test", clock, CoroutineScope(Dispatchers.Unconfined), { true }, { true }, { emptySet() })
    private val run = BrandImportRun(
        vault, api, catalog, TimelineWrites(vault, api, catalog, "ws_test") { true }, contacts,
        DealCoordinator(vault, api, clock), { today },
    ) { true }

    private val cells = listOf("山霧美業", "禮盒案 議價", "11/28 拜訪過；12/3 寄了報價", "寄樣品 1/5")

    private fun entry(text: String, date: String) = BrandImportEntry.newBuilder().setRow(1).setText(text).setDate(date)

    private fun gift() = BrandImportDeal.newBuilder().setName("禮盒案").setStage(DealStage.DEAL_STAGE_NEGOTIATION)
        .addNotes(entry("11/28 拜訪過", "11/28"))
        .addNotes(entry("12/3 寄了報價", "12/3"))
        .addTodos(entry("寄樣品", "1/5"))

    private fun analyzed(deal: BrandImportDeal.Builder = gift()): ImportSession = runBlocking {
        api.base.importAnswer = {
            BrandImportResponse.newBuilder().addCompanies(BrandImportCompany.newBuilder().setName("山霧美業").addRows(1).addDeals(deal)).build()
        }
        val started = ImportSession("batch", listOf(SourceRow(1, "", cells)), 1, false).also(run::save)
        (run.analyze(started) as ImportAnalyzed.Ready).session
    }

    private fun apply(session: ImportSession) = runBlocking { run.apply(session) }

    private fun ImportSession.states() = outcomes.values.map { it.done to it.message }

    private fun brandId() = api.base.brands.keys.single()

    @Test
    fun `a new brand gets the deal at its written stage with the conversations and the todo`() {
        assertEquals(listOf(true to ""), apply(analyzed()).states())

        val deal = api.deals.values.single()
        assertEquals(Triple("禮盒案", brandId(), DealStage.DEAL_STAGE_NEGOTIATION), Triple(deal.shortName, deal.brandId, deal.stage))
        assertEquals(
            listOf(Triple("11/28 拜訪過", "2026-11-28", true), Triple("12/3 寄了報價", "2026-12-03", true)),
            api.notesOf(deal.dealId).map { Triple(it.text, it.occurredOn, it.imported) },
        )
        assertEquals(listOf("寄樣品" to "2027-01-05"), api.liveTodos(deal.dealId).map { it.text to it.due.dueDate })
    }

    @Test
    fun `two rows for the same new brand share one deal and write the shared conversation once`() {
        val other = listOf("山霧美業", "禮盒案", "11/28 拜訪過；12/10 打了電話")
        api.base.importAnswer = {
            fun company(row: Int, deal: BrandImportDeal.Builder) = BrandImportCompany.newBuilder().setName("山霧美業").addRows(row).addDeals(deal)
            BrandImportResponse.newBuilder()
                .addCompanies(company(1, gift()))
                .addCompanies(
                    company(
                        2,
                        BrandImportDeal.newBuilder().setName("禮盒案")
                            .addNotes(entry("11/28 拜訪過", "11/28").setRow(2))
                            .addNotes(entry("12/10 打了電話", "12/10").setRow(2)),
                    ),
                )
                .build()
        }
        val started = ImportSession("batch", listOf(SourceRow(1, "", cells), SourceRow(2, "", other)), 2, false).also(run::save)

        val preview = runBlocking { (run.analyze(started) as ImportAnalyzed.Ready).session }
        // 同名的第二列要使用者在預覽裡按併到第一家（控制器的 merge 就是這樣改）。
        assertEquals(listOf(ImportKind.NEW, ImportKind.UNSURE), preview.draft.items.map { it.kind })
        val merged = preview.draft.items.map { it.copy(kind = ImportKind.NEW, unsure = false, targets = emptyList()) }

        val done = apply(preview.copy(draft = preview.draft.copy(items = merged)))

        assertEquals(listOf(true to "", true to ""), done.states())
        assertEquals(1, api.base.brands.size)
        assertEquals(
            listOf("11/28 拜訪過", "12/3 寄了報價", "12/10 打了電話"),
            api.notesOf(api.deals.keys.single()).map { it.text },
        )
    }

    @Test
    fun `an existing deal keeps its stage and only gets what it does not have`() {
        val brand = api.base.seedBrand("brand_mist", "山霧美業")
        api.seedDeal("deal_old", brand.brandId, "禮盒案", DealStage.DEAL_STAGE_PROPOSAL)
        runBlocking { api.createDealNote("deal_old", """{"mutation":{"clientMutationId":"mine"},"text":"11/28 拜訪過","occurredOn":"2026-11-28"}""") }

        assertEquals(listOf(true to ""), apply(analyzed()).states())

        assertEquals(listOf("deal_old"), api.deals.keys.toList())
        assertEquals(DealStage.DEAL_STAGE_PROPOSAL, api.deals.getValue("deal_old").stage)
        assertEquals(listOf("11/28 拜訪過", "12/3 寄了報價"), api.notesOf("deal_old").map { it.text })
    }

    @Test
    fun `a lost reply is resumed without a second copy, and undo still finds it`() {
        val session = analyzed()
        api.loseReplyOnce = true
        val first = apply(session)
        assertEquals(listOf(false), first.outcomes.values.map { it.done })

        val second = apply(first)

        assertEquals(listOf(true to ""), second.states())
        assertEquals(1, api.deals.size)
        assertEquals(2, api.notes.size)
        assertEquals(1, api.todos.size)
        val undone = runBlocking { run.undo(second) }
        assertEquals(emptyList<String>() to emptyList(), undone.kept to undone.failed)
        assertEquals(Triple(0, 0, 0), Triple(api.deals.size, api.notes.size, api.liveTodos("deal_1_made").size))
        assertEquals(0, api.base.brands.size)
    }

    @Test
    fun `undo right after a lost reply takes back the entry the phone never heard about`() {
        api.loseReplyOnce = true
        val first = apply(analyzed())

        val undone = runBlocking { run.undo(first) }

        assertEquals(emptyList<String>() to emptyList(), undone.kept to undone.failed)
        assertEquals(Triple(0, 0, 0), Triple(api.deals.size, api.notes.size, api.todos.values.count { it.revision == 1L }))
        assertEquals(0, api.base.brands.size)
    }

    @Test
    fun `undo keeps what the user changed afterwards and says so`() {
        val done = apply(analyzed())
        val changed = api.notes.keys.first()
        runBlocking { api.editDealNote(changed, """{"text":"改過的","occurredOn":"2026-11-28"}""") }

        val undone = runBlocking { run.undo(done) }

        assertEquals(listOf("山霧美業"), undone.kept)
        assertEquals(emptyList(), undone.failed)
        assertEquals(listOf("改過的"), api.notes.values.map { it.text })
        assertEquals(1, api.deals.size)
        assertEquals(1, api.base.brands.size)
    }

    @Test
    fun `undo never touches the deal or the notes that were there before`() {
        val brand = api.base.seedBrand("brand_mist", "山霧美業")
        api.seedDeal("deal_old", brand.brandId, "禮盒案")
        runBlocking { api.createDealNote("deal_old", """{"mutation":{"clientMutationId":"mine"},"text":"我自己記的","occurredOn":"2026-11-01"}""") }
        val done = apply(analyzed())

        val undone = runBlocking { run.undo(done) }

        assertEquals(emptyList<String>() to emptyList(), undone.kept to undone.failed)
        assertEquals(listOf("我自己記的"), api.notes.values.map { it.text })
        assertEquals(listOf("deal_old"), api.deals.keys.toList())
        assertEquals(emptyList(), api.liveTodos("deal_old"))
    }

    @Test
    fun `what the cloud did not take is not counted as done`() {
        api.refuseTodos = true
        val first = apply(analyzed())
        assertEquals(listOf(false to "雲端沒有收下這件待辦"), first.states())

        api.refuseTodos = false
        val second = apply(first)

        assertEquals(listOf(true to ""), second.states())
        assertEquals(Triple(1, 2, 1), Triple(api.deals.size, api.notes.size, api.todos.size))
    }

    @Test
    fun `a session saved halfway reads back the same`() {
        api.loseReplyOnce = true
        val first = apply(analyzed())

        assertEquals(first, run.session())
    }

    /** 票 #442 第三輪審查的建議：沒有姓名與聯絡方式的不是聯絡人。 */
    @Test
    fun `a contact left with only a title does not block the brand`() {
        api.base.importAnswer = {
            BrandImportResponse.newBuilder().addCompanies(
                BrandImportCompany.newBuilder().setName("山霧美業").addRows(1)
                    .addContacts(BrandImportContact.newBuilder().setRow(1).setTitle("店長").setEmail(it.getRows(0).getCells(2))),
            ).build()
        }
        val rows = listOf(SourceRow(1, "", listOf("山霧美業", "店長", "0912345678@example.com")))
        val started = ImportSession("batch", rows, 1, false).also(run::save)

        val done = apply(apply(runBlocking { (run.analyze(started) as ImportAnalyzed.Ready).session }))

        assertEquals(listOf(true to ""), done.states())
    }
}
