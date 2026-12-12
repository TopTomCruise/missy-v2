package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.LetterParagraph

/** 整封內文與段落互換：段落之間空一行，兩個方向互逆；雲端 `applyBodyEdit` 用同一條規則。 */
object LetterBody {
    private val BLANK_LINE = Regex("\\n[ \\t]*\\n\\s*")

    fun text(paragraphs: List<String>): String = paragraphs.joinToString("\n\n")

    /** 空行才分段，段內換行保留；待查引用跟著段落走，改字不會讓「確認無誤」消失。 */
    fun paragraphs(current: List<LetterParagraph>, body: String): List<LetterParagraph> {
        val texts = body.trim().takeIf { it.isNotEmpty() }?.split(BLANK_LINE).orEmpty()
        return texts.mapIndexed { index, value ->
            val source = if (texts.size == current.size) current[index] else current.firstOrNull { it.text == value }
            LetterParagraph.newBuilder().setText(value).setPendingId(source?.pendingId.orEmpty()).build()
        }
    }
}
