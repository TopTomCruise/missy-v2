package com.toptomcruise.missy.v2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 票 #368：品牌底下的一案一律叫「商機」。畫面、通知、TalkBack 的字串都在 src/main，
 * 所以掃整個 src/main 去掉註解後的內容；程式名稱是英文，剩下的中文只會在字串裡。
 */
class DealWordingTest {
    /** 「案情」是另一個詞：「更新案情」裡的「新案」不算。 */
    private val banned = Regex("個案|案子|新案(?!情)|歸案|開新商機")

    /** 去掉 `//` 與 `/* */` 註解；字串裡的 `//`（網址）不算註解。行號不變。 */
    private fun withoutComments(source: String): String {
        val out = StringBuilder()
        var i = 0
        var quote = ""
        var block = 0
        fun at(token: String) = source.startsWith(token, i)
        while (i < source.length) {
            val c = source[i]
            when {
                block > 0 -> when {
                    at("*/") -> { block--; i += 2 }
                    at("/*") -> { block++; i += 2 }
                    else -> { if (c == '\n') out.append(c); i++ }
                }
                quote.isNotEmpty() -> when {
                    quote != "\"\"\"" && c == '\\' -> { out.append(source, i, minOf(i + 2, source.length)); i += 2 }
                    at(quote) -> { out.append(quote); i += quote.length; quote = "" }
                    else -> { out.append(c); i++ }
                }
                at("//") -> while (i < source.length && source[i] != '\n') i++
                at("/*") -> { block = 1; i += 2 }
                at("\"\"\"") -> { quote = "\"\"\""; out.append(quote); i += 3 }
                c == '"' || c == '\'' -> { quote = c.toString(); out.append(c); i++ }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    private fun offenders(name: String, text: String): List<String> = text.lineSequence()
        .mapIndexedNotNull { index, line ->
            if (banned.containsMatchIn(line)) "$name:${index + 1} ${line.trim()}" else null
        }
        .toList()

    @Test
    fun `掃描器認得註解與字串`() {
        val source = """
            // 案子：註解
            /* 個案 */ val a = "https://x // 案子"
            val b = "商機" // 個案
            val c = "已更新案情"
            val d = "開新案"
        """.trimIndent()
        assertEquals(
            listOf("s:2 val a = \"https://x // 案子\"", "s:5 val d = \"開新案\""),
            offenders("s", withoutComments(source)),
        )
    }

    @Test
    fun `畫面字串不再把商機叫成案`() {
        val main = File("src/main")
        val files = main.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "xml") }
            .toList()
        assertTrue("掃到的檔案太少，路徑可能錯了：${files.size}", files.size > 100)
        val found = files.flatMap { file ->
            val raw = file.readText()
            val text = if (file.extension == "xml") raw.replace(Regex("(?s)<!--.*?-->"), "") else withoutComments(raw)
            offenders(file.relativeTo(main).invariantSeparatorsPath, text)
        }
        assertEquals("這些字串要改叫「商機」：\n" + found.joinToString("\n"), emptyList<String>(), found)
    }
}
