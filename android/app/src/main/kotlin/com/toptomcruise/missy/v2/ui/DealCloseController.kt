package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ExpectedCloseOrigin
import com.toptomcruise.missy.v2.data.deal.CloseWriteResult
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 預期成交日改完的「復原」快訊用這個前綴；不是同步 mutation id。 */
internal const val DEAL_CLOSE_UNDO_PREFIX = "deal-close:"

/** 票 #412：商機頁「預期成交日」面板（由 T1Presenter 接線）；寫法照 [DealStageController]。 */
internal class DealCloseController(
    private val repository: () -> MissyRepository?,
    private val page: () -> BrandPageUi?,
    private val currentScreen: () -> T1Screen,
    private val openedDealId: () -> String?,
    private val online: () -> Boolean,
    private val today: () -> LocalDate,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
    private val notifyUndo: (message: String, token: String) -> Unit,
) {
    private var panel: ExpectedClosePanelView? = null
    private var panelSeq = 0
    /** 送出要帶的版本。 */
    private var panelRevision = 0L
    private val mutationIds = mutableMapOf<String, String>()
    /** 復原快訊還在的那幾次改動：商機與改完的版本。 */
    private val undoable = mutableMapOf<String, Pair<String, Long>>()

    /** 「改用」「略過」送出中。 */
    var deciding = false
        private set

    /** 換帳號整組清掉。 */
    fun reset() {
        deciding = false
        panel = null
        mutationIds.clear()
        undoable.clear()
    }

    /** 面板跟著打開它的那一頁；換了頁就收掉。 */
    fun panelView(): ExpectedClosePanelView? {
        panel = panel?.takeIf { currentScreen() == T1Screen.Deal && openedDealId() == it.dealId }
        return panel?.copy(online = online())
    }

    fun open() {
        val deal = page()?.deals?.firstOrNull { it.dealId == openedDealId() } ?: return
        val close = deal.expectedClose ?: return
        if (currentScreen() != T1Screen.Deal) return
        // 版本認打開面板當下看到的；之後別處改過就會撞版本，不會蓋掉。
        panelRevision = close.revision
        panel = ExpectedClosePanelView(
            ++panelSeq, deal.dealId, close.date, close.basis,
            close.origin == ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY, today(), online(),
        )
        rebuild()
    }

    fun close() {
        panel = null
        rebuild()
    }

    /** [date] 是 YYYY-MM-DD；空字串＝清除。 */
    fun save(date: String) {
        val data = repository() ?: return
        val open = panel ?: return
        // 同一天按在 Missy 估的上面＝就用這天。
        val adopting = open.missy && date.isNotEmpty() && date == open.current
        if (open.busy || !online() || date == open.current && !adopting) return
        val writes = data.expectedCloseWrites() ?: return
        val base = panelRevision
        // 同一版改成同一天沿用同一個編號：回應遺失後再按不會改兩次。
        val key = "${open.dealId}|$base|$date"
        val mutationId = mutationIds.getOrPut(key) { newMutationId() }
        panel = open.copy(busy = true, error = null, conflict = false)
        rebuild()
        launchBound launch@{
            val result = writes.set(open.dealId, date, base, mutationId)
            if (repository() !== data) return@launch
            if (result !is CloseWriteResult.Failed) mutationIds.remove(key)
            val current = panel?.takeIf { it.token == open.token }
            if (result is CloseWriteResult.Saved) {
                if (current != null) panel = null
                val token = DEAL_CLOSE_UNDO_PREFIX + mutationId
                undoable[token] = open.dealId to result.close.revision
                rebuild()
                notifyUndo(
                    when {
                        date.isEmpty() -> "清掉了"
                        adopting -> "${T1Format.monthDay(LocalDate.parse(date))}，算你定的"
                        else -> "改成 ${T1Format.date(LocalDate.parse(date))}了"
                    },
                    token,
                )
                return@launch
            }
            if (current == null) {
                notify("預期成交日沒有改成")
                return@launch
            }
            panel = when (result) {
                is CloseWriteResult.Conflict -> {
                    panelRevision = result.close.revision
                    current.copy(
                        busy = false,
                        current = result.close.date,
                        basis = result.close.basis,
                        missy = result.close.origin == ExpectedCloseOrigin.EXPECTED_CLOSE_ORIGIN_MISSY,
                        conflict = true,
                    )
                }
                is CloseWriteResult.Failed -> current.copy(busy = false, error = result.message)
                is CloseWriteResult.Saved -> null
            }
            rebuild()
        }
    }

    /** 商機頁建議區的「改用」「略過」。 */
    fun decide(adopt: Boolean) {
        val data = repository() ?: return
        val deal = page()?.deals?.firstOrNull { it.dealId == openedDealId() } ?: return
        val close = deal.expectedClose?.takeIf { it.hasSuggestion() } ?: return
        if (currentScreen() != T1Screen.Deal || deciding || !online()) return
        val writes = data.expectedCloseWrites() ?: return
        val draftId = close.suggestion.basis.draftId
        val key = "${deal.dealId}|${close.revision}|$adopt|$draftId"
        val mutationId = mutationIds.getOrPut(key) { newMutationId() }
        deciding = true
        rebuild()
        launchBound launch@{
            val result = writes.decide(deal.dealId, draftId, adopt, close.revision, mutationId)
            if (repository() !== data) return@launch
            deciding = false
            if (result !is CloseWriteResult.Failed) mutationIds.remove(key)
            rebuild()
            when (result) {
                is CloseWriteResult.Saved -> {
                    val token = DEAL_CLOSE_UNDO_PREFIX + mutationId
                    undoable[token] = deal.dealId to result.close.revision
                    val message = if (adopt) {
                        "改成 ${T1Format.date(LocalDate.parse(close.suggestion.date))}了"
                    } else {
                        "先不改，仍是 ${T1Format.date(LocalDate.parse(close.date))}"
                    }
                    notifyUndo(message, token)
                }
                is CloseWriteResult.Conflict -> notify("日期已更新，剛才的更改沒有套用")
                is CloseWriteResult.Failed -> notify(result.message)
            }
        }
    }

    fun undo(token: String) {
        val data = repository() ?: return
        val (dealId, revision) = undoable.remove(token) ?: return
        val writes = data.expectedCloseWrites() ?: return notify("沒有網路，沒有復原")
        launchBound launch@{
            val result = writes.undo(dealId, revision, newMutationId())
            if (repository() !== data) return@launch
            notify(
                when (result) {
                    is CloseWriteResult.Saved -> "已復原"
                    is CloseWriteResult.Conflict -> "沒有復原：後面已經改過"
                    is CloseWriteResult.Failed -> result.message
                },
            )
        }
    }

    private fun newMutationId(): String = "deal_close_" + UUID.randomUUID().toString().replace("-", "")
}
