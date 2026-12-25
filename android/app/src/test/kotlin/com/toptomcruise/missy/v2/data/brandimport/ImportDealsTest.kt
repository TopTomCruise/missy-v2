package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.BrandImportCompany
import com.toptomcruise.missy.v2.BrandImportDeal
import com.toptomcruise.missy.v2.BrandImportEntry
import com.toptomcruise.missy.v2.BrandImportResponse
import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.deal.DealPhase
import java.time.LocalDate
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import org.junit.jupiter.api.Test

/** 票 #443：名單裡的商機、往來、待辦——日期照原文換算、電話不帶走、寫到哪個商機。 */
class ImportDealsTest {
    private val today = LocalDate.of(2026, 12, 25)

    private fun day(raw: String) = importDate(raw, today)?.toString()

    // ── 日期 ─────────────────────────────────────────────────────────────────

    @Test
    fun `dates written in full are converted as written`() {
        assertEquals("2026-11-28", day("2026-11-28"))
        assertEquals("2026-11-28", day("2026/11/28"))
        assertEquals("2026-11-28", day("2026年11月28日"))
        assertEquals("2026-11-28", day("115/11/28"))
        assertEquals("2026-11-28", day("115年11月28日"))
        assertEquals("2026-11-28", day("20261128"))
        assertEquals("2027-01-05", day("2027/1/5"))
        assertEquals("2026-11-28", day("２０２６／１１／２８"))
    }

    @Test
    fun `dates without a year take the most recent past one`() {
        assertEquals("2026-11-28", day("11/28"))
        assertEquals("2026-11-28", day("11月28日"))
        assertEquals("2026-12-25", day("12/25"))
        assertEquals("2025-12-30", day("12/30"))
        assertEquals("2025-12-30", day("12/30（三）前"))
        assertEquals("2024-02-29", day("2/29"))
    }

    @Test
    fun `todo dates without a year take the nearest date past or future`() {
        assertEquals("2027-01-05", importDate("1/5", today, preferNearest = true)?.toString())
        assertEquals("2026-12-30", importDate("12/30", today, preferNearest = true)?.toString())
        assertEquals("2026-12-30", importDate("12/30（三）前", today, preferNearest = true)?.toString())
        assertEquals("2026-12-25", importDate("12/25", today, preferNearest = true)?.toString())
        assertEquals("2026-12-20", importDate("12/20", today, preferNearest = true)?.toString())
        assertEquals("2026-06-26", importDate("6/26", today, preferNearest = true)?.toString())
        assertEquals("2027-06-25", importDate("6/25", today, preferNearest = true)?.toString())
        assertEquals("2028-02-29", importDate("2/29", today, preferNearest = true)?.toString())
        assertEquals("2025-12-25", importDate("12/25", LocalDate.of(2026, 1, 5), preferNearest = true)?.toString())
        assertEquals("2025-01-01", importDate("1/1", LocalDate.of(2024, 7, 2), preferNearest = true)?.toString())
    }

    @Test
    fun `dates that cannot be worked out stay empty`() {
        for (raw in listOf("", "上週三", "下週", "月底", "13/40", "2026/2/30", "11/28-12/3", "3-5人", "14:00")) {
            assertNull(importDate(raw, today), raw)
        }
    }

    // ── 雲端回覆對回原列 ──────────────────────────────────────────────────────

    private fun entry(row: Int, text: String, date: String = "") = BrandImportEntry.newBuilder().setRow(row).setText(text).setDate(date)

    private fun read(cells: List<String>, deal: (List<SourceRow>) -> BrandImportDeal.Builder): ImportItem {
        val rows = listOf(SourceRow(1, "", cells))
        val mask = ImportMask()
        val masked = maskRows(rows, mask)
        val response = BrandImportResponse.newBuilder()
            .addCompanies(BrandImportCompany.newBuilder().setName("山霧美業").addRows(1).addDeals(deal(masked)))
            .build()
        return readImport(response, rows, masked, mask, today).items.single()
    }

