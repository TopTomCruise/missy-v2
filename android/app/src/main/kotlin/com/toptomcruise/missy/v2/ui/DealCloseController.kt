package com.toptomcruise.missy.v2.ui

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

    /** 換帳號整組清掉。 */
    fun reset() {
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
        panel = ExpectedClosePanelView(++panelSeq, deal.dealId, close.date, close.basis.quote, today(), online())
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
        if (open.busy || !online() || date == open.current) return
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
                notifyUndo(if (date.isEmpty()) "清掉了" else "改成 ${T1Format.date(LocalDate.parse(date))}了", token)
                return@launch
            }
            if (current == null) {
                notify("預期成交日沒有改成")
                return@launch
            }
            panel = when (result) {
                is CloseWriteResult.Conflict -> {
                    panelRevision = result.close.revision
                    current.copy(busy = false, current = result.close.date, quote = result.close.basis.quote, conflict = true)
                }
                is CloseWriteResult.Failed -> current.copy(busy = false, error = result.message)
                is CloseWriteResult.Saved -> null
            }
            rebuild()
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
