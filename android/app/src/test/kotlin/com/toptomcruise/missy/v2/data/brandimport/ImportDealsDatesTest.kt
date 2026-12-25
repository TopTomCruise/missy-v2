package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportDeal
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportResponse
import java.time.LocalDate
import kotlin.test.assertEquals
import org.junit.jupiter.api.Test

/** 票 #443 審查：原文明寫的日期不能不見，也不能因此少一筆往來。 */
class ImportDealsDatesTest {
    private val today = LocalDate.of(2026, 12, 25)

    private fun entry(text: String, date: String) = BrandImportEntry.newBuilder().setRow(1).setText(text).setDate(date)

    /** [deal] 收到的是真的送出去的格子（號碼已換成代號），照抄原文，跟模型一樣。 */
    private fun read(vararg cells: String, deal: (List<String>) -> BrandImportDeal.Builder): ImportItem {
        val rows = listOf(SourceRow(1, "", cells.toList()))
        val mask = ImportMask()
        val masked = maskRows(rows, mask)
        val response = BrandImportResponse.newBuilder()
            .addCompanies(BrandImportCompany.newBuilder().setName("山霧美業").addRows(1).addDeals(deal(masked.single().cells)))
            .build()
        return readImport(response, rows, masked, mask, today).items.single()
    }

    @Test
    fun `the date column counts even when the text mentions another date`() {
        val item = read("山霧美業", "2026/11/28", "寄了報價，約 12/5 再聊") {
            BrandImportDeal.newBuilder().addNotes(entry(it[2], it[1]))
        }
        assertEquals(listOf(ImportedEntry("寄了報價，約 12/5 再聊", "2026-11-28")), item.deals.single().notes)
    }

    @Test
    fun `the due column counts even when the todo mentions another date`() {
        val item = read("山霧美業", "寄 12/5 說好的樣品", "2026/12/30") {
            BrandImportDeal.newBuilder().addTodos(entry(it[1], it[2]))
        }
        assertEquals(listOf(ImportedEntry("寄 12/5 說好的樣品", "2026-12-30")), item.deals.single().todos)
    }

    @Test
    fun `a compact date in the list becomes the date of the conversation`() {
        val item = read("山霧美業", "20261105 簽約") {
            BrandImportDeal.newBuilder().addNotes(entry(it[1], it[1].substringBefore(' ')))
        }
        assertEquals("2026-11-05", item.deals.single().notes.single().date)
    }

    @Test
    fun `a range of dates is not taken out of the conversation as a phone number`() {
        val item = read("山霧美業", "檔期 11/28-12/3 快閃") {
            BrandImportDeal.newBuilder().addNotes(entry(it[1], ""))
        }
        assertEquals("檔期 11/28-12/3 快閃", item.deals.single().notes.single().text)
        assertEquals(emptyList(), item.heldNumbers)
    }

    @Test
    fun `the same words on two days in one cell are two conversations`() {
        val item = read("山霧美業", "11/1 電話聯絡；11/15 電話聯絡") {
            BrandImportDeal.newBuilder().addNotes(entry("電話聯絡", "11/1")).addNotes(entry("電話聯絡", "11/15"))
        }
        val written = planDeals(item, emptyList(), null, today).single().notes.map { it.value }
        assertEquals(listOf(ImportedEntry("電話聯絡", "2026-11-01"), ImportedEntry("電話聯絡", "2026-11-15")), written)
    }

    @Test
    fun `a compact date that went into the date field is not reported as a number left out`() {
        val item = read("山霧美業", "20261105 簽約") {
            BrandImportDeal.newBuilder().addNotes(entry(it[1], it[1].substringBefore(' ')))
        }
        assertEquals(emptyList(), item.heldNumbers)
    }

    @Test
    fun `the date column does not override a conversation that starts with its own date`() {
        val item = read("山霧美業", "11/28", "12/3 寄了報價") {
            BrandImportDeal.newBuilder().addNotes(entry(it[2], it[1]))
        }
        assertEquals("", item.deals.single().notes.single().date)
    }

    @Test
    fun `a phone right after a range of dates still stays on the phone`() {
        val item = read("山霧美業", "檔期 11/28-12/3 0912345678") {
            BrandImportDeal.newBuilder().addNotes(entry(it[1], ""))
        }
        assertEquals("檔期 11/28-12/3", item.deals.single().notes.single().text)
        assertEquals(listOf("0912345678"), item.contacts.map { it.phone })
    }

    @Test
    fun `a yearless todo deadline in early January picks next year when imported in late December`() {
        val item = read("山霧美業", "1/5 寄樣品") {
            BrandImportDeal.newBuilder().addTodos(entry("寄樣品", "1/5"))
        }
        assertEquals(listOf(ImportedEntry("寄樣品", "2027-01-05")), item.deals.single().todos)
        assertEquals(emptyList(), overdueTodos(item, today))
    }

    @Test
    fun `a yearless todo deadline a few days ago stays in this year`() {
        val item = read("山霧美業", "12/20 回電") {
            BrandImportDeal.newBuilder().addTodos(entry("回電", "12/20"))
        }
        assertEquals(listOf(ImportedEntry("回電", "2026-12-20")), item.deals.single().todos)
        assertEquals(listOf(ImportedEntry("回電", "2026-12-20")), overdueTodos(item, today))
    }

    @Test
    fun `a yearless conversation date in early January stays in the past`() {
        val item = read("山霧美業", "1/5 聊過") {
            BrandImportDeal.newBuilder().addNotes(entry("聊過", "1/5"))
        }
        assertEquals(listOf(ImportedEntry("聊過", "2026-01-05")), item.deals.single().notes)
    }

    @Test
    fun `the date column for a yearless todo picks the nearest date`() {
        val item = read("山霧美業", "1/5", "寄 12/20 說好的樣品") {
            BrandImportDeal.newBuilder().addTodos(entry(it[2], it[1]))
        }
        assertEquals(listOf(ImportedEntry("寄 12/20 說好的樣品", "2027-01-05")), item.deals.single().todos)
    }

    @Test
    fun `a todo that starts with a date keeps the deadline written later in it`() =
        assertEquals("2026-12-30", entryDate("12/30前", "11/28 說好的樣品 12/30前寄", listOf("11/28 說好的樣品 12/30前寄"), today, preferNearest = true))

    @Test
    fun `part of another date is not a date in the row`() =
        assertEquals("", entryDate("1/5", "報價", listOf("11/5 報價"), today))

    @Test
    fun `a date copied without its year does not move to another year`() =
        assertEquals("", entryDate("11/28", "拜訪", listOf("2025/11/28 拜訪"), today))
}
