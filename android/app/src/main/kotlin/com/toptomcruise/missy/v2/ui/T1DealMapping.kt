package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.draft.LetterBody
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.DealTodoUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.MutationSyncUi

/** 資料層的一個商機轉成畫面用的樣子；[facts] 與 [toSync] 要看 presenter 手上的狀態，由它給。 */
internal fun dealSummaryView(
    summary: DealSummaryUi,
    facts: List<DealFactView>,
    toSync: (MutationSyncUi) -> MutationSyncView,
): DealSummaryView {
    // 稍後中的希望卡照樣列出來，但不排在待決的位置：只有它被移到其他事實後面；原地改成已確認不換位。
    val ordered = facts.filterNot { it.state == DealFactStateUi.CUSTOMER_HOPE && !it.asksNow } +
        facts.filter { it.state == DealFactStateUi.CUSTOMER_HOPE && !it.asksNow }
    return DealSummaryView(
        dealId = summary.dealId,
        shortName = summary.shortName,
        data = summary.data,
        stage = summary.stage,
        expectedClose = summary.expectedClose,
        progress = summary.progress,
        stageHistory = summary.stageHistory.asReversed().map { change ->
            DealStageChangeView(
                from = change.fromStage.toPhase(),
                to = change.toStage.toPhase(),
                atMs = change.changedAt.seconds * 1_000,
            )
        },
        timeline = summary.timeline,
        appliedUpdates = summary.appliedUpdates,
        meddic = summary.meddic,
        facts = ordered,
        todos = summary.todos.map { dealTodoView(it, toSync) },
    )
}

/** 一件待辦轉成商機頁那一列要的資料（對話卡片也用這一份）。 */
internal fun dealTodoView(todo: DealTodoUi, toSync: (MutationSyncUi) -> MutationSyncView): DealTodoView = DealTodoView(
    todoId = todo.todoId,
    text = todo.text,
    dueLabel = dueLabelOf(todo.dueDate),
    dueDate = todo.dueDate,
    done = todo.done,
    closedByUpdate = todo.closeSource != null,
    justClosedByUpdate = todo.justClosedByUpdate,
    revision = todo.revision,
    actions = todo.actions,
    sync = todo.sync?.let(toSync),
    hasWakeTime = todo.hasWakeTime,
)

/** 一項更新建議轉成畫面的樣子：建議卡、逐項看與往來上的紀錄（票 #396）共用。 */
internal fun dealUpdateItemView(
    item: com.toptomcruise.missy.v2.DealUpdateItem,
    deal: DealSummaryView?,
    repository: MissyRepository?,
): DealUpdateItemView =
    when {
        item.hasAddFact() -> DealUpdateItemView(DealUpdateItemKindUi.ADD_FACT, item.addFact.text, item.addFact.quote)
        item.hasReplaceFact() -> DealUpdateItemView(
            DealUpdateItemKindUi.REPLACE_FACT,
            item.replaceFact.text,
            item.replaceFact.quote,
            targetText = deal?.facts?.firstOrNull { it.factId == item.replaceFact.factId }?.text,
        )
        item.hasCloseTodo() -> {
            val todo = deal?.todos?.firstOrNull { it.todoId == item.closeTodo.todoId }
            DealUpdateItemView(
                DealUpdateItemKindUi.CLOSE_TODO,
                todo?.text ?: "這張待辦已不在這個商機",
                item.closeTodo.quote,
                dueLabel = todo?.dueLabel,
            )
        }
        item.hasAddTodo() -> DealUpdateItemView(
            DealUpdateItemKindUi.ADD_TODO,
            item.addTodo.text,
            item.addTodo.quote,
            dueLabel = dueLabelOf(item.addTodo.dueDate.takeIf { it.isNotBlank() }),
        )
        item.hasAnswerPending() -> DealUpdateItemView(
            DealUpdateItemKindUi.ANSWER_PENDING,
            item.answerPending.answer,
            item.answerPending.quote,
            pendingQuestion = repository?.pendingQuestion(item.answerPending.pendingId),
        )
        item.hasUpdateTodo() -> {
            val todo = deal?.todos?.firstOrNull { it.todoId == item.updateTodo.todoId }
            val nextText = item.updateTodo.text.takeIf { it.isNotBlank() }
            val nextDue = item.updateTodo.dueDate.takeIf { it.isNotBlank() }
            DealUpdateItemView(
                DealUpdateItemKindUi.UPDATE_TODO,
                todo?.text ?: "這件待辦已經不在了",
                item.updateTodo.quote,
                dueLabel = nextDue?.let(::dueLabelOf),
                newText = nextText,
                previousDueLabel = todo?.dueLabel ?: "期限待確認",
            )
        }
        item.hasReviseLetter() -> {
            val revise = item.reviseLetter
            val letter = repository?.letterForDealUpdate(revise.letterId)
            val label = letter?.let(::statusLetterLabel) ?: "一封信稿"
            val changes = buildList {
                if (revise.subject.isNotBlank()) {
                    add(
                        DealUpdateFieldChangeView(
                            label = "主旨",
                            before = letter?.subject?.takeIf { it.isNotBlank() } ?: "（沒有主旨）",
                            after = revise.subject,
                        ),
                    )
                }
                if (revise.body.isNotBlank()) {
                    val before = letter?.let { LetterBody.text(it.paragraphsList.map { paragraph -> paragraph.text }) }
                        ?.takeIf { it.isNotBlank() } ?: "（沒有內文）"
                    add(DealUpdateFieldChangeView(label = "內文", before = before, after = revise.body))
                }
            }
            DealUpdateItemView(
                DealUpdateItemKindUi.REVISE_LETTER,
                label,
                revise.quote,
                reason = revise.reason,
                changes = changes,
            )
        }
        item.hasRenameBrand() -> {
            val rename = item.renameBrand
            val oldName = repository?.knownBrands()?.firstOrNull { it.id == rename.brandId }?.name ?: "目前名稱讀不到"
            DealUpdateItemView(
                DealUpdateItemKindUi.RENAME_BRAND,
                "$oldName → ${rename.newName}",
                rename.quote,
            )
        }
        item.hasSetExpectedClose() -> DealUpdateItemView(
            DealUpdateItemKindUi.SET_EXPECTED_CLOSE,
            "預期成交日改成 ${dueLabelOf(item.setExpectedClose.date)}",
            item.setExpectedClose.quote,
        )
        else -> DealUpdateItemView(DealUpdateItemKindUi.ADD_FACT, "", "")
    }

