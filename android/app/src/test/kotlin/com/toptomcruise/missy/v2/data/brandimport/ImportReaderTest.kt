package com.toptomcruise.missy.v2.data.brandimport

import com.toptomcruise.missy.v2.data.brandimport.TestWorkbook.Sheet
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

/** 票 #442：名單檔案讀成一列一列的字；壞掉、太大的檔案回得出原因，不丟例外。 */
class ImportReaderTest {
    private fun rows(name: String, bytes: ByteArray): ImportRead.Rows = assertIs<ImportRead.Rows>(readImportFile(name, bytes))

    private fun cells(name: String, bytes: ByteArray): List<List<String>> = rows(name, bytes).rows.map { it.cells }

    @Test
    fun `excel rows keep their cells and sheet names, hidden sheets are skipped`() {
        val book = TestWorkbook.of(
            Sheet("展覽名單", listOf(listOf("公司", "聯絡人"), listOf("山嵐茶行", "陳怡君"), listOf(null, null), listOf("晨光烘焙", null, "做中秋禮盒"))),
            Sheet("舊資料", listOf(listOf("不該讀到")), hidden = true),
            Sheet("舊客戶", listOf(listOf("阿春麵店", "阿春姨"))),
        )
        val read = rows("名單.xlsx", book)
        assertEquals(
            listOf(
                SourceRow(1, "展覽名單", listOf("公司", "聯絡人")),
                SourceRow(2, "展覽名單", listOf("山嵐茶行", "陳怡君")),
                SourceRow(3, "展覽名單", listOf("晨光烘焙", "", "做中秋禮盒")),
                SourceRow(4, "舊客戶", listOf("阿春麵店", "阿春姨")),
            ),
            read.rows,
        )
        assertEquals(4, read.total)
    }

    @Test
    fun `vertically merged company cells reach every row they cover`() {
        val book = TestWorkbook.of(
            Sheet(
                "名單",
                listOf(listOf("2026 名單", null), listOf("松果文具", "何佳蓉"), listOf(null, "羅子豪"), listOf("南風皂坊", "彭詩涵")),
                merges = listOf("A1:B1", "A2:A3", "A4:A1048576"),
            ),
            shared = false,
        )
        assertEquals(
            listOf(listOf("2026 名單"), listOf("松果文具", "何佳蓉"), listOf("松果文具", "羅子豪"), listOf("南風皂坊", "彭詩涵")),
            cells("a.xlsx", book),
        )
    }

    @Test
    fun `numbers show the way excel shows them`() {
        val book = TestWorkbook.of(
            Sheet("s", listOf(listOf("#912345678", "@1:912345678", "@2:27123456", "#1.2345678E7", "@3:46322", "#3.5"))),
            formats = listOf("0000000000", "0000\\-0000"),
        )
        assertEquals(listOf(listOf("912345678", "0912345678", "2712-3456", "12345678", "2026/10/27", "3.5")), cells("a.xlsx", book))
    }

    @Test
    fun `a huge exponent stays as written instead of expanding`() {
        val book = TestWorkbook.of(Sheet("s", listOf(listOf("#1E999999999"))))
        assertEquals(listOf(listOf("1E999999999")), cells("a.xlsx", book))
    }

