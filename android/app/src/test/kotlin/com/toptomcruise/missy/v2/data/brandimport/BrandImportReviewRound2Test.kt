package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportContact
import com.toptomcruise.missy.v2.BrandImportNote
import com.toptomcruise.missy.v2.BrandImportRequest
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.brand.BrandCatalog
import com.toptomcruise.missy.v2.data.contact.ContactCloud
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.data.timeline.TimelineWrites
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/** 票 #442 複審：共用信箱的名單再匯入一次，以及看不懂的列裡的市話。 */
class BrandImportReviewRound2Test {
    private val codes = Regex("〔(?:電話|號碼)\\d+〕")
    private val clock = FixedClock(1_798_000_000_000)

    private class World(val vault: Vault, val api: FakeCloudApi, val run: BrandImportRun)

    private fun world(answer: (BrandImportRequest) -> BrandImportResponse): World {
        val vault = Vault(testDatabase(), clock, { ZoneId.of("Asia/Taipei") })
        val api = FakeCloudApi().also { it.importAnswer = answer }
        val catalog = BrandCatalog(vault, api)
        val contacts = ContactCloud(vault, api, "ws_test", clock, CoroutineScope(Dispatchers.Unconfined), { true }, { true }, { emptySet() })
        return World(vault, api, BrandImportRun(vault, api, catalog, TimelineWrites(vault, api, catalog, "ws_test") { true }, contacts) { true })
    }

    private fun World.import(vararg cells: List<String>) = runBlocking {
        val rows = cells.mapIndexed { index, row -> SourceRow(index + 1, "", row) }
        val started = ImportSession("batch", rows, rows.size, false).also(run::save)
        val applied = run.apply((run.analyze(started) as ImportAnalyzed.Ready).session)
        assertTrue(applied.outcomes.values.all { it.done }, "沒寫完：${applied.outcomes}")
    }

    private fun person(row: Int, name: String, email: String = "", phones: List<String> = emptyList()) =
        BrandImportContact.newBuilder().setRow(row).setName(name).setEmail(email).addAllPhones(phones).build()

    private fun one(name: String, rows: List<Int>, people: List<BrandImportContact>, notes: List<Pair<Int, String>> = emptyList()) =
        BrandImportResponse.newBuilder().addCompanies(
            BrandImportCompany.newBuilder().setName(name).addAllRows(rows).addAllContacts(people)
                .addAllNotes(notes.map { BrandImportNote.newBuilder().setRow(it.first).setText(it.second).build() }),
        ).build()

    private val shared = listOf(
        listOf("山霧美業", "陳老闆", "info@example.com", "0911-222-333"),
        listOf("山霧美業", "林經理", "info@example.com", "0922-333-444"),
    )

    private val sharedModel = { request: BrandImportRequest ->
        one(
            "山霧美業",
            listOf(1, 2),
            request.rowsList.map { row -> person(row.row, row.getCells(1), row.getCells(2), codes.findAll(row.getCells(3)).map { it.value }.toList()) },
        )
    }

    @Test
    fun `the same list with a shared mailbox adds nothing the second time`() {
        val world = world(sharedModel)
        world.import(*shared.toTypedArray())
        assertEquals(setOf("陳老闆", "林經理"), world.vault.allContacts().map { it.name }.toSet())
        val rows = shared.mapIndexed { index, row -> SourceRow(index + 1, "", row) }
        val again = ImportSession("again", rows, rows.size, false).also(world.run::save)
        val ready = runBlocking { world.run.analyze(again) as ImportAnalyzed.Ready }.session
        val item = ready.draft.items.single()
        assertEquals(ImportKind.EXISTING, item.kind)
        assertEquals(Additions("", 0), additionsOf(item, world.run.brands(), world.run.allContacts()))
    }

    @Test
    fun `a missing phone is filled even when the mailbox belongs to a colleague`() {
        val world = world(sharedModel)
        world.import(shared[0], shared[1].dropLast(1) + "")
        world.api.importAnswer = sharedModel
        val rows = shared.mapIndexed { index, row -> SourceRow(index + 1, "", row) }
        val again = ImportSession("again", rows, rows.size, false).also(world.run::save)
        runBlocking { world.run.apply((world.run.analyze(again) as ImportAnalyzed.Ready).session) }
        assertEquals("0922-333-444", world.vault.allContacts().single { it.name == "林經理" }.phone)
    }

    @Test
    fun `a landline in a row the user assigns by hand is not lost`() {
        val item = unclearItem(0, "雲朵童裝", UnclearRow(1, "", "周小姐 27123456 想要目錄"))
        val kept = item.contacts.flatMap { listOf(it.phone, it.companyPhone) }.joinToString() + item.note
        assertTrue("27123456" in kept, "號碼不見了：$item")
    }
}
