package com.toptomcruise.missy.v2.data.brandimport

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 測試用的 xlsx：只有讀檔會看的那幾個部分，內容全部由呼叫端給。 */
object TestWorkbook {
    data class Sheet(
        val name: String,
        /** 一列一串；null＝沒有那一格。`#` 開頭＝寫成數字格，`@n:` 開頭＝套第 n 個樣式的數字格。 */
        val rows: List<List<String?>>,
        val merges: List<String> = emptyList(),
        val hidden: Boolean = false,
    )

    fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, body) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    /** [formats]：自訂數字格式；第 i 個是樣式 i+1。 */
    fun of(vararg sheets: Sheet, formats: List<String> = emptyList(), shared: Boolean = true): ByteArray {
        val strings = mutableListOf<String>()
        fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        fun column(index: Int): String = if (index < 26) ('A' + index).toString() else column(index / 26 - 1) + ('A' + index % 26)
        fun cell(value: String, ref: String): String = when {
            value.startsWith("#") -> """<c r="$ref"><v>${value.drop(1)}</v></c>"""
            value.startsWith("@") -> """<c r="$ref" s="${value.substring(1).substringBefore(':')}"><v>${value.substringAfter(':')}</v></c>"""
            shared -> {
                strings += value
                """<c r="$ref" t="s"><v>${strings.lastIndex}</v></c>"""
            }
            else -> """<c r="$ref" t="inlineStr"><is><t>${escape(value)}</t></is></c>"""
        }
        val worksheets = sheets.mapIndexed { index, sheet ->
            val rows = sheet.rows.mapIndexed { r, cells ->
                val body = cells.mapIndexedNotNull { c, value -> value?.let { cell(it, "${column(c)}${r + 1}") } }
                """<row r="${r + 1}">${body.joinToString("")}</row>"""
            }.joinToString("")
            val merges = if (sheet.merges.isEmpty()) "" else
                "<mergeCells>${sheet.merges.joinToString("") { """<mergeCell ref="$it"/>""" }}</mergeCells>"
            "xl/worksheets/sheet${index + 1}.xml" to "<worksheet><sheetData>$rows</sheetData>$merges</worksheet>"
        }
        val book = sheets.mapIndexed { index, sheet ->
            val state = if (sheet.hidden) " state=\"hidden\"" else ""
            """<sheet name="${escape(sheet.name)}" sheetId="${index + 1}" r:id="rId${index + 1}"$state/>"""
        }.joinToString("")
        val rels = sheets.indices.joinToString("") { """<Relationship Id="rId${it + 1}" Target="worksheets/sheet${it + 1}.xml"/>""" }
        val styles = "<styleSheet><numFmts>" +
            formats.mapIndexed { i, code -> """<numFmt numFmtId="${164 + i}" formatCode="${escape(code)}"/>""" }.joinToString("") +
            "</numFmts><cellXfs><xf numFmtId=\"0\"/>" +
            formats.indices.joinToString("") { """<xf numFmtId="${164 + it}"/>""" } +
            "<xf numFmtId=\"14\"/></cellXfs></styleSheet>"
        // 共用字串要等工作表組完才知道有哪些。
        val sharedXml = "<sst>${strings.joinToString("") { "<si><t>${escape(it)}</t></si>" }}</sst>"
        val entries = listOf(
            "xl/workbook.xml" to "<workbook xmlns:r=\"r\"><sheets>$book</sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "<Relationships>$rels</Relationships>",
            "xl/styles.xml" to styles,
            "xl/sharedStrings.xml" to sharedXml,
        ) + worksheets
        return zip(*entries.map { (name, xml) -> name to xml.toByteArray(Charsets.UTF_8) }.toTypedArray())
    }
}