    @Test
    fun `a deal keeps its name, stage, conversations and todos with converted dates`() {
        val item = read(listOf("山霧美業", "禮盒案 議價中", "11/28 拜訪過；12/3 寄了報價 80 萬", "寄樣品 1/5")) {
            BrandImportDeal.newBuilder().setName("禮盒案").setStage(DealStage.DEAL_STAGE_NEGOTIATION)
                .addNotes(entry(1, "11/28 拜訪過", "11/28"))
                .addNotes(entry(1, "12/3 寄了報價 80 萬", "12/3"))
                .addTodos(entry(1, "寄樣品", "1/5"))
        }
        assertEquals(
            ImportedDeal(
                "禮盒案",
                DealPhase.NEGOTIATION,
                listOf(ImportedEntry("11/28 拜訪過", "2026-11-28"), ImportedEntry("12/3 寄了報價 80 萬", "2026-12-03")),
                listOf(ImportedEntry("寄樣品", "2027-01-05")),
            ),
            item.deals.single(),
        )
        assertEquals(listOf("山霧美業 禮盒案 議價中 11/28 拜訪過；12/3 寄了報價 80 萬 寄樣品 1/5"), item.sources)
    }

    @Test
    fun `a date in the same row is trusted unless the text starts with its own date or the date is missing or unclear`() {
        val item = read(listOf("山霧美業", "11/28 聊樣品；12/3 討論；寄了報價", "上週聊過")) {
            BrandImportDeal.newBuilder()
                .addNotes(entry(1, "寄了報價", "11/28"))
                .addNotes(entry(1, "11/28 聊樣品", "12/3"))
                .addNotes(entry(1, "上週聊過", "上週"))
                .addNotes(entry(1, "討論", "12/9"))
        }
        assertEquals(listOf("2026-11-28", "", "", ""), item.deals.single().notes.map { it.date })
    }

    @Test
    fun `a date in its own column or right before the text is used`() {
        val item = read(listOf("山霧美業", "11/28", "拜訪陳老闆", "12/3：寄了報價；12/10：回電")) {
            BrandImportDeal.newBuilder()
                .addNotes(entry(1, "拜訪陳老闆", "11/28"))
                .addNotes(entry(1, "寄了報價", "12/3"))
                .addNotes(entry(1, "回電", "12/10"))
        }
        assertEquals(listOf("2026-11-28", "2026-12-03", "2026-12-10"), item.deals.single().notes.map { it.date })
    }

    @Test
    fun `a conversation dated in the future is kept without a date`() {
        val item = read(listOf("山霧美業", "2027/1/5 約好碰面")) {
            BrandImportDeal.newBuilder().addNotes(entry(1, "2027/1/5 約好碰面", "2027/1/5"))
        }
        assertEquals(listOf(ImportedEntry("2027/1/5 約好碰面", "")), item.deals.single().notes)
    }

    @Test
    fun `phones never stay in conversations, todos or deal names, and the preview says which were left out`() {
        val item = read(listOf("山霧美業", "案子 0933123456", "回電 0912-345-678 陳老闆", "打 (02)2712-3456 確認", "另一支 0987654321")) { masked ->
            val cells = masked.single().cells
            BrandImportDeal.newBuilder().setName(cells[1])
                .addNotes(entry(1, cells[2]))
                .addNotes(entry(1, cells[4]))
                .addTodos(entry(1, cells[3]))
        }
        val deal = item.deals.single()
        val written = (listOf(deal.name) + (deal.notes + deal.todos).map { it.text }).joinToString()
        for (core in listOf("933123456", "912-345", "2712", "987654321")) assertEquals(false, core in written, "$core 不該出現：$written")
        // 放得進聯絡人電話欄的放進去；放不下的列出來。
        val placed = item.contacts.flatMap { listOf(it.phone, it.companyPhone) }.filter { it.isNotEmpty() }
        val told = item.heldNumbers
        for (number in listOf("0933123456", "0912-345-678", "(02)2712-3456", "0987654321")) {
            assertEquals(true, number in placed || number in told, "$number 不見了：$placed $told")
        }
    }

    @Test
    fun `an old style date is not mistaken for a phone`() {
        assertEquals("115/11/28 拜訪", cloudSafe("115/11/28 拜訪"))
        assertEquals("115/11/28 拜訪", ImportMask().mask("115/11/28 拜訪"))
    }

    @Test
    fun `too long todos become conversations and long conversations are split, nothing is cut off`() {
        val long = "長".repeat(130)
        val longer = "聊".repeat(1500)
        val item = read(listOf("山霧美業", long, longer)) {
            BrandImportDeal.newBuilder().addNotes(entry(1, longer)).addTodos(entry(1, long))
        }
        val deal = item.deals.single()
        assertEquals(emptyList(), deal.todos)
        assertEquals(listOf(1000, 500, 130), deal.notes.map { it.text.length })
    }

