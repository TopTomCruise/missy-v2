package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ProgressAsk
import com.toptomcruise.missy.v2.ProgressAskIntent
import com.toptomcruise.missy.v2.ProgressAskStatus
import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.ProgressAskListResult
import com.toptomcruise.missy.v2.data.state.ProgressAskWriteResult
import com.toptomcruise.missy.v2.data.state.answerProgressAsk
import com.toptomcruise.missy.v2.data.state.listProgressAsks
import com.toptomcruise.missy.v2.data.state.undoProgressAsk
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.Job

/**
 * 票 #543：對話框裡的推進提問控制器。
 * 正本在雲端：打開對話框（或重開 App 後打開對話框）會向雲端拉回最新題目與狀態；
 * 回答與復原沿用同一版編號重送以保冪等。
 */
internal class ProgressAskController(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val onMutated: (MissyRepository) -> Unit,
    private val clock: () -> Long,
) {
    private var items: List<ProgressAskView> = emptyList()
    private val mutationIds = mutableMapOf<String, String>()
    private var busy = false
    private var notice: String? = null
    private var refreshing = false

    fun reset() {
        items = emptyList()
        mutationIds.clear()
        busy = false
        notice = null
        refreshing = false
    }

    fun views(): List<ProgressAskView> = items
    fun isBusy(): Boolean = busy
    fun currentNotice(): String? = notice
    fun mergeInto(base: ChatView): ChatView =
        base.copy(progressAsks = items, busy = base.busy || busy, notice = notice ?: base.notice)

    fun refresh() {
        val data = repository() ?: return
        if (!online() || refreshing) return
        refreshing = true
        launchBound {
            try {
                when (val result = data.listProgressAsks()) {
                    is ProgressAskListResult.Ok -> {
                        if (repository() !== data) return@launchBound
                        items = result.questions.map { it.toView() }
                        rebuild()
                    }
                    is ProgressAskListResult.Failed -> Unit // 舊版雲端或暫時失敗時不擋住一般對話。
                }
            } finally {
                if (repository() === data) refreshing = false
            }
        }
    }

    fun answer(questionId: String, intent: ProgressAskIntent, text: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        val current = items.firstOrNull { it.questionId == questionId } ?: return
        val key = "$questionId|answer|${intent.name}|${current.revision}"
        val mutationId = mutationIds.getOrPut(key) { "pa_" + UUID.randomUUID().toString().replace("-", "") }
        val today = Instant.ofEpochMilli(clock()).atZone(TAIPEI).toLocalDate().toString()
        busy = true
        notice = null
        rebuild()
        launchBound {
            val result = data.answerProgressAsk(questionId, intent, text, current.revision, mutationId, today)
            if (repository() !== data) return@launchBound
            busy = false
            when (result) {
                is ProgressAskWriteResult.Saved -> {
                    mutationIds.remove(key)
                    val updated = result.result.question.toView()
                    replaceItem(updated)
                    onMutated(data)
                }
                is ProgressAskWriteResult.Conflict -> {
                    mutationIds.remove(key)
                    result.current?.let { replaceItem(it.toView()) } ?: refresh()
                    notice = "剛在別處改過，先顯示最新的"
                }
                is ProgressAskWriteResult.Failed -> notice = result.message
            }
            rebuild()
        }
    }

    fun undo(questionId: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        val current = items.firstOrNull { it.questionId == questionId } ?: return
        val key = "$questionId|undo|${current.revision}"
        val mutationId = mutationIds.getOrPut(key) { "pau_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        notice = null
        rebuild()
        launchBound {
            val result = data.undoProgressAsk(questionId, current.revision, mutationId)
            if (repository() !== data) return@launchBound
            busy = false
            when (result) {
                is ProgressAskWriteResult.Saved -> {
                    mutationIds.remove(key)
                    val updated = result.result.question.toView()
                    replaceItem(updated)
                    onMutated(data)
                }
                is ProgressAskWriteResult.Conflict -> {
                    mutationIds.remove(key)
                    result.current?.let { replaceItem(it.toView()) } ?: refresh()
                    notice = "剛在別處改過，先顯示最新的"
                }
                is ProgressAskWriteResult.Failed -> notice = result.message
            }
            rebuild()
        }
    }

    fun confirmWon(dealId: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        val base = data.dealRevision(dealId) ?: return
        val key = "won|$dealId|$base"
        val mutationId = mutationIds.getOrPut(key) { "paw_" + UUID.randomUUID().toString().replace("-", "") }
        busy = true
        notice = null
        rebuild()
        launchBound {
            val result = data.changeDealStage(dealId, DealPhase.WON, base, mutationId)
            if (repository() !== data) return@launchBound
            busy = false
            when (result) {
                is DealWriteResult.Saved -> {
                    mutationIds.remove(key)
                    items = items.map {
                        if (it.dealId == dealId && it.needsWonConfirm) {
                            it.copy(needsWonConfirm = false, stageChangeLabel = "已標成成交")
                        } else it
                    }
                    notice = "已標成成交"
                    onMutated(data)
                }
                is DealWriteResult.Conflict -> {
                    mutationIds.remove(key)
                    notice = "剛在別處改過，先顯示最新的"
                }
                is DealWriteResult.Failed -> notice = result.message
            }
            rebuild()
        }
    }

    private fun replaceItem(updated: ProgressAskView) {
        val exists = items.any { it.questionId == updated.questionId }
        items = if (exists) items.map { if (it.questionId == updated.questionId) updated else it } else items + updated
    }

    private companion object {
        val TAIPEI: ZoneId = ZoneId.of("Asia/Taipei")
    }
}

private fun formatIsoDateLabel(iso: String): String = runCatching {
    val d = LocalDate.parse(iso.take(10))
    "${d.monthValue}月${d.dayOfMonth}日"
}.getOrDefault(iso)

internal fun ProgressAsk.toView(): ProgressAskView {
    val sourceDate = if (hasSource() && source.hasOccurredAt()) {
        T1Format.date(Instant.ofEpochSecond(source.occurredAt.seconds).atZone(ZoneId.of("Asia/Taipei")).toLocalDate())
    } else ""
    val sourceQuote = if (hasSource()) source.quote else ""
    val sourceTimecode = when {
        sourceQuote.isNotBlank() -> if (sourceDate.isNotBlank()) "$sourceDate 原話" else "看原話"
        draftId.isNotBlank() -> "看會議"
        else -> ""
    }
    val dateLabel = when {
        hasAnsweredAt() -> T1Format.date(Instant.ofEpochSecond(answeredAt.seconds).atZone(ZoneId.of("Asia/Taipei")).toLocalDate())
        askedDate.isNotBlank() -> formatIsoDateLabel(askedDate)
        else -> ""
    }
    val stageChangeLabel = if (appliedStage != 0 && previousStage != 0 && appliedStage != previousStage) {
        "${stageLabelOf(previousStage)} → ${stageLabelOf(appliedStage)}"
    } else ""
    val todoDueLabel = suggestedTodoDue.takeIf { it.isNotBlank() }?.let(::formatIsoDateLabel).orEmpty()
    val recordedText = if (status == ProgressAskStatus.PROGRESS_ASK_STATUS_ANSWERED) resultSummary else ""
    return ProgressAskView(
        questionId = questionId,
        dealId = dealId,
        brandName = brandName,
        dealName = dealName,
        draftId = draftId,
        question = question,
        reason = reason,
        options = optionsList.map { ProgressAskOptionView(it.intent, it.label) },
        sourceTimecode = sourceTimecode,
        sourceQuote = sourceQuote,
        sourceDateLabel = sourceDate,
        status = status,
        answerIntent = answerIntent,
        answerText = answerText,
        todoText = suggestedTodoText,
        todoDueLabel = todoDueLabel,
        recordedText = recordedText,
        stageChangeLabel = stageChangeLabel,
        needsWonConfirm = needsWonConfirm,
        dateLabel = dateLabel,
        resultSummary = resultSummary,
        canUndo = canUndo,
        revision = revision.coerceAtLeast(1L),
    )
}
