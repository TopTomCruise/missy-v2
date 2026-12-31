package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.deal.DealShortNameRules
import com.toptomcruise.missy.v2.data.deal.DealWriteResult
import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.dealSummary
import com.toptomcruise.missy.v2.data.state.localDeal
import com.toptomcruise.missy.v2.data.state.localDeals
import com.toptomcruise.missy.v2.data.state.readChatDeal
import com.toptomcruise.missy.v2.data.state.refreshBrandDeals
import com.toptomcruise.missy.v2.data.state.undoCreateDeal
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
            if (open.fromChat) {
                true
            } else if (open.dealId == null) {
                currentScreen() == T1Screen.Brand && currentBrandId() == open.brandId
            } else {
                currentScreen() == T1Screen.Deal && openedDealId() == open.dealId
            }
        }
        return panel?.takeUnless { it.fromChat }?.let { open -> open.copy(online = online(), others = others(open.dealId)) }
    }

    /** 對話卡片打開的改名面板。 */
    fun chatPanelView(): DealNamePanelView? = panel?.takeIf { it.fromChat }?.let { open ->
        val others = repository()?.localDeals(open.brandId).orEmpty()
            .filter { it.dealId != open.dealId && it.shortName.isNotBlank() }
            .map { DealOptionView(it.dealId, it.shortName) }
        open.copy(online = online(), others = others)
    }

    fun openNew() {
        val brand = page() ?: return
        if (currentScreen() != T1Screen.Brand || brand.brandId != currentBrandId()) return
        panelRevision = null
        panel = DealNamePanelView(++panelSeq, brand.brandId, brand.brandDisplayName, null, "", emptyList(), online())
        rebuild()
    }

    /** [fromChat]＝對話卡片上點名稱的那一案（面板畫在對話裡）；null＝商機頁正在看的這一案。 */
    fun openRename(fromChat: String? = null) {
        val data = repository() ?: return
        if (fromChat != null) {
            val deal = data.localDeal(fromChat) ?: return
            open(data, deal.brandId, deal.brandDisplayName, deal.dealId, deal.shortName, fromChat = true)
            return
        }
        val brand = page() ?: return
        val deal = brand.deals.firstOrNull { it.dealId == openedDealId() } ?: return
        if (currentScreen() != T1Screen.Deal) return
        open(data, brand.brandId, brand.brandDisplayName, deal.dealId, deal.shortName, fromChat = false)
    }

    private fun open(data: MissyRepository, brandId: String, brandName: String, dealId: String, name: String, fromChat: Boolean) {
        // 版本認打開面板當下看到的；之後別處改過就會撞版本，不會蓋掉。
        panelRevision = data.dealRevision(dealId)
        panel = DealNamePanelView(
            token = ++panelSeq,
            brandId = brandId,
            brandName = brandName,
            dealId = dealId,
            initialName = if (name == UNNAMED_DEAL_NAME) "" else name,
            others = emptyList(),
            online = online(),
            fromChat = fromChat,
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

    // ------------------------------------------------------------ 票 #375：對話開商機、復原也走這裡

    /** 票 #419：查詢拿出的那一案手機沒有時跟雲端讀回來。 */
    suspend fun fetch(data: MissyRepository, dealId: String): CloudRead = data.readChatDeal(dealId)

    /** 對話卡片看到的一案：跟品牌頁同一份本機資料。 */
    fun seen(dealId: String, nowMs: Long): SeenDeal? {
        val data = repository() ?: return null
        val saved = data.localDeal(dealId) ?: return null
        val summary = data.dealSummary(saved.brandId, dealId, nowMs)
        return SeenDeal(
            brandId = saved.brandId,
            shortName = saved.shortName,
            revision = saved.revision,
            row = summary?.let { dealSummaryView(it, emptyList()) { MutationSyncView.Synced } },
            // 寫過往來紀錄（含後來刪掉的）也算。
            filled = saved.notesRevision > 0 || summary != null && (summary.facts.isNotEmpty() || summary.todos.isNotEmpty()),
        )
    }

    /** 同名檢查前先重讀一次（別處剛開的也算）。 */
    suspend fun sameName(brandId: String, name: String): List<String> {
        val data = repository() ?: return emptyList()
        data.refreshBrandDeals(brandId)
        return data.localDeals(brandId).filter { BrandNameRules.sameName(it.shortName, name) }.map { it.dealId }
    }

    /** 跟面板的「建立」同一個資料動作；[mutationId] 由那一句話算出，重送不會多建。 */
    suspend fun createFromChat(brandId: String, name: String, mutationId: String, reuseUnnamed: Boolean = false): DealWriteResult =
        repository()?.createDeal(brandId, name, mutationId, reuseUnnamed) ?: DealWriteResult.Failed(DealWriteResult.CREATE_FAILED)

    /** 對話卡片「復原」改名：跟面板的「改名」同一個資料動作。 */
    suspend fun renameFromChat(dealId: String, name: String, base: Long, mutationId: String): DealWriteResult =
        repository()?.renameDeal(dealId, name, base, mutationId, learnTerms = false) ?: DealWriteResult.Failed(DealWriteResult.RENAME_FAILED)

    suspend fun undoFromChat(dealId: String): BrandUndoResult =
        repository()?.undoCreateDeal(dealId) ?: BrandUndoResult.Failed(BrandUndoResult.UNAVAILABLE)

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

/** [row] 是畫那一列要的資料；[filled]＝底下已經有事實、待辦或往來紀錄。 */
internal data class SeenDeal(
    val brandId: String,
    val shortName: String,
    val revision: Long,
    val row: DealSummaryView?,
    val filled: Boolean,
)
