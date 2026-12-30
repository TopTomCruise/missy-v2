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
import com.toptomcruise.missy.v2.data.state.progressAskQuoteSaid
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
    private var refreshAgain = false
    /** 今天被復原回未答的題目（編號→日期）：首頁上留在原位，不因為不是最新兩題而消失。 */
    private val reopened = mutableMapOf<String, String>()

    fun reset() {
        items = emptyList()
        mutationIds.clear()
        busy = false
        notice = null
        refreshing = false
        refreshAgain = false
        reopened.clear()
    }

    /** 首頁「要你回答」：最新兩題待答、今天答過的，加上今天剛復原的；與對話框是同一份狀態。 */
    fun homeView(): HomeProgressAsks {
        val today = todayIso()
        val newest = items.sortedByDescending { it.askedAtMs }
        val open = newest.filter { it.status == ProgressAskStatus.PROGRESS_ASK_STATUS_ASKED }
            .take(HOME_OPEN_LIMIT).map { it.questionId }.toSet()
        val cards = newest.filter { it.questionId in open || it.answeredDate == today || reopened[it.questionId] == today }
        return HomeProgressAsks(cards, canAct = online() && !busy, notice = notice.takeIf { cards.isNotEmpty() })
    }

    private fun todayIso(): String = Instant.ofEpochMilli(clock()).atZone(TAIPEI).toLocalDate().toString()

    fun views(): List<ProgressAskView> = items
    fun isBusy(): Boolean = busy
    fun currentNotice(): String? = notice
    fun mergeInto(base: ChatView): ChatView =
        base.copy(progressAsks = items, busy = base.busy || busy, notice = notice ?: base.notice)

    fun refresh() {
        val data = repository() ?: return
        if (!online()) return
        if (refreshing) {
            refreshAgain = true // 拉到一半又有新變化（草稿整理好、回到前景）：拉完再拉一次。
            return
        }
        refreshing = true
        notice = null
        launchBound {
            try {
                when (val result = data.listProgressAsks()) {
                    is ProgressAskListResult.Ok -> {
                        val loaded = result.questions.map { view(data, it) }
                        if (repository() !== data) return@launchBound
                        val known = items.associateBy { it.questionId }
                        items = loaded.map { fresh ->
                            // 送出中的回答可能比這次清單新：版號舊的不蓋掉剛做的。
                            val old = known[fresh.questionId]
                            if (old != null && old.revision > fresh.revision) old else fresh.also { noteReopened(old, it) }
                        }
                        rebuild()
                    }
                    is ProgressAskListResult.Failed -> Unit // 舊版雲端或暫時失敗時不擋住一般對話。
                }
            } finally {
                if (repository() === data) {
                    refreshing = false
                    if (refreshAgain) {
                        refreshAgain = false
                        refresh()
                    }
                }
            }
        }
    }

    fun answer(questionId: String, intent: ProgressAskIntent, text: String) {
        val data = repository() ?: return
        if (busy || !online()) return
        val current = items.firstOrNull { it.questionId == questionId } ?: return
        val key = "$questionId|answer|${intent.name}|${current.revision}"
        val mutationId = mutationIds.getOrPut(key) { "pa_" + UUID.randomUUID().toString().replace("-", "") }
        val today = todayIso()
        busy = true
        notice = null
        rebuild()
        launchBound {
            val result = data.answerProgressAsk(questionId, intent, text, current.revision, mutationId, today)
            apply(data, key, result)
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
            apply(data, key, result)
        }
    }

    /** 回答與復原的回應走同一條：成功換成雲端那一題，衝突先顯示最新的，失敗照實說。 */
    private suspend fun apply(data: MissyRepository, key: String, result: ProgressAskWriteResult) {
        val latest = when (result) {
            is ProgressAskWriteResult.Saved -> result.result.question
            is ProgressAskWriteResult.Conflict -> result.current
            is ProgressAskWriteResult.Failed -> null
        }?.let { view(data, it) }
        if (repository() !== data) return
        busy = false
        when (result) {
            is ProgressAskWriteResult.Saved -> {
                mutationIds.remove(key)
                latest?.let(::replaceItem)
                onMutated(data)
            }
            is ProgressAskWriteResult.Conflict -> {
                mutationIds.remove(key)
                latest?.let(::replaceItem) ?: refresh()
                notice = "剛在別處改過，先顯示最新的"
            }
            is ProgressAskWriteResult.Failed -> notice = result.message
        }
        rebuild()
    }

    private suspend fun view(data: MissyRepository, ask: ProgressAsk): ProgressAskView =
        ask.toView(said = data.progressAskQuoteSaid(ask.draftId, ask.source.quote))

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

    private fun noteReopened(old: ProgressAskView?, updated: ProgressAskView) {
        if (old != null && old.answeredDate.isNotBlank() && updated.answeredDate.isBlank()) {
            reopened[updated.questionId] = todayIso()
        }
    }

    private fun replaceItem(updated: ProgressAskView) {
        noteReopened(items.firstOrNull { it.questionId == updated.questionId }, updated)
        val exists = items.any { it.questionId == updated.questionId }
        items = if (exists) items.map { if (it.questionId == updated.questionId) updated else it } else items + updated
    }

    private companion object {
        val TAIPEI: ZoneId = ZoneId.of("Asia/Taipei")
        const val HOME_OPEN_LIMIT = 2
    }
}

private fun formatIsoDateLabel(iso: String): String = runCatching {
    val d = LocalDate.parse(iso.take(10))
    "${d.monthValue}月${d.dayOfMonth}日"
}.getOrDefault(iso)

/** [said]：依據在本機逐字稿對得到，才標「原話」並加引號；否則只是整理出來的文字，寫「看會議」。 */
internal fun ProgressAsk.toView(said: Boolean): ProgressAskView {
    val sourceDate = if (hasSource() && source.hasOccurredAt()) {
        T1Format.date(Instant.ofEpochSecond(source.occurredAt.seconds).atZone(ZoneId.of("Asia/Taipei")).toLocalDate())
    } else ""
    val excerpt = if (hasSource()) source.quote else ""
    val sourceQuote = if (said) excerpt else ""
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
        sourceSummary = if (said) "" else excerpt,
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
        askedAtMs = if (hasAskedAt()) askedAt.seconds * 1_000 else 0L,
        answeredDate = if (hasAnsweredAt()) {
            Instant.ofEpochSecond(answeredAt.seconds).atZone(ZoneId.of("Asia/Taipei")).toLocalDate().toString()
        } else "",
    )
}
