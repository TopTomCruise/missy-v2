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

/** 票 #442 審查：從讀到的列走到手機上存下的聯絡人，號碼與人不能錯位。 */
class BrandImportReviewTest {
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

    @Test
    fun `a landline and a mobile written side by side are two numbers`() {
        val world = world { request ->
            val cell = request.getRows(0).getCells(0)
            one("泓宇餐飲", listOf(1), listOf(person(1, "林經理", phones = codes.findAll(cell).map { it.value }.toList())))
        }
        world.import(listOf("泓宇餐飲 林經理 02-2712-3456 0912-345-678"))
        val saved = world.vault.allContacts().single()
        assertEquals("0912-345-678" to "02-2712-3456", saved.phone to saved.companyPhone)
    }

    @Test
    fun `a count written after a landline is not part of the number`() {
        val world = world { request ->
            val cell = request.getRows(0).getCells(0)
            one("晴禾選品", listOf(1), listOf(person(1, "林經理", phones = codes.findAll(cell).map { it.value }.toList())))
        }
        world.import(listOf("晴禾選品 林經理 02-2712-3456 3家分店"))
        assertEquals("02-2712-3456", world.vault.allContacts().single().companyPhone)
    }

    /** 模型照提示詞把統編、日期放進備註，電話欄才放 phones。 */
    private fun columnIntoNotes(cell: String): String? {
        val world = world { request ->
            val row = request.getRows(1)
            one(
                "晴禾選品",
                listOf(2),
                listOf(person(2, "林經理", phones = codes.findAll(row.getCells(3)).map { it.value }.toList())),
                notes = listOf(2 to row.getCells(1)),
            )
        }
        world.import(listOf("公司", "欄位", "聯絡人", "電話"), listOf("晴禾選品", cell, "林經理", "0912-345-678"))
        val saved = world.vault.allContacts()
        assertEquals(listOf("0912-345-678"), saved.map { it.phone })
        return saved.single().companyPhone
    }

    @Test
    fun `a tax id column does not become the company phone`() {
        assertEquals(null, columnIntoNotes("27123456"))
    }

    @Test
    fun `a compact date column does not become the company phone`() {
        assertEquals(null, columnIntoNotes("20261103"))
    }

    @Test
    fun `two people sharing a mailbox stay two people with their own phones`() {
        val world = world { request ->
            one(
                "山霧美業",
                listOf(1, 2),
                request.rowsList.map { row -> person(row.row, row.getCells(1), row.getCells(2), codes.findAll(row.getCells(3)).map { it.value }.toList()) },
            )
        }
        world.import(
            listOf("山霧美業", "陳老闆", "info@example.com", ""),
            listOf("山霧美業", "林經理", "info@example.com", "0922-333-444"),
        )
        val saved = world.vault.allContacts().associate { it.name to it.phone }
        assertEquals(mapOf("陳老闆" to null, "林經理" to "0922-333-444"), saved)
    }

    @Test
    fun `an email with a birthday in it is kept`() {
        val world = world { request ->
            one("山霧美業", listOf(1), listOf(person(1, "王小姐", request.getRows(0).getCells(2))))
        }
        world.import(listOf("山霧美業", "王小姐", "wang19850312@example.com"))
        assertEquals("wang19850312@example.com", world.vault.allContacts().single().email)
    }
}
