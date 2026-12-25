package com.toptomcruise.missy.v2.data.brandimport

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/** 原檔的一列：`row` 是整份裡的順序（從 1），雲端回來的每個值都用它對回這裡。 */
data class SourceRow(val row: Int, val sheet: String, val cells: List<String>)

sealed interface ImportRead {
    /** `rows` 最多 [MAX_IMPORT_ROWS] 列；`total` 是原檔有幾列；`over`＝超過上限，沒讀完。 */
    data class Rows(val rows: List<SourceRow>, val total: Int, val over: Boolean = false) : ImportRead
    /** 有密碼、壞掉、舊格式或不是名單的檔案。 */
    data object Unreadable : ImportRead
    /** 大到連讀都不讀（含解壓縮後過大）。 */
    data object TooLarge : ImportRead
    data object Empty : ImportRead
}

const val MAX_IMPORT_ROWS = 300
/** 超過這個大小先說清楚，只做讀得到的前幾列。 */
private const val SIZE_NOTICE_BYTES = 5 * 1024 * 1024
/** 呼叫端讀檔最多讀到這裡加一個位元組就停。 */
const val MAX_READ_BYTES = 20 * 1024 * 1024
private const val MAX_UNZIPPED_BYTES = 40L * 1024 * 1024
private const val MAX_ZIP_ENTRIES = 500
private const val MAX_KEPT_ROWS_PER_SHEET = 2_000
private const val MAX_MERGES = 5_000
private const val MAX_CELLS = 50
private const val MAX_CELL_CHARS = 1_900
/** 比雲端的上限（120k）少一點：換代號可能讓字變長一點點。 */
private const val MAX_TOTAL_CHARS = 110_000
private const val LONG_LINE = 1_000

private class UnreadableFile : RuntimeException()
private class TooLargeFile : RuntimeException()

fun readImportFile(name: String, bytes: ByteArray): ImportRead {
    if (bytes.size > MAX_READ_BYTES) return ImportRead.TooLarge
    val big = bytes.size > SIZE_NOTICE_BYTES
    val extension = name.substringAfterLast('.', "").lowercase()
    return try {
        when {
            extension == "xls" || bytes.startsWith(0xD0, 0xCF, 0x11, 0xE0) || bytes.startsWith(0x25, 0x50, 0x44, 0x46) -> ImportRead.Unreadable
            bytes.startsWith(0x50, 0x4B) -> finish(readWorkbook(bytes), big)
            else -> {
                val text = decode(bytes) ?: return ImportRead.Unreadable
                finish(unnamed(if (extension == "txt" && '\t' !in text) lines(text) else delimited(text)), big)
            }
        }
    } catch (_: TooLargeFile) {
        ImportRead.TooLarge
    } catch (_: Exception) {
        // 檔案是別人給的：任何讀法上的意外都是「讀不了」，不讓 App 當掉。
        ImportRead.Unreadable
    }
}

fun readPastedText(text: String): ImportRead = finish(unnamed(lines(text)), text.length > SIZE_NOTICE_BYTES)

/** 逐列取用：幾百萬個空行的檔案不能整份攤在記憶體。 */
private class SheetRows(val rows: Sequence<Pair<String, List<String>>>, val dropped: Int = 0)

private fun unnamed(cells: Sequence<List<String>>) = SheetRows(cells.map { "" to it })

private fun finish(read: SheetRows, big: Boolean): ImportRead {
    val kept = mutableListOf<SourceRow>()
    var total = read.dropped
    var chars = 0
    var full = false
    for ((sheet, raw) in read.rows) {
        val cells = raw.take(MAX_CELLS).map { it.trim().take(MAX_CELL_CHARS) }.dropLastWhile { it.isEmpty() }
        if (cells.isEmpty()) continue
        total += 1
        if (full || kept.size == MAX_IMPORT_ROWS) continue
        val name = sheet.take(100)
        val size = name.length + cells.sumOf { it.length }
        if (chars + size > MAX_TOTAL_CHARS) {
            full = true
            continue
        }
        chars += size
        kept += SourceRow(kept.size + 1, name, cells)
    }
    return if (kept.isEmpty()) ImportRead.Empty else ImportRead.Rows(kept, total, over = big || total > kept.size)
}

private fun ByteArray.startsWith(vararg head: Int): Boolean = size >= head.size && head.indices.all { this[it] == head[it].toByte() }

// ── 文字與 CSV ─────────────────────────────────────────────────────────────

/** 一行一列、定位字元分格；很長的一行在名字之間切開。 */
private fun lines(text: String): Sequence<List<String>> = text.lineSequence().flatMap { line ->
    cut(line).map { it.split('\t') }
}

