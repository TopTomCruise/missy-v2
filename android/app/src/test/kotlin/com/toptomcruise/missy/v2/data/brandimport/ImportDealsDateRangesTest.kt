package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportDeal
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportResponse
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.junit.jupiter.api.Test

/** 票 #443 複審：寫了年份的檔期不是電話；內容提到別的日期時，寫在它前後的日期不能不見；檔期旁的電話一支都不能漏。 */
class ImportDealsDateRangesTest {
    private val today = LocalDate.of(2026, 12, 25)

    private fun entry(text: String, date: String) = BrandImportEntry.newBuilder().setRow(1).setText(text).setDate(date)

    private fun read(cell: String, deal: (String) -> BrandImportDeal.Builder): ImportItem {
        val rows = listOf(SourceRow(1, "", listOf("山霧美業", cell)))
        val mask = ImportMask()
        val masked = maskRows(rows, mask)
        val response = BrandImportResponse.newBuilder()
            .addCompanies(BrandImportCompany.newBuilder().setName("山霧美業").addRows(1).addDeals(deal(masked.single().cells[1])))
            .build()
        return readImport(response, rows, masked, mask, today).items.single()
    }

    private fun keepsRange(cell: String) {
        val item = read(cell) { BrandImportDeal.newBuilder().addNotes(entry(it, "")) }
        assertEquals(cell, item.deals.single().notes.single().text)
        assertEquals(emptyList(), item.heldNumbers)
    }

    @Test
    fun `a range with the year on both dates is not taken out as a phone number`() = keepsRange("檔期 2026/11/28-2026/12/3 快閃")

    @Test
    fun `a range with the year on the first date is not taken out as a phone number`() = keepsRange("檔期 2026/11/28-12/3 快閃")

    @Test
    fun `a range within one month is not taken out as a phone number`() =
        assertEquals("檔期 2026/12/5-7 快閃", cloudSafe("檔期 2026/12/5-7 快閃"))

    @Test
    fun `the date written before a conversation counts even when the text mentions another date`() {
        val item = read("11/28 寄了報價，約 12/5 再聊；12/6 回電") {
            BrandImportDeal.newBuilder().addNotes(entry("寄了報價，約 12/5 再聊", "11/28")).addNotes(entry("回電", "12/6"))
        }
        assertEquals(
            listOf(ImportedEntry("寄了報價，約 12/5 再聊", "2026-11-28"), ImportedEntry("回電", "2026-12-06")),
            item.deals.single().notes,
        )
    }

    @Test
    fun `the deadline written after a todo counts even when the text mentions another date`() {
        val item = read("寄 12/5 說好的樣品 12/30前") {
            BrandImportDeal.newBuilder().addTodos(entry("寄 12/5 說好的樣品", "12/30前"))
        }
        assertEquals(listOf(ImportedEntry("寄 12/5 說好的樣品", "2026-12-30")), item.deals.single().todos)
    }

    @Test
    fun `a future compact date cleared from a conversation is reported as left out`() {
        val item = read("20270105 約好碰面") {
            BrandImportDeal.newBuilder().addNotes(entry(it, it.substringBefore(' ')))
        }
        assertEquals(listOf(ImportedEntry("約好碰面", "")), item.deals.single().notes)
        assertEquals(listOf("20270105"), item.heldNumbers)
    }

    @Test
    fun `no phone leaks beside any date range with any separator in either order`() {
        val ranges = listOf(
            "11/28-12/3",
            "2026/11/28-2026/12/3",
            "2026/11/28-12/3",
            "2026/12/5-7",
            "115/11/28-12/3",
            "2026.11.28-2026.12.3",
        )
        val separators = listOf(" ", "  ", "/", "-", "~", ",", "、", "|", ";", "：", "\n", "　")
        val phones = listOf(
            "0912345678" to "912345678",
            "0912-345-678" to "345-678",
            "02-2712-3456" to "2712",
            "(02)2712-3456" to "2712",
            "+886912345678" to "912345678",
            "0423456789" to "23456789",
            "0987 654 321" to "654 321",
        )
        for (range in ranges) {
            for (sep in separators) {
                for ((phone, core) in phones) {
                    for (sample in listOf("$range$sep$phone", "$phone$sep$range")) {
                        val masked = ImportMask().mask(sample)
                        val safe = cloudSafe(sample)
                        assertFalse(core in masked, "mask leaked $core from [$sample] -> [$masked]")
                        assertFalse(core in safe, "cloudSafe leaked $core from [$sample] -> [$safe]")
                    }
                }
            }
        }
    }
}