    // ── 寫到哪個商機 ──────────────────────────────────────────────────────────

    private val talk = ImportedEntry("拜訪過", "2026-11-28")
    private val send = ImportedEntry("寄樣品", "2026-12-30")

    private fun item(vararg deals: ImportedDeal, kind: ImportKind = ImportKind.EXISTING) =
        ImportItem(0, "山霧美業", emptyList(), "", kind = kind, brandId = "brand_a".takeIf { kind == ImportKind.EXISTING }, deals = deals.toList())

    private fun known(id: String, name: String, notes: List<ImportedEntry> = emptyList(), todos: List<ImportedEntry> = emptyList()) =
        KnownDeal(id, "brand_a", name, notes, todos)

    private fun plan(item: ImportItem, vararg deals: KnownDeal, keepOverdue: Boolean? = true) = planDeals(item, deals.toList(), keepOverdue, today)

    @Test
    fun `a new brand opens the named deals and one unnamed deal`() {
        val planned = plan(item(ImportedDeal("禮盒案", notes = listOf(talk)), ImportedDeal(todos = listOf(send)), kind = ImportKind.NEW))
        assertEquals(listOf(DealTarget.New("禮盒案"), DealTarget.New("未命名商機")), planned.map { it.target })
    }

    @Test
    fun `a named deal goes to the existing one with that name, otherwise it is new`() {
        val gift = known("deal_1", "禮盒案")
        val planned = plan(item(ImportedDeal("禮盒案 ", notes = listOf(talk)), ImportedDeal("官網案", notes = listOf(talk))), gift)
        assertEquals(listOf(DealTarget.Existing(gift), DealTarget.New("官網案")), planned.map { it.target })
    }

    @Test
    fun `unnamed content goes to the only deal, waits for a pick between several, and opens one when there is none`() {
        val content = item(ImportedDeal(notes = listOf(talk)))
        val gift = known("deal_1", "禮盒案")
        val site = known("deal_2", "官網案")

        assertEquals(DealTarget.Existing(gift), plan(content, gift).single().target)
        assertIs<DealTarget.NeedsPick>(plan(content, gift, site).single().target)
        assertEquals(DealTarget.Existing(site), plan(item(ImportedDeal(notes = listOf(talk), pickedDealId = "deal_2")), gift, site).single().target)
        assertEquals(DealTarget.New("未命名商機"), plan(content).single().target)
    }

    @Test
    fun `what the deal already has is not added again`() {
        val gift = known("deal_1", "禮盒案", notes = listOf(talk, ImportedEntry("聊樣品", "2026-12-01")), todos = listOf(send))
        val planned = plan(
            item(
                ImportedDeal(
                    "禮盒案",
                    notes = listOf(ImportedEntry("拜訪 過", "2026-11-28"), ImportedEntry("聊樣品"), ImportedEntry("拜訪過", "2026-12-03"), talk),
                    todos = listOf(send, ImportedEntry("寄樣品", "2027-01-05"), ImportedEntry("寄樣品", "2027-01-05")),
                ),
            ),
            gift,
        ).single()
        assertEquals(listOf(2), planned.notes.map { it.index })
        assertEquals(listOf(1), planned.todos.map { it.index })
    }

    @Test
    fun `overdue todos are listed and left out when the user says no`() {
        val late = ImportedEntry("回電", "2026-12-20")
        val content = item(ImportedDeal(todos = listOf(late, send, ImportedEntry("沒期限"))), kind = ImportKind.NEW)

        assertEquals(listOf(late), overdueTodos(content, today))
        assertEquals(listOf(0, 1, 2), plan(content).single().todos.map { it.index })
        assertEquals(listOf(1, 2), plan(content, keepOverdue = false).single().todos.map { it.index })
    }

    @Test
    fun `an unnamed deal left with nothing is not opened`() {
        val late = ImportedEntry("回電", "2026-12-20")
        val content = item(ImportedDeal(todos = listOf(late)), kind = ImportKind.NEW)

        assertEquals(emptyList(), plan(content, keepOverdue = false))
    }
}