private fun cut(line: String): List<String> {
    if (line.length <= LONG_LINE) return listOf(line)
    val out = mutableListOf<String>()
    var start = 0
    while (line.length - start > LONG_LINE) {
        val window = line.substring(start, start + LONG_LINE)
        val at = window.indexOfLast { it in "、,，;； \t" }.takeIf { it > 0 } ?: (LONG_LINE - 1)
        out += line.substring(start, start + at + 1)
        start += at + 1
    }
    out += line.substring(start)
    return out
}

private fun decode(bytes: ByteArray): String? {
    fun from(offset: Int, charset: Charset) = String(bytes, offset, bytes.size - offset, charset)
    val text = when {
        bytes.startsWith(0xEF, 0xBB, 0xBF) -> from(3, Charsets.UTF_8)
        bytes.startsWith(0xFF, 0xFE) -> from(2, Charsets.UTF_16LE)
        bytes.startsWith(0xFE, 0xFF) -> from(2, Charsets.UTF_16BE)
        bytes.any { it == 0.toByte() } -> return null
        else -> strictUtf8(bytes) ?: big5(bytes) ?: return null
    }
    val controls = text.count { it < ' ' && it !in "\t\r\n" }
    return text.takeIf { controls <= text.length / 100 }
}

private fun strictUtf8(bytes: ByteArray): String? = try {
    Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString()
} catch (_: CharacterCodingException) {
    null
}

/** 台灣版 Excel 存的 CSV 多半是 Big5（cp950）。 */
private fun big5(bytes: ByteArray): String? {
    val name = listOf("x-windows-950", "MS950", "Big5").firstOrNull { Charset.isSupported(it) } ?: return null
    val text = String(bytes, Charset.forName(name))
    return text.takeIf { decoded -> decoded.count { it == '\uFFFD' } <= maxOf(2, decoded.length / 100) }
}

private fun delimiter(text: String): Char {
    val head = text.take(4_000)
    var quoted = false
    val counts = linkedMapOf('\t' to 0, ',' to 0, ';' to 0)
    for (char in head) {
        if (char == '"') quoted = !quoted
        else if (!quoted && char in counts) counts[char] = counts.getValue(char) + 1
    }
    return counts.entries.maxByOrNull { it.value }?.takeIf { it.value > 0 }?.key ?: ','
}

private fun delimited(text: String): Sequence<List<String>> = sequence {
    val separator = delimiter(text)
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var index = 0
    while (index < text.length) {
        val char = text[index]
        when {
            quoted && char == '"' && text.getOrNull(index + 1) == '"' -> {
                field.append('"')
                index += 1
            }
            quoted && char == '"' -> quoted = false
            quoted -> field.append(char)
            char == '"' && field.isEmpty() -> quoted = true
            char == separator -> {
                row.add(field.toString())
                field.setLength(0)
            }
            char == '\n' || char == '\r' -> {
                row.add(field.toString())
                field.setLength(0)
                yield(row)
                row = mutableListOf()
                if (char == '\r' && text.getOrNull(index + 1) == '\n') index += 1
            }
            else -> field.append(char)
        }
        index += 1
    }
    row.add(field.toString())
    yield(row)
}

// ── Excel ──────────────────────────────────────────────────────────────────

private class SheetRef(val name: String, val id: String, val hidden: Boolean)

/** 只讀需要的幾個部分；解開的總量有上限，略過的部分一樣算。 */
private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
    val wanted = mutableMapOf<String, ByteArray>()
    var total = 0L
    var entries = 0
    val buffer = ByteArray(16 * 1024)
    ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (++entries > MAX_ZIP_ENTRIES) throw TooLargeFile()
            val name = entry.name
            val keep = name == "xl/workbook.xml" || name == "xl/_rels/workbook.xml.rels" || name == "xl/sharedStrings.xml" ||
                name == "xl/styles.xml" || name.startsWith("xl/worksheets/") && name.endsWith(".xml")
            val out = if (keep) ByteArrayOutputStream() else null
            while (true) {
                val count = zip.read(buffer)
                if (count < 0) break
                total += count
                if (total > MAX_UNZIPPED_BYTES) throw TooLargeFile()
                out?.write(buffer, 0, count)
            }
            if (out != null) wanted[name] = out.toByteArray()
        }
    }
    return wanted
}

private fun parse(xml: ByteArray, handler: DefaultHandler) {
    // 名單用不到 DTD；有就是壞檔或攻擊。UTF-16 會讓下面的字串比對看不到，一併不收。
    val head = String(xml, Charsets.ISO_8859_1)
    if ("<!DOCTYPE" in head || '\u0000' in head) throw UnreadableFile()
    SAXParserFactory.newInstance().apply { isNamespaceAware = false }.newSAXParser().parse(ByteArrayInputStream(xml), handler)
}

