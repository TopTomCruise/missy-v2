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
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide

/**
 * 票 #442 驗收「電話不出現在任何送出的請求」：名單每一個位置都塞電話，模型照抄整格
 * （最壞情況），使用者又在預覽裡打進去，整條寫入跑完後逐一檢查送出的每個字串。
 */
class BrandImportRunPropertyTest {
    private val clock = FixedClock(1_798_000_000_000)

    private class World(val vault: Vault, val api: FakeCloudApi, val run: BrandImportRun)

    private fun world(): World {
        val vault = Vault(testDatabase(), clock, { ZoneId.of("Asia/Taipei") })
        val api = FakeCloudApi()
        val catalog = BrandCatalog(vault, api)
        val contacts = ContactCloud(vault, api, "ws_test", clock, CoroutineScope(Dispatchers.Unconfined), { true }, { true }, { emptySet() })
        val run = BrandImportRun(vault, api, catalog, TimelineWrites(vault, api, catalog, "ws_test") { true }, contacts) { true }
        return World(vault, api, run)
    }

    /** 照抄：整格當名稱、姓名、職稱、Email、備註，代號全掛上去。 */
    private fun echo(request: BrandImportRequest): BrandImportResponse {
        val codes = Regex("〔電話\\d+〕")
        val companies = request.rowsList.filter { it.cellsCount == 5 }.map { row ->
            BrandImportCompany.newBuilder()
                .setName(row.getCells(0))
                .addRows(row.row)
                .addContacts(
                    BrandImportContact.newBuilder()
                        .setRow(row.row)
                        .setName(row.getCells(1))
                        .setTitle(row.getCells(2))
                        .setEmail(row.getCells(3))
                        .addAllPhones(row.cellsList.flatMap { cell -> codes.findAll(cell).map { it.value } }),
                )
                .addNotes(BrandImportNote.newBuilder().setRow(row.row).setText(row.getCells(4)))
                .build()
        }
        return BrandImportResponse.newBuilder().addAllCompanies(companies).build()
    }

    private fun sentStrings(api: FakeCloudApi): List<String> =
        api.importRequests.flatMap { request -> request.rowsList.flatMap { it.cellsList + it.sheet } } +
            api.importedBrandCalls.flatMap { listOf(it.displayName, it.note) } +
            api.brandCreateCalls.map { it.displayName } +
            api.contactCreateCalls.flatMap { listOf(it.request.name, it.request.title, it.request.email) } +
            api.contactUpdateCalls.flatMap { listOf(it.name, it.title, it.email) } +
            api.brandNoteCalls.map { it.note }

    private fun digits(text: String): String =
        Regex("〔(?:電話|號碼)\\d+〕").replace(text, "|").mapNotNull { char ->
            when {
                char.isDigit() -> Character.getNumericValue(char).toString()
                char == '|' -> "|"
                else -> null
            }
        }.joinToString("")

    data class Phone(val written: String, val core: String)

    @Provide
    fun phones(): Arbitrary<Phone> {
        val separators = Arbitraries.of("", " ", "-", ".", "/", "‧", "－", " - ")
        return Combinators.combine(Arbitraries.strings().numeric().ofLength(8), separators, Arbitraries.integers().between(0, 4))
            .`as` { d, s, form ->
                val written = when (form) {
                    0 -> "09${d.take(2)}$s${d.substring(2, 5)}$s${d.drop(5)}"
                    1 -> "+886${s}9${d.take(2)}$s${d.substring(2, 5)}$s${d.drop(5)}"
                    2 -> "02$s${d.take(4)}$s${d.drop(4)}"
                    3 -> "(07)$s${d.take(4)}$s${d.drop(4)} 分機 12"
                    else -> "9${d.take(2)}$s${d.substring(2, 5)}$s${d.drop(5)}"
                }
                Phone(written, d)
            }
    }

    @Property(tries = 60, seed = "442")
    fun `no phone leaves the phone, on a new brand or an existing one`(
        @ForAll("phones") phone: Phone,
        @ForAll existing: Boolean,
    ) = runBlocking {
        val p = phone.written
        val world = world()
        if (existing) world.api.seedBrand("brand_old", "山嵐茶行")
        world.api.importAnswer = ::echo
        val rows = listOf(
            SourceRow(1, "名單 $p", listOf("山嵐茶行 $p", "王經理（$p）", "店長 $p", "${p.filter { it.isDigit() }}@example.com", "公司電話 $p，週三送")),
            SourceRow(2, "名單 $p", listOf("這列看不懂 $p")),
        )
        val started = ImportSession("batch$existing", rows, rows.size, false).also(world.run::save)
        val analyzed = world.run.analyze(started)
        val ready = (analyzed as ImportAnalyzed.Ready).session
        // 使用者在預覽裡把電話打進名稱、姓名、職稱、Email、備註。
        val edited = ready.copy(
            draft = ready.draft.copy(
                items = ready.draft.items.map { item ->
                    item.copy(
                        name = if (existing) item.name else "${item.name} $p",
                        note = "${item.note} 手機 $p",
                        contacts = item.contacts.map { it.copy(name = "${it.name} $p", title = "副理 $p") },
                    )
                },
            ),
        )
        val applied = world.run.apply(edited)
        assertTrue(applied.outcomes.values.all { it.done }, "沒寫完：${applied.outcomes}")
        assertTrue(world.api.importRequests.isNotEmpty() && sentStrings(world.api).size > 10, "沒有抓到送出的字")
        for (sent in sentStrings(world.api)) assertTrue(phone.core !in digits(sent), "送出的字帶著號碼：$sent（原本 $p）")
        // 電話沒有丟：留在手機的聯絡人上。
        assertTrue(world.vault.allContacts().any { phone.core in digits(it.phone.orEmpty() + "|" + it.companyPhone.orEmpty()) }, "號碼不見了：$p")
    }
}
