package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.deal.DealPhase
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.deal.toPhase
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 票 #395：商機頁「階段紀錄」面板的狀態（由 T1Presenter 接線）；寫法照 [DealNameController] 的改名。 */
internal class DealStageController(
    private val repository: () -> MissyRepository?,
    private val page: () -> BrandPageUi?,
    private val currentScreen: () -> T1Screen,
    private val openedDealId: () -> String?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    private var panel: DealStagePanelView? = null
    private var panelSeq = 0
    /** 改階段要帶的版本。 */
    private var panelRevision: Long? = null
    private val mutationIds = mutableMapOf<String, String>()

    /** 換帳號整組清掉。 */
    fun reset() {
        panel = null
        mutationIds.clear()
    }

    /** 面板跟著打開它的那一頁；換了頁就收掉，晚到的結果認不到它。 */
    fun panelView(): DealStagePanelView? {
        panel = panel?.takeIf { currentScreen() == T1Screen.Deal && openedDealId() == it.dealId }
        return panel?.copy(online = online())
    }

    fun open() {
        val data = repository() ?: return
        val deal = page()?.deals?.firstOrNull { it.dealId == openedDealId() } ?: return
        if (currentScreen() != T1Screen.Deal) return
        // 版本認打開面板當下看到的；之後別處改過就會撞版本，不會蓋掉。
        panelRevision = data.dealRevision(deal.dealId)
        panel = DealStagePanelView(++panelSeq, deal.dealId, deal.stage, online())
        rebuild()
    }

    /** 送出中也能關：關掉只是不再跟著畫面，重送沿用同一個編號，不會多記。 */
    fun close() {
        panel = null
        rebuild()
    }

    fun submit(stage: DealPhase) {
        val data = repository() ?: return
        val open = panel ?: return
        if (open.busy || !online() || stage == open.current) return
        val base = panelRevision
        if (base == null) {
            panel = open.copy(error = DealWriteResult.STAGE_FAILED)
            rebuild()
            return
        }
        // 同一版改到同一階沿用同一個編號：回應遺失後再按不會多記一筆。
        val key = "${open.dealId}|$base|$stage"
        val mutationId = mutationIds.getOrPut(key) { "deal_stage_" + UUID.randomUUID().toString().replace("-", "") }
        panel = open.copy(busy = true, error = null)
        rebuild()
        launchBound launch@{
            val result = data.changeDealStage(open.dealId, stage, base, mutationId)
            if (repository() !== data) return@launch
            if (result !is DealWriteResult.Failed) mutationIds.remove(key)
            val current = panel?.takeIf { it.token == open.token }
            if (current == null) {
                if (result !is DealWriteResult.Saved) notify("階段沒有改成")
                return@launch
            }
            panel = when (result) {
                is DealWriteResult.Saved -> null
                is DealWriteResult.Conflict -> {
                    panelRevision = result.latest.revision
                    val latest = result.latest.stage.toPhase()
                    current.copy(busy = false, current = latest, conflict = latest)
                }
                is DealWriteResult.Failed -> current.copy(busy = false, error = result.message)
            }
            rebuild()
        }
    }
}