/**
 * 往來上的更新紀錄（票 #396）：只寫項目自己帶的內容。現在的資料已經是套用後的樣子，不能當「改之前」；
 * 待辦與信稿只拿來認是哪一件，做完或稍後的待辦也認得出來。
 */
internal fun updateRecordItemView(
    item: com.toptomcruise.missy.v2.DealUpdateItem,
    dealId: String,
    repository: MissyRepository?,
): UpdateRecordItemView {
    fun view(kind: DealUpdateItemKindUi, vararg lines: String?) =
        UpdateRecordItemView(kind, lines.filterNotNull().filter { it.isNotBlank() })
    fun todoText(todoId: String) = repository?.recordedTodoText(dealId, todoId) ?: "這件待辦已經不在了"
    fun dueLine(prefix: String, date: String) = date.takeIf { it.isNotBlank() }?.let { "$prefix ${dueLabelOf(it)}" }
    return when {
        item.hasAddFact() -> view(DealUpdateItemKindUi.ADD_FACT, item.addFact.text)
        item.hasReplaceFact() -> view(DealUpdateItemKindUi.REPLACE_FACT, item.replaceFact.text)
        item.hasCloseTodo() -> view(DealUpdateItemKindUi.CLOSE_TODO, todoText(item.closeTodo.todoId))
        item.hasAddTodo() -> view(DealUpdateItemKindUi.ADD_TODO, item.addTodo.text, dueLine("期限", item.addTodo.dueDate))
        item.hasAnswerPending() -> view(DealUpdateItemKindUi.ANSWER_PENDING, item.answerPending.answer)
        item.hasUpdateTodo() -> view(
            DealUpdateItemKindUi.UPDATE_TODO,
            item.updateTodo.text.ifBlank { todoText(item.updateTodo.todoId) },
            dueLine("期限改成", item.updateTodo.dueDate),
        )
        item.hasReviseLetter() -> {
            val revise = item.reviseLetter
            val letter = repository?.letterForDealUpdate(revise.letterId)
            // 主旨這次改了就不在名稱後面再寫一次。
            val label = letter?.let {
                statusLetterLabel(if (revise.subject.isBlank()) it else it.toBuilder().clearSubject().build())
            }
            view(
                DealUpdateItemKindUi.REVISE_LETTER,
                label ?: "一封信稿",
                revise.subject.takeIf { it.isNotBlank() }?.let { "主旨改成：$it" },
                revise.body.takeIf { it.isNotBlank() }?.let { "內文改成：\n$it" },
            )
        }
        item.hasRenameBrand() -> view(DealUpdateItemKindUi.RENAME_BRAND, item.renameBrand.newName)
        item.hasSetExpectedClose() -> view(DealUpdateItemKindUi.SET_EXPECTED_CLOSE, dueLabelOf(item.setExpectedClose.date))
        else -> view(DealUpdateItemKindUi.ADD_FACT)
    }
}

internal fun statusLetterLabel(letter: com.toptomcruise.missy.v2.Letter): String {
    val channel = when (letter.channel) {
        LetterChannel.LETTER_CHANNEL_EMAIL -> "Email 信稿"
        LetterChannel.LETTER_CHANNEL_LINE -> "LINE 信稿"
        else -> "信稿"
    }
    return if (letter.channel == LetterChannel.LETTER_CHANNEL_EMAIL && letter.subject.isNotBlank()) {
        "$channel：${letter.subject}"
    } else {
        channel
    }
}
