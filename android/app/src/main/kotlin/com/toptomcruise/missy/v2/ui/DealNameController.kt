package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.deal.DealShortNameRules
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal const val UNNAMED_DEAL_NAME = "未命名商機"

/** 票 #367：品牌頁新增商機、商機頁改名的面板狀態（由 T1Presenter 接線）。 */
internal class DealNameController(
    private val repository: () -> MissyRepository?,
    private val host: T1Actions,
    private val page: () -> BrandPageUi?,
    private val currentScreen: () -> T1Screen,
    private val currentBrandId: () -> String?,
    private val openedDealId: () -> String?,
    private val online: () -> Boolean,
    private val keepStatusText: (dealId: String, text: String) -> Unit,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    private var panel: DealNamePanelView? = null
    private var panelSeq = 0
    /** 改名要帶的版本。 */
    private var panelRevision: Long? = null
    private val createIds = mutableMapOf<String, String>()
    private val renameIds = mutableMapOf<String, String>()

    /** 換帳號整組清掉。 */
    fun reset() {
        panel = null
        createIds.clear()
        renameIds.clear()
    }

    /** 面板跟著打開它的那一頁；換了頁就收掉，晚到的結果認不到它。 */
    fun panelView(): DealNamePanelView? {
        panel = panel?.takeIf { open ->
            if (open.dealId == null) {
                currentScreen() == T1Screen.Brand && currentBrandId() == open.brandId
            } else {
                currentScreen() == T1Screen.Deal && openedDealId() == open.dealId
            }
        }
        return panel?.let { open -> open.copy(online = online(), others = others(open.dealId)) }
    }

    fun openNew() {
        val brand = page() ?: return
        if (currentScreen() != T1Screen.Brand || brand.brandId != currentBrandId()) return
        panelRevision = null
        panel = DealNamePanelView(++panelSeq, brand.brandId, brand.brandDisplayName, null, "", emptyList(), online())
        rebuild()
    }

    fun openRename() {
        val data = repository() ?: return
        val brand = page() ?: return
        val deal = brand.deals.firstOrNull { it.dealId == openedDealId() } ?: return
        if (currentScreen() != T1Screen.Deal) return
        // 版本認打開面板當下看到的；之後別處改過就會撞版本，不會蓋掉。
        panelRevision = data.dealRevision(deal.dealId)
        panel = DealNamePanelView(
            token = ++panelSeq,
            brandId = brand.brandId,
            brandName = brand.brandDisplayName,
            dealId = deal.dealId,
            initialName = if (deal.shortName == UNNAMED_DEAL_NAME) "" else deal.shortName,
            others = emptyList(),
            online = online(),
        )
        rebuild()
    }

    /** 送出中也能關：關掉只是不再跟著跳頁，重送沿用同一個編號，不會多建或重改。 */
    fun close() {
        panel = null
        rebuild()
    }

    fun submit(name: String, status: String) {
        val data = repository() ?: return
        val open = panel ?: return
        if (open.busy || !online()) return
        val trimmed = DealShortNameRules.normalized(name)
        if (!DealShortNameRules.isValid(trimmed)) {
            panel = open.copy(error = "商機名稱最多 ${DealShortNameRules.MAX_CHARS} 字，不可換行")
            rebuild()
            return
        }
        // 沒改名字就只是關掉。
        if (open.dealId != null && trimmed == (open.conflictName ?: open.initialName)) {
            close()
            return
        }
        panel = open.copy(busy = true, error = null)
        rebuild()
        if (open.dealId == null) {
            create(data, open, trimmed, status)
        } else {
            rename(data, open.token, open.dealId, trimmed)
        }
    }

    private fun others(dealId: String?): List<DealOptionView> = page()?.deals.orEmpty()
        .filter { it.dealId != dealId && it.shortName.isNotBlank() }
        .map { DealOptionView(it.dealId, it.shortName) }

    private fun create(data: MissyRepository, from: DealNamePanelView, name: String, status: String) {
        // 同一個品牌同一個名字沿用同一個編號：回應遺失後再按不會多建。
        val key = "${from.brandId}|$name"
        val mutationId = createIds.getOrPut(key) { "deal_new_" + UUID.randomUUID().toString().replace("-", "") }
        launchBound launch@{
            val result = data.createDeal(from.brandId, name, mutationId)
            if (repository() !== data) return@launch
            val open = panel?.takeIf { it.token == from.token }
            if (result !is DealWriteResult.Saved) {
                if (open == null) {
                    notify("「$name」沒有建立成功")
                } else {
                    val message = (result as? DealWriteResult.Failed)?.message ?: DealWriteResult.CREATE_FAILED
                    panel = open.copy(busy = false, error = message)
                }
                rebuild()
                return@launch
            }
            createIds.remove(key)
            val dealId = result.deal.dealId
            if (open == null) {
                // 人已經離開面板：不把畫面拉走，打的狀況留在那一案的「更新狀況」。
                if (status.isNotBlank()) keepStatusText(dealId, status)
                rebuild()
                return@launch
            }
            panel = null
            host.openDeal(dealId)
            if (status.isNotBlank()) {
                // 走現有「更新狀況」：建議要按完成才生效，失敗時字留在那裡可以再送。
                host.openStatusUpdate(dealId)
                host.setStatusUpdateText(status)
                host.submitStatusUpdate()
            }
            rebuild()
        }
    }

    private fun rename(data: MissyRepository, token: Int, dealId: String, name: String) {
        val base = panelRevision
        if (base == null) {
            panel = panel?.copy(busy = false, error = DealWriteResult.RENAME_FAILED)
            rebuild()
            return
        }
        val key = "$dealId|$base|$name"
        val mutationId = renameIds.getOrPut(key) { "deal_rename_" + UUID.randomUUID().toString().replace("-", "") }
        launchBound launch@{
            val result = data.renameDeal(dealId, name, base, mutationId)
            if (repository() !== data) return@launch
            if (result !is DealWriteResult.Failed) renameIds.remove(key)
            val open = panel?.takeIf { it.token == token }
            if (open == null) {
                if (result !is DealWriteResult.Saved) notify("「$name」沒有改成")
                return@launch
            }
            panel = when (result) {
                is DealWriteResult.Saved -> null
                is DealWriteResult.Conflict -> {
                    panelRevision = result.latest.revision
                    open.copy(busy = false, conflictName = result.latest.shortName)
                }
                is DealWriteResult.Failed -> open.copy(busy = false, error = result.message)
            }
            rebuild()
        }
    }
}