    @Test
    fun `csv in utf-8 with bom, big5 and utf-16 tab text all read the same`() {
        val expected = listOf(listOf("公司", "聯絡人", "備註"), listOf("山嵐茶行", "陳怡君", "禮盒, 兩款\n再問"))
        val text = "公司,聯絡人,備註\r\n山嵐茶行,陳怡君,\"禮盒, 兩款\n再問\"\r\n,,\r\n"
        assertEquals(expected, cells("a.csv", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray()))
        assertEquals(expected, cells("a.csv", text.toByteArray(charset("Big5"))))
        val tabbed = "公司\t聯絡人\t備註\n山嵐茶行\t陳怡君\t\"禮盒, 兩款\n再問\"\n"
        assertEquals(expected, cells("a.txt", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + tabbed.toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun `semicolon csv splits on semicolons`() {
        assertEquals(listOf(listOf("品牌", "窗口"), listOf("青禾花藝", "林美華")), cells("a.csv", "品牌;窗口\n青禾花藝;林美華".toByteArray()))
    }

    @Test
    fun `password protected, old xls, broken and binary files are unreadable`() {
        val ole = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()) + ByteArray(600)
        val good = TestWorkbook.of(Sheet("s", listOf(listOf("山嵐茶行"))))
        val broken = good.copyOf(good.size / 3)
        val word = TestWorkbook.zip("word/document.xml" to "<w/>".toByteArray())
        val image = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0, 0, 0, 13)
        for ((name, bytes) in listOf("密碼.xlsx" to ole, "舊.xls" to ole, "壞.xlsx" to broken, "文件.docx" to word, "圖.csv" to image, "a.pdf" to "%PDF-1.7\n1 0 obj".toByteArray())) {
            assertEquals(ImportRead.Unreadable, readImportFile(name, bytes), name)
        }
    }

    @Test
    fun `xml with a doctype is refused`() {
        val evil = """<?xml version="1.0"?><!DOCTYPE s [<!ENTITY a "aaaaaaaaaa">]><sst><si><t>&a;</t></si></sst>"""
        val book = TestWorkbook.zip(
            "xl/workbook.xml" to "<workbook><sheets><sheet name=\"s\" r:id=\"rId1\"/></sheets></workbook>".toByteArray(),
            "xl/_rels/workbook.xml.rels" to "<Relationships><Relationship Id=\"rId1\" Target=\"worksheets/sheet1.xml\"/></Relationships>".toByteArray(),
            "xl/sharedStrings.xml" to evil.toByteArray(),
            "xl/worksheets/sheet1.xml" to "<worksheet><sheetData><row><c t=\"s\"><v>0</v></c></row></sheetData></worksheet>".toByteArray(),
        )
        assertEquals(ImportRead.Unreadable, readImportFile("a.xlsx", book))
    }

    @Test
    fun `a small file that expands past the limit is refused without running out of memory`() {
        val book = TestWorkbook.zip(
            "xl/workbook.xml" to "<workbook><sheets/></workbook>".toByteArray(),
            "xl/media/big.bin" to ByteArray(60 * 1024 * 1024),
        )
        assertTrue(book.size < 1024 * 1024)
        assertEquals(ImportRead.TooLarge, readImportFile("bomb.xlsx", book))
    }

    @Test
    fun `over 300 rows keeps the first 300 and says how many there were`() {
        val read = rows("a.csv", (1..450).joinToString("\n") { "品牌$it" }.toByteArray())
        assertEquals(300, read.rows.size)
        assertEquals("品牌300", read.rows.last().cells.single())
        assertEquals(450, read.total)
        assertTrue(read.over)
    }

    @Test
    fun `over 5 MB says so even when the rows fit`() {
        val read = rows("a.csv", ("山嵐茶行,x\n" + "\n".repeat(5 * 1024 * 1024)).toByteArray())
        assertEquals(1, read.rows.size)
        assertTrue(read.over)
    }

    @Test
    fun `long content stays inside what the cloud accepts`() {
        val read = rows("a.csv", (1..300).joinToString("\n") { "品牌$it,${"很".repeat(3000)}" }.toByteArray())
        assertTrue(read.rows.all { row -> row.cells.all { it.length <= 2000 } })
        assertTrue(read.rows.sumOf { row -> row.cells.sumOf { it.length } } <= 120_000)
        assertTrue(read.over)
        assertEquals(300, read.total)
    }

    @Test
    fun `pasted text is one row per line and tabs split cells`() {
        val read = assertIs<ImportRead.Rows>(readPastedText("山嵐茶行\t陳怡君\n\n  晨光烘焙 張店長  \r\n"))
        assertEquals(listOf(listOf("山嵐茶行", "陳怡君"), listOf("晨光烘焙 張店長")), read.rows.map { it.cells })
    }

    @Test
    fun `one very long pasted line is cut between names, not inside them`() {
        val line = (1..400).joinToString("、") { "虛構品牌第${it}號" }
        val read = assertIs<ImportRead.Rows>(readPastedText(line))
        assertTrue(read.rows.size > 1)
        assertEquals((1..400).map { "虛構品牌第${it}號" }, read.rows.flatMap { it.cells.single().split("、") }.filter { it.isNotEmpty() })
    }

    @Test
    fun `blank input is empty`() {
        assertEquals(ImportRead.Empty, readPastedText("  \n\t\n"))
        assertEquals(ImportRead.Empty, readImportFile("a.csv", ",,\n".toByteArray()))
    }
}
