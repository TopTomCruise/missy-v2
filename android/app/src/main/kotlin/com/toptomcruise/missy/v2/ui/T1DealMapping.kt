package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.draft.MISSY_CLOSE_PREFIX
import com.toptomcruise.missy.v2.data.draft.LetterBody
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.data.deal.DealUpdateOverlayKind
import com.toptomcruise.missy.v2.data.deal.DealUpdateSkippedItem
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.domain.PROGRESS_ITEMS
import com.toptomcruise.missy.v2.data.domain.progressTermDisplay
import com.toptomcruise.missy.v2.DealUpdateApplySkipReason
import com.toptomcruise.missy.v2.data.state.DealFactState
import com.toptomcruise.missy.v2.data.state.DealFactSourceUi
import com.toptomcruise.missy.v2.data.state.DealFactUi
import com.toptomcruise.missy.v2.data.state.DealSummaryUi
import com.toptomcruise.missy.v2.data.state.DealTodoUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.localSourceRef
import java.time.ZoneId

/** 票 #539：一筆案情事實（含多場會議完整原話與逐字稿可用性）轉成畫面資料。 */
internal fun dealFactView(
    fact: DealFactUi,
    zone: ZoneId,
    toSync: (MutationSyncUi) -> MutationSyncView = { MutationSyncView() },
): DealFactView {
    val allUi = fact.sources.ifEmpty { listOfNotNull(fact.source) }
    val multi = allUi.size > 1
    fun mapSource(source: DealFactSourceUi): DealFactSourceView {
        val quote = source.quote.trim('「', '」')
        if (source.isBusinessSupplement) {
            return DealFactSourceView(
                quote = quote,
                chip = "你補充的",
                isBusinessSupplement = true,
                timeLabel = source.occurredAtMs?.let { T1Format.dateTime(it, zone) }.orEmpty(),
            )
        }
        val tc = if (source.startMs > 0) T1Format.timecode(source.startMs) else ""
        val date = source.occurredAtMs?.let { T1Format.date(it) }.orEmpty()
        val chip = when {
            multi && date.isNotBlank() && tc.isNotBlank() -> "$date $tc"
            multi && date.isNotBlank() -> date
            tc.isNotBlank() -> "會議 $tc"
            else -> "會議"
        }
        val ref = if (source.transcriptAvailable && source.recordingId.isNotBlank()) {
            localSourceRef {
                deviceId = source.deviceId
                recordingId = source.recordingId
                startMs = source.startMs
                endMs = if (source.endMs > source.startMs) source.endMs else source.startMs
                localDigest = source.localDigest
                excerpt = quote
            }
        } else {
            null
        }
        return DealFactSourceView(
            quote = quote,
            chip = chip,
            sourceRef = ref,
            timecode = tc.ifBlank { "00:00" },
            transcriptAvailable = source.transcriptAvailable && ref != null,
            transcriptCleared = !source.transcriptAvailable,
        )
    }
    val mapped = allUi.map(::mapSource)
    return DealFactView(
        factId = fact.factId,
        text = fact.text,
        state = when (fact.state) {
            DealFactState.CONFIRMED -> DealFactStateUi.CONFIRMED
            else -> DealFactStateUi.CUSTOMER_HOPE
        },
        source = mapped.firstOrNull(),
        asksNow = fact.asksNow,
        laterUntilMs = fact.laterUntilMs,
        actions = fact.actions,
        sync = fact.sync?.let(toSync),
        sources = mapped,
    )
}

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
        autoActions = summary.autoActions,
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
    missyEvidence = todo.closeSource?.takeIf { it.suggestionId.startsWith(MISSY_CLOSE_PREFIX) }?.quote.orEmpty(),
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
        item.hasSetProgress() -> progressItemView(item.setProgress, deal)
        else -> DealUpdateItemView(DealUpdateItemKindUi.ADD_FACT, "", "")
    }

private fun progressLabel(itemId: String): String = PROGRESS_ITEMS.firstOrNull { it.id == itemId }?.label ?: "一項推進"

private fun termText(value: com.toptomcruise.missy.v2.DealTermValue): String =
    progressTermDisplay(value) { dueLabelOf(it.toString()) }