private fun tag(localName: String, qName: String): String = qName.ifEmpty { localName }.substringAfter(':')

private fun Attributes.named(name: String): String? {
    for (index in 0 until length) {
        if (getQName(index).ifEmpty { getLocalName(index) }.substringAfter(':') == name) return getValue(index)
    }
    return null
}

private abstract class XmlHandler : DefaultHandler() {
    override fun resolveEntity(publicId: String?, systemId: String?): InputSource = InputSource(StringReader(""))
}

private fun readWorkbook(bytes: ByteArray): SheetRows {
    val parts = unzip(bytes)
    val sheets = mutableListOf<SheetRef>()
    var date1904 = false
    parse(
        parts["xl/workbook.xml"] ?: throw UnreadableFile(),
        object : XmlHandler() {
            override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
                when (tag(localName, qName)) {
                    "workbookPr" -> date1904 = attributes.named("date1904") in setOf("1", "true")
                    "sheet" -> sheets += SheetRef(
                        attributes.getValue("name").orEmpty(),
                        attributes.named("id").orEmpty(),
                        attributes.getValue("state").orEmpty().contains("idden"),
                    )
                }
            }
        },
    )
    val targets = mutableMapOf<String, String>()
    parse(
        parts["xl/_rels/workbook.xml.rels"] ?: throw UnreadableFile(),
        object : XmlHandler() {
            override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
                if (tag(localName, qName) != "Relationship") return
                val target = attributes.getValue("Target") ?: return
                targets[attributes.getValue("Id").orEmpty()] = if (target.startsWith("/")) target.drop(1) else "xl/$target"
            }
        },
    )
    val shared = parts["xl/sharedStrings.xml"]?.let(::sharedStrings).orEmpty()
    val styles = parts["xl/styles.xml"]?.let(::cellFormats).orEmpty()
    val visible = sheets.filter { !it.hidden }
    val named = sheets.size > 1
    val rows = mutableListOf<Pair<String, List<String>>>()
    var dropped = 0
    for (sheet in visible) {
        val xml = parts[targets[sheet.id]] ?: throw UnreadableFile()
        val handler = SheetHandler(shared, styles, date1904)
        parse(xml, handler)
        handler.fillMerged()
        handler.rows.values.forEach { cells ->
            val width = minOf(cells.lastKey() + 1, MAX_CELLS)
            rows += (if (named) sheet.name else "") to List(width) { cells[it].orEmpty() }
        }
        dropped += handler.dropped
    }
    return SheetRows(rows.asSequence(), dropped)
}

private fun sharedStrings(xml: ByteArray): List<String> {
    val out = mutableListOf<String>()
    parse(
        xml,
        object : XmlHandler() {
            private val value = StringBuilder()
            private var inText = false
            private var phonetic = 0
            override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
                when (tag(localName, qName)) {
                    "si" -> value.setLength(0)
                    "rPh" -> phonetic += 1
                    "t" -> inText = phonetic == 0
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (inText && value.length < MAX_CELL_CHARS * 2) value.append(ch, start, length)
            }
            override fun endElement(uri: String?, localName: String, qName: String) {
                when (tag(localName, qName)) {
                    "si" -> out.add(value.toString())
                    "rPh" -> phonetic -= 1
                    "t" -> inText = false
                }
            }
        },
    )
    return out
}

private class CellFormat(val id: Int, val code: String?)

private fun cellFormats(xml: ByteArray): List<CellFormat> {
    val codes = mutableMapOf<Int, String>()
    val ids = mutableListOf<Int>()
    parse(
        xml,
        object : XmlHandler() {
            private var inCells = false
            override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
                when (tag(localName, qName)) {
                    "numFmt" -> attributes.getValue("numFmtId")?.toIntOrNull()?.let { codes[it] = attributes.getValue("formatCode").orEmpty() }
                    "cellXfs" -> inCells = true
                    "xf" -> if (inCells) ids += attributes.getValue("numFmtId")?.toIntOrNull() ?: 0
                }
            }
            override fun endElement(uri: String?, localName: String, qName: String) {
                if (tag(localName, qName) == "cellXfs") inCells = false
            }
        },
    )
    return ids.map { CellFormat(it, codes[it]) }
}

private class Merge(val column: Int, val first: Int, val last: Int)

