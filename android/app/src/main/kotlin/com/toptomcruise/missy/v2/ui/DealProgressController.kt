package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.DealProgressDecision
import com.toptomcruise.missy.v2.DealTermValue
import com.toptomcruise.missy.v2.data.deal.DealProgressWrites
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.deal.ProgressChange
import com.toptomcruise.missy.v2.data.deal.ProgressWriteResult
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.progressWrites
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 取消勾選、清掉之後的「復原」快訊用這個前綴；不是同步 mutation id。 */
internal const val DEAL_PROGRESS_UNDO_PREFIX = "deal-progress:"

/** 票 #413：商機頁「推進」的寫入（由 T1Presenter 接線）；寫法照 [DealCloseController]。要連網。 */
internal class DealProgressController(
    private val repository: () -> MissyRepository?,
    private val page: () -> BrandPageUi?,
    private val currentScreen: () -> T1Screen,
    private val openedDealId: () -> String?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
    private val notifyUndo: (message: String, token: String) -> Unit,
) {
    private data class Undo(val dealId: String, val itemId: String, val change: ProgressChange, val revision: Long)

    private val mutationIds = mutableMapOf<String, String>()
    private val undoable = mutableMapOf<String, Undo>()

    /** 有一筆送出中：整塊先不給按，回來才知道新版本。 */
    var busy = false
        private set

    /** 換帳號整組清掉。 */
    fun reset() {
        busy = false
        mutationIds.clear()
        undoable.clear()
    }

    private fun openedDeal() =
        page()?.deals?.firstOrNull { it.dealId == openedDealId() }?.takeIf { currentScreen() == T1Screen.Deal }

    /** 勾或取消一項；勾著的時候改備註也走這裡。 */
    fun check(itemId: String, done: Boolean, note: String) {
        val before = openedDeal()?.progress?.entries?.get(itemId)
        val restore = if (!done && before?.done == true) ProgressChange.Check(true, before.note, restore = true) else null
        write(itemId, ProgressChange.Check(done, note), restore, "取消勾選了")
    }

    /** 填一個條件；[value] 是 null＝清掉。 */
    fun saveTerm(itemId: String, value: DealTermValue?) {
        val before = openedDeal()?.progress?.entries?.get(itemId)
        val restore = if (value == null && before?.hasValue() == true) ProgressChange.Term(before.value) else null
        write(itemId, value?.let { ProgressChange.Term(it) } ?: ProgressChange.Clear, restore, "清掉了")
    }

    /** [restore] 不是 null 才給 4 秒復原。版本認畫面上看到的那一版。 */
    private fun write(itemId: String, change: ProgressChange, restore: ProgressChange?, undoMessage: String) {
        val deal = openedDeal() ?: return
        val base = deal.progress?.entries?.get(itemId)?.revision ?: 0
        // 同一版改成同樣的內容沿用同一個編號：回應遺失後再按不會改兩次。
        send("${deal.dealId}|$itemId|$base|${change.hashCode()}", { writes, id -> writes.set(deal.dealId, itemId, change, base, id) }) { result, id ->
            if (result !is ProgressWriteResult.Saved || restore == null) return@send
            val revision = result.progress.entriesList.firstOrNull { it.itemId == itemId }?.revision ?: return@send
            val token = DEAL_PROGRESS_UNDO_PREFIX + id
            undoable[token] = Undo(deal.dealId, itemId, restore, revision)
            notifyUndo(undoMessage, token)
        }
    }

    /** 「忽略」：記下現在看到完成的項目，之後沒有多做完任何一項就不再提。 */
    fun dismiss() {
        val deal = openedDeal() ?: return
        val progress = deal.progress ?: return
        if (progress.suggestion == null) return
        val done = progress.done.toList()
        // 內容不一樣就換編號：會議、診斷格算出來的完成不動版本號，舊編號只會拿回上次的回執（等於沒記）。
        val key = "${deal.dealId}|dismiss|${progress.revision}|${done.sorted().joinToString(",")}"
        send(key, { writes, id -> writes.dismiss(deal.dealId, done, progress.revision, id) })
    }

    private fun send(
        key: String,
        call: suspend (DealProgressWrites, String) -> ProgressWriteResult,
        conflict: String = "剛在別處改過，先顯示最新的",
        after: (ProgressWriteResult, String) -> Unit = { _, _ -> },
    ) {
        val data = repository() ?: return
        if (busy || !online()) return
        val writes = data.progressWrites() ?: return
        val mutationId = mutationIds.getOrPut(key) { newMutationId() }
        busy = true
        rebuild()
        launchBound launch@{
            val result = call(writes, mutationId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is ProgressWriteResult.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is ProgressWriteResult.Saved -> after(result, mutationId)
                is ProgressWriteResult.Conflict -> notify(conflict)
                is ProgressWriteResult.Failed -> notify(result.message)
            }
        }
    }

    /** 草稿頁的建議按了哪一顆；和手動勾填同一條寫入路。 */
    fun decide(dealId: String, draftId: String, itemId: String, decision: DealProgressDecision, baseRevision: Long) {
        val key = "$dealId|candidate|$draftId|$itemId|$decision|$baseRevision"
        val conflict = if (decision == DealProgressDecision.DEAL_PROGRESS_DECISION_RESTORE) {
            "沒有復原：後面已經改過"
        } else {
            "剛在別處改過，先顯示最新的"
        }
        send(key, { writes, id -> writes.decide(dealId, draftId, itemId, decision, baseRevision, id) }, conflict)
    }

    /** 「建議進入下一階」按「確認」：走原本改階段那一條。 */
    fun confirmSuggestion() {
        val data = repository() ?: return
        val deal = openedDeal() ?: return
        val target = deal.progress?.suggestion?.target ?: return
        if (busy || !online()) return
        val base = data.dealRevision(deal.dealId) ?: return notify(DealWriteResult.STAGE_FAILED)
        val key = "${deal.dealId}|stage|$base|$target"
        val mutationId = mutationIds.getOrPut(key) { newMutationId() }
        busy = true
        rebuild()
        launchBound launch@{
            val result = data.changeDealStage(deal.dealId, target, base, mutationId)
            if (repository() !== data) return@launch
            busy = false
            if (result !is DealWriteResult.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is DealWriteResult.Saved -> notify("改到「${target.label()}」了")
                is DealWriteResult.Conflict -> notify("剛在別處改過，先顯示最新的")
                is DealWriteResult.Failed -> notify(result.message)
            }
        }
    }

    fun undo(token: String) {
        val data = repository() ?: return
        val (dealId, itemId, change, revision) = undoable.remove(token) ?: return
        val writes = data.progressWrites() ?: return notify("沒有網路，沒有復原")
        launchBound launch@{
            val result = writes.set(dealId, itemId, change, revision, newMutationId())
            if (repository() !== data) return@launch
            rebuild()
            notify(
                when (result) {
                    is ProgressWriteResult.Saved -> "已復原"
                    is ProgressWriteResult.Conflict -> "沒有復原：後面已經改過"
                    is ProgressWriteResult.Failed -> result.message
                },
            )
        }
    }

    private fun newMutationId(): String = "deal_progress_" + UUID.randomUUID().toString().replace("-", "")
}