/** 票 #413：建議勾一項或填一個條件；[DealUpdateItemView.targetText] 有值＝已經填了不一樣的，兩個都列出來選。 */
private fun progressItemView(
    wanted: com.toptomcruise.missy.v2.DealUpdateSetProgress,
    deal: DealSummaryView?,
): DealUpdateItemView {
    val label = progressLabel(wanted.itemId)
    val next = if (wanted.hasValue()) termText(wanted.value) else null
    val local = deal?.progress?.entries?.get(wanted.itemId)
    // 建議帶的版本比本機新：別台改過、這台還沒讀到。不能當成沒填過，不然會不問就蓋掉。
    val stale = next != null && (local?.revision ?: 0L) < wanted.baseRevision
    val current = local?.takeIf { !stale && next != null && it.hasValue() && it.value != wanted.value }
    return DealUpdateItemView(
        DealUpdateItemKindUi.SET_PROGRESS,
        if (next == null) "勾選「$label」" else "$label：$next",
        wanted.quote,
        newText = next,
        targetText = current?.let { termText(it.value) },
        stale = stale,
    )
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
        item.hasSetProgress() -> view(
            DealUpdateItemKindUi.SET_PROGRESS,
            progressLabel(item.setProgress.itemId),
            if (item.setProgress.hasValue()) termText(item.setProgress.value) else null,
        )
        else -> view(DealUpdateItemKindUi.ADD_FACT)
    }
}

/** 套用時沒套用的項目，照實說是哪一件、為什麼。 */
internal fun dealUpdateSkippedViews(
    skipped: List<DealUpdateSkippedItem>,
    deal: DealSummaryView?,
    repository: MissyRepository?,
): List<DealUpdateSkippedView> =
    skipped.map { item ->
        val text = when (item.kind) {
            DealUpdateOverlayKind.REPLACE_FACT ->
                deal?.facts?.firstOrNull { it.factId == item.targetId }?.text ?: "一項案情"
            DealUpdateOverlayKind.CLOSE_TODO,
            DealUpdateOverlayKind.UPDATE_TODO ->
                deal?.todos?.firstOrNull { it.todoId == item.targetId }?.text ?: "一張待辦"
            DealUpdateOverlayKind.ANSWER_PENDING ->
                repository?.pendingQuestion(item.targetId) ?: item.quote.ifBlank { "一則待查" }
            DealUpdateOverlayKind.REVISE_LETTER ->
                repository?.letterForDealUpdate(item.targetId)?.let(::statusLetterLabel) ?: "一封信稿"
            DealUpdateOverlayKind.RENAME_BRAND ->
                repository?.knownBrands()?.firstOrNull { it.id == item.targetId }?.name ?: "品牌名稱"
            DealUpdateOverlayKind.SET_EXPECTED_CLOSE -> "預期成交日"
            DealUpdateOverlayKind.SET_PROGRESS -> progressLabel(item.targetId)
            else -> item.quote.ifBlank { "一項新案情" }
        }
        val targetPresent =
            item.targetId.isNotEmpty() && deal?.todos?.any { it.todoId == item.targetId } == true
        val reason = when {
            item.kind == DealUpdateOverlayKind.UPDATE_TODO && !targetPresent ->
                "這件待辦已經不在了"
            item.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_CHANGED ->
                if (item.kind == DealUpdateOverlayKind.REVISE_LETTER ||
                    item.kind == DealUpdateOverlayKind.RENAME_BRAND ||
                    item.kind == DealUpdateOverlayKind.SET_EXPECTED_CLOSE ||
                    item.kind == DealUpdateOverlayKind.SET_PROGRESS
                ) {
                    "你已經改過，以你的版本為準，這次沒有套用"
                } else {
                    "已經在別處改過，這次沒有套用"
                }
            item.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_TARGET_NOT_IN_DEAL ->
                "已經不在這個商機，這次沒有套用"
            item.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_PENDING_ALREADY_ANSWERED ->
                "這個待查已經回答過了"
            item.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_LETTER_UNAVAILABLE ->
                "這封信已經不能改了"
            item.reason == DealUpdateApplySkipReason.DEAL_UPDATE_APPLY_SKIP_REASON_BRAND_NAME_TAKEN ->
                "已經有同名的品牌"
            else -> "這次沒有套用"
        }
        DealUpdateSkippedView(text, reason)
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