private class SheetHandler(
    private val shared: List<String>,
    private val formats: List<CellFormat>,
    private val date1904: Boolean,
) : XmlHandler() {
    /** 列號 → 欄號 → 字。只有有字的列。 */
    val rows = sortedMapOf<Int, java.util.TreeMap<Int, String>>()
    var dropped = 0
        private set
    private val merges = mutableListOf<Merge>()
    private var rowNumber = 0
    private var column = -1
    private var cells = java.util.TreeMap<Int, String>()
    private var type = ""
    private var style = 0
    private val value = StringBuilder()
    private var reading = false

    override fun startElement(uri: String?, localName: String, qName: String, attributes: Attributes) {
        when (tag(localName, qName)) {
            "row" -> {
                rowNumber = attributes.getValue("r")?.toIntOrNull() ?: (rowNumber + 1)
                column = -1
                cells = java.util.TreeMap()
            }
            "c" -> {
                column = attributes.getValue("r")?.let(::columnOf) ?: (column + 1)
                type = attributes.getValue("t").orEmpty()
                style = attributes.getValue("s")?.toIntOrNull() ?: 0
                value.setLength(0)
            }
            "v", "t" -> reading = true
            "mergeCell" -> if (merges.size < MAX_MERGES) merge(attributes.getValue("ref").orEmpty())
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (reading && value.length < MAX_CELL_CHARS * 2) value.append(ch, start, length)
    }

    override fun endElement(uri: String?, localName: String, qName: String) {
        when (tag(localName, qName)) {
            "v", "t" -> reading = false
            "c" -> {
                val text = cellText(value.toString())
                if (column in 0 until MAX_CELLS && text.isNotBlank()) cells[column] = text
            }
            "row" -> if (cells.isNotEmpty()) {
                if (rows.size < MAX_KEPT_ROWS_PER_SHEET) rows[rowNumber] = cells else dropped += 1
            }
        }
    }

    private fun cellText(raw: String): String = when (type) {
        "s" -> raw.trim().toIntOrNull()?.let(shared::getOrNull).orEmpty()
        "inlineStr", "str", "d" -> raw
        "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
        "e" -> ""
        else -> number(raw.trim(), formats.getOrNull(style), date1904)
    }

    private fun merge(ref: String) {
        val from = ref.substringBefore(':')
        val to = ref.substringAfter(':', "")
        val first = from.dropWhile { it.isLetter() }.toIntOrNull() ?: return
        val last = to.dropWhile { it.isLetter() }.toIntOrNull() ?: return
        if (last > first) merges += Merge(columnOf(from), first, last)
    }

    /** 直向合併的格子（同一家公司跨好幾列）往下補；橫向的只留第一格，不複製。 */
    fun fillMerged() {
        for (merge in merges) {
            val value = rows[merge.first]?.get(merge.column) ?: continue
            for (row in rows.subMap(merge.first + 1, merge.last + 1).values) row.putIfAbsent(merge.column, value)
        }
    }
}

private fun columnOf(ref: String): Int {
    var column = 0
    for (char in ref) {
        if (char !in 'A'..'Z') break
        column = minOf(column * 26 + (char - 'A' + 1), 100_000)
    }
    return column - 1
}

private val ZERO_PADDED = Regex("[0\\- ()]*00[0\\- ()]*")

/** 數字格照 Excel 畫面的樣子：補零的電話、日期；其他用不帶科學記號的寫法。 */
private fun number(raw: String, format: CellFormat?, date1904: Boolean): String {
    val value = raw.toBigDecimalOrNull() ?: return raw
    // 「1E999999999」展開會吃光記憶體。
    if (abs(value.scale().toLong()) > 30 || value.precision() > 30) return raw
    if (format != null && isDate(format)) dateText(value, date1904)?.let { return it }
    val plain = value.stripTrailingZeros().toPlainString()
    val pattern = format?.code?.replace("\\", "")?.replace("\"", "") ?: return plain
    return if (ZERO_PADDED.matches(pattern) && plain.all { it.isDigit() }) padded(plain, pattern) else plain
}

private fun padded(digits: String, pattern: String): String {
    val out = StringBuilder()
    var left = digits.length
    for (char in pattern.reversed()) {
        if (char != '0') out.append(char) else out.append(if (left > 0) digits[--left] else '0')
    }
    return digits.take(left) + out.reverse()
}

private fun isDate(format: CellFormat): Boolean {
    if (format.id in 14..17 || format.id == 22 || format.id in 27..36 || format.id in 50..58) return true
    val code = format.code?.replace(Regex("\"[^\"]*\"|\\[[^]]*]|\\\\."), "") ?: return false
    return code.any { it in "yYdD" }
}

private fun dateText(value: BigDecimal, date1904: Boolean): String? {
    if (value < BigDecimal.ONE || value > BigDecimal(2_958_465)) return null
    val base = if (date1904) LocalDate.of(1904, 1, 1) else LocalDate.of(1899, 12, 30)
    val date = base.plusDays(value.toLong())
    return "${date.year}/${date.monthValue}/${date.dayOfMonth}"
}
