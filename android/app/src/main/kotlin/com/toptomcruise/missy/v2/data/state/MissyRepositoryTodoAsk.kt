package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.data.db.saveListedTodos
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 票 #543：拿回 Missy 要問的待辦，寫進同一份本機待辦（首頁、商機頁、對話框讀的都是它）。
 * 離線、舊版雲端或暫時失敗回 null，沿用上次那一份。
 */
suspend fun MissyRepository.refreshTodoAsks(): List<TodoCard>? {
    val api = cloudApi ?: return null
    if (!connectivity.isOnlineNow()) return null
    return try {
        val todos = api.listTodoAsks().todosList
        withContext(Dispatchers.IO) { vault.saveListedTodos(todos) }
        todos
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/**
 * 原句要在這支手機的逐字稿裡找得到，才能標「原話」。雲端只核對得到摘要，
 * 摘要是模型整理過的字。忽略空白；同一個人連續講的幾段接起來看。
 */
suspend fun MissyRepository.todoAskQuoteSaid(draftId: String, quote: String): Boolean = withContext(Dispatchers.IO) {
    val needle = quote.withoutSpaces()
    if (needle.isEmpty()) return@withContext false
    val recordingId = vault.draftRow(draftId)?.recording_id ?: return@withContext false
    val turns = mutableListOf<StringBuilder>()
    var speaker: String? = null
    for (line in vault.transcriptLines(recordingId)) {
        if (turns.isEmpty() || line.speaker_label != speaker) {
            speaker = line.speaker_label
            turns += StringBuilder()
        }
        turns.last().append(line.text.withoutSpaces())
    }
    turns.any { needle in it }
}

private fun String.withoutSpaces(): String = filterNot { it.isWhitespace() }

/** 對話框要排的一件：雲端列出的順序，內容以本機那一張（含 4 秒窗裡的動作）為準。 */
internal data class TodoAskItem(
    val card: TodoCard,
    val brandName: String,
    val dealName: String,
    val dueDate: java.time.LocalDate?,
    val today: java.time.LocalDate,
    val zone: java.time.ZoneId,
    val snoozing: Boolean,
    val actions: com.toptomcruise.missy.v2.data.draft.TodoActionAvailability,
    /** 還在 4 秒窗、什麼都還沒送出的那一筆：復原只要收掉它。 */
    val unsentActionId: String?,
)

/** [shown]＝對話裡出現過的那幾件：雲端不再列出（或離線、剛重開）也照本機那一張排。 */
internal fun MissyRepository.todoAskItems(listedTodos: List<TodoCard>, nowMs: Long, shown: Set<String> = emptySet()): List<TodoAskItem> {
    val zone = zone()
    val today = java.time.Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val unlisted = (shown - listedTodos.map { it.todoId }.toSet()).mapNotNull(vault::todo)
    return (listedTodos + unlisted).mapNotNull { listed ->
        val local = vault.todo(listed.todoId)
        val card = editor.displayTodo(if (local != null && local.revision >= listed.revision) local else listed)
        if (!card.hasAsk()) return@mapNotNull null
        val deal = vault.deal(card.dealId)
        TodoAskItem(
            card = card,
            brandName = deal?.brandDisplayName?.ifBlank { vault.brandNameOf(deal.brandId) }.orEmpty(),
            dealName = deal?.shortName?.ifBlank { card.dealShortName } ?: card.dealShortName,
            dueDate = DueReminder.dueDateOf(card, zone),
            today = today,
            zone = zone,
            snoozing = TodoSnooze.isSnoozing(card, nowMs),
            actions = todoActions(card.todoId),
            unsentActionId = editor.onlineTodoAction(card.todoId)
                ?.takeIf { it.phase == com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase.WAITING_UNDO }?.clientMutationId,
        )
    }
}

/** 這一筆還能復原的動作是不是落在提問待辦上：對話框裡由卡片自己給「復原」。 */
internal fun MissyRepository.isTodoAskAction(clientMutationId: String): Boolean =
    editor.onlineTodoActionById(clientMutationId)?.let { vault.todo(it.todoId)?.hasAsk() } == true
