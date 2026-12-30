package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatAction
import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatCard
import com.toptomcruise.missy.v2.data.chat.ChatFileReplyRecord
import com.toptomcruise.missy.v2.data.chat.PhoneMask
import com.toptomcruise.missy.v2.data.state.MissyRepository

private const val MAX_TODO_CHARS = 120
private const val CLEARED = "那份檔案一天後已經清掉了，沒有記。"
private const val NO_REPLY = "找不到上一則讀檔回覆，沒有記。要記什麼直接打給我。"
private const val STILL_UNCLEAR = "那幾個字還看不清楚，先在卡片上確認，再叫我記。"
private const val NOTHING = "上一則讀檔回覆沒有可以記的內容，沒有記。"
private val ENDS_CLAUSE = "。！？；，、：.!?;,:"
private val FILE_ENTRIES = setOf(ChatCard.FILE, ChatCard.FILE_ANSWER, ChatCard.FILE_SAVE, ChatCard.FILE_REJECTED, ChatCard.FILE_REPLY)

private sealed interface Copied {
    data class Text(val text: String) : Copied
    data class Refused(val why: String) : Copied
}

/**
 * 票 #527：「第二點建成待辦」。雲端只說第幾點（它看不到檔案的字），這裡從上一則讀檔回覆照抄畫面上那幾個字；
 * 指不到、已經到期、還標著看不清楚、或放不下就不建，照實說。
 */
internal fun copyFileTodos(data: MissyRepository, userId: String, plan: ChatTurnResponse): ChatTurnResponse {
    if (plan.actionsList.none { it.hasTodoAdd() && it.todoAdd.hasFileItem() }) return plan
    val copied = plan.toBuilder()
    val refused = mutableListOf<String>()
    plan.actionsList.forEachIndexed { index, action ->
        if (!action.hasTodoAdd() || !action.todoAdd.hasFileItem()) return@forEachIndexed
        when (val found = copy(data, userId, action.todoAdd.fileItem)) {
            is Copied.Text -> copied.setActions(index, action.toBuilder().setTodoAdd(action.todoAdd.toBuilder().setText(found.text).clearFileItem()))
            // 位置留著：別的動作用第幾個互相指。
            is Copied.Refused -> {
                copied.setActions(index, ChatAction.getDefaultInstance())
                refused += found.why
            }
        }
    }
    if (refused.isNotEmpty()) {
        val why = refused.distinct().joinToString("\n")
        copied.setReply(why).setDoneReply("").setNotes(listOf(plan.notes, why).filter(String::isNotBlank).joinToString("\n"))
    }
    return copied.build()
}

/**
 * [item]：第幾點（從 1 起），0＝整則。畫面上有待確認欄位時，點數的是那幾列。
 * 先認定現在講的是哪一份（最後傳的或最後回的那一份，含沒收下的），只抄它的回覆，不往前跳到別份。
 */
private fun copy(data: MissyRepository, userId: String, item: Int): Copied {
    val before = data.chat.log.entries().takeWhile { it.id != userId }
    val latest = before.lastOrNull { it.card?.kind in FILE_ENTRIES }?.card ?: return Copied.Refused(NO_REPLY)
    if (latest.kind == ChatCard.FILE_REJECTED) return Copied.Refused(NOTHING)
    if (data.chat.files.meta(latest.id) == null) return Copied.Refused(CLEARED)
    val reply = before.lastOrNull { it.card?.kind == ChatCard.FILE_REPLY && it.card.id == latest.id && ChatFileReplyRecord.parse(it.actions)?.ask == false }
    val record = reply?.let { ChatFileReplyRecord.parse(it.actions) } ?: return Copied.Refused(NOTHING)
    // PDF 的重點和待確認會同時在畫面上：有重點就照重點數。
    val rows = if (record.pdf != null && record.points.isNotEmpty()) emptyList() else record.unclear
    val items = if (rows.isEmpty()) record.points else rows.map { "${it.label}：${it.value}" }
    val text = if (item > 0) {
        if (item > items.size) return Copied.Refused("上一則讀檔回覆沒有第 $item 點，沒有記。")
        if (rows.getOrNull(item - 1)?.confirmed == false) return Copied.Refused(STILL_UNCLEAR)
        items[item - 1]
    } else {
        if (rows.any { !it.confirmed }) return Copied.Refused(STILL_UNCLEAR)
        if (items.isEmpty()) reply.text.takeIf { record.answered }.orEmpty() else items.reduce { all, next -> if (all.last() in ENDS_CLAUSE) all + next else "$all；$next" }
    }
    // 待辦不存號碼（票 #375），檔案裡的也一樣。
    val kept = PhoneMask.withoutNumbers(PhoneMask().mask(text)).trim()
    if (kept.isEmpty()) return Copied.Refused(NOTHING)
    if (kept.codePointCount(0, kept.length) > MAX_TODO_CHARS) {
        return Copied.Refused("${if (item > 0) "那一點" else "那一則"}超過 $MAX_TODO_CHARS 字，一件待辦放不下，沒有記。")
    }
    return Copied.Text(kept)
}
