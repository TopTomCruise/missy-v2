package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.brand.BrandCreateResult
import com.toptomcruise.missy.v2.data.brand.BrandRenameResult
import com.toptomcruise.missy.v2.data.brand.BrandUndoResult
import com.toptomcruise.missy.v2.data.brand.UNNAMED_BRAND_NAME
import com.toptomcruise.missy.v2.data.chat.CloudRead
import com.toptomcruise.missy.v2.data.deal.BrandNameResult
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.undoCreateBrand
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class BrandSeen(val name: String, val revision: Long)

/** 票 #366：品牌清單與新增／改名面板的狀態（由 T1Presenter 接線）。 */
internal class BrandNameController(
    private val repository: () -> MissyRepository?,
    private val currentScreen: () -> T1Screen,
    private val currentBrandId: () -> String?,
    private val currentBrandName: () -> String,
    private val online: () -> Boolean,
    private val openBrand: (String) -> Unit,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    val import = BrandImportController(repository, online, launchBound, rebuild, notify)
    private var panel: BrandNamePanelView? = null
    private var panelSeq = 0
    /** 改名要帶的版本。 */
    private var panelRevision: Long? = null
    private val createRequestIds = mutableMapOf<String, String>()
    private val renameMutationIds = mutableMapOf<String, String>()

    /** 換帳號整組清掉。 */
    fun reset() {
        import.reset()
        panel = null
        createRequestIds.clear()
        renameMutationIds.clear()
    }

    fun list(): BrandListView {
        val read = repository()?.brandListRead?.value
        return BrandListView(
            rows = rows(dealsReady = read?.dealsReady == true),
            ready = read?.brandsReady == true,
            loading = (read?.loading ?: 0) > 0,
            import = import.view(),
        )
    }

    /** 面板跟著打開它的那一頁；換了頁或換了品牌就收掉，晚到的結果認不到它。 */
    fun panelView(): BrandNamePanelView? {
        panel = panel?.takeIf { open ->
            if (open.fromChat) {
                true
            } else if (open.brandId == null) {
                currentScreen() == T1Screen.BrandList
            } else {
                currentScreen() == T1Screen.Brand && currentBrandId() == open.brandId
            }
        }
        return panel?.takeUnless { it.fromChat }?.let(::withOthers)
    }

    /** 對話卡片打開的改名面板。 */
    fun chatPanelView(): BrandNamePanelView? = panel?.takeIf { it.fromChat }?.let(::withOthers)

    private fun withOthers(open: BrandNamePanelView) =
        open.copy(online = online(), others = rows(dealsReady = false).filter { it.brandId != open.brandId })

    fun openNew() {
        if (repository() == null || currentScreen() != T1Screen.BrandList) return
        panelRevision = null
        panel = BrandNamePanelView(++panelSeq, null, "", emptyList(), online())
        rebuild()
    }

    /** [fromChat]＝對話卡片上點名稱的那一家（面板畫在對話裡）；null＝品牌頁正在看的這一家。 */
    fun openRename(fromChat: String? = null) {
        val data = repository() ?: return
        val id = fromChat ?: currentBrandId()
        if (id == null || (fromChat == null && currentScreen() != T1Screen.Brand)) return
        val name = if (fromChat == null) currentBrandName() else seen(id)?.name ?: return
        // 版本認打開面板當下看到的名字；之後別處改過就會撞版本，不會蓋掉。
        panelRevision = data.brandRevision(id)
        panel = BrandNamePanelView(
            token = ++panelSeq,
            brandId = id,
            initialName = if (name == UNNAMED_BRAND_NAME) "" else name,
            others = emptyList(),
            online = online(),
            fromChat = fromChat != null,
        )
        rebuild()
    }

    /** 換頁時順手收掉面板（呼叫的人自己重畫）。 */
    fun dismiss() {
        panel = null
    }

    /** 送出中也能關：關掉只是不再跟著跳頁，重送沿用同一個編號，不會多建或重改。 */
    fun close() {
        dismiss()
        rebuild()
    }

    fun submit(name: String) {
        val data = repository() ?: return
        val open = panel ?: return
        if (open.busy || !online()) return
        // 票 #442：貼的是一整串，就改走匯入名單；什麼都還沒建。
        if (open.brandId == null && looksLikeList(name)) {
            // 上一份還在寫：面板留著，貼的字不丟。
            if (import.writing) {
                panel = open.copy(error = BUSY_WRITING)
                rebuild()
                return
            }
            panel = null
            import.start(name)
            return
        }
        val normalized = when (val checked = BrandNameRules.normalize(name)) {
            is BrandNameResult.Ok -> checked.name
            is BrandNameResult.Invalid -> {
                panel = open.copy(error = BrandNameRules.errorMessage(checked.problem))
                rebuild()
                return
            }
        }
        // 沒改名字就只是關掉。
        if (open.brandId != null && normalized == (open.conflictName ?: open.initialName)) {
            close()
            return
        }
        panel = open.copy(busy = true, error = null)
        rebuild()
        if (open.brandId == null) {
            create(data, open.token, normalized)
        } else {
            rename(data, open.token, open.brandId, normalized)
        }
    }

    /** 票 #374：對話先看有沒有同名；先重讀一次清單（別處剛建的也算），讀不到就看手機現有的。 */
    suspend fun sameNameAs(name: String): List<BrandRowView> {
        val data = repository() ?: return emptyList()
        data.refreshBrandCatalog()
        return rows(dealsReady = false).filter { BrandNameRules.sameName(it.name, name) }
    }

    /** 票 #374：對話建立品牌走這裡；編號由那則訊息算出來，重送不會多建。 */
    suspend fun createFromChat(requestId: String, rawName: String): BrandCreateResult =
        repository()?.createBrand(requestId, rawName) ?: BrandCreateResult.Failed(BrandCreateResult.UNAVAILABLE)

    /** 票 #419：查詢拿出的品牌手機清單上沒有時，跟雲端重讀品牌清單。 */
    suspend fun fetch(data: MissyRepository): CloudRead = if (data.refreshBrandCatalog()) CloudRead.DONE else CloudRead.FAILED

    /** 票 #380：手機現在看到的名稱與版本；清單或版本還沒有就是 null。 */
    fun seen(brandId: String): BrandSeen? {
        val revision = repository()?.brandRevision(brandId) ?: return null
        val name = rows(dealsReady = false).firstOrNull { it.brandId == brandId }?.name ?: return null
        return BrandSeen(name, revision)
    }

    /** 票 #380：對話的改名與它的復原；[mutationId] 由那張卡算出來，重送不會改兩次。 */
    suspend fun renameFromChat(brandId: String, name: String, base: Long, mutationId: String): BrandRenameResult =
        repository()?.renameBrand(brandId, name, base, mutationId, learnTerms = false)
            ?: BrandRenameResult.Failed(BrandRenameResult.UNAVAILABLE)

    /** 票 #374：品牌卡上的「復原」。 */
    suspend fun undoFromChat(brandId: String): BrandUndoResult =
        repository()?.undoCreateBrand(brandId) ?: BrandUndoResult.Failed(BrandUndoResult.UNAVAILABLE)

    private fun rows(dealsReady: Boolean): List<BrandRowView> =
        repository()?.brandList().orEmpty().map { entry ->
            // 本機沒有商機不代表沒有：清單讀到過才寫 0。
            BrandRowView(
                entry.brandId,
                entry.name,
                entry.dealCount.takeIf { it > 0 || dealsReady },
                entry.standing.stage,
                entry.standing.section,
                entry.lastContact,
            )
        }

    private fun create(data: MissyRepository, token: Int, name: String) {
        // 同一個名字沿用同一個 request_id：回應遺失、關掉重開再按都不會多建。
        val requestId = createRequestIds.getOrPut(name) { "brand_req_" + UUID.randomUUID().toString().replace("-", "") }
        launchBound launch@{
            val result = data.createBrand(requestId, name)
            if (repository() !== data) return@launch
            if (result is BrandCreateResult.Created) createRequestIds.remove(name)
            val open = panel?.takeIf { it.token == token }
            if (open == null) {
                if (result is BrandCreateResult.Failed) notify("「$name」沒有建立成功")
                return@launch
            }
            when (result) {
                is BrandCreateResult.Created -> {
                    panel = null
                    openBrand(result.brand.brandId)
                }
                is BrandCreateResult.Failed -> panel = open.copy(busy = false, error = result.message)
            }
            rebuild()
        }
    }

    private fun rename(data: MissyRepository, token: Int, id: String, name: String) {
        val known = panelRevision
        launchBound launch@{
            // 這個品牌還不在目錄快取裡（只從案子或草稿看到）：先補目錄拿版本。
            val base = known ?: run {
                data.refreshBrandCatalog()
                data.brandRevision(id)
            }
            if (repository() !== data) return@launch
            if (base == null) {
                panel = panel?.let {
                    if (it.token == token) it.copy(busy = false, error = BrandRenameResult.UNAVAILABLE) else it
                }
                rebuild()
                return@launch
            }
            val key = "$id|$base|$name"
            val mutationId = renameMutationIds.getOrPut(key) { "brand_rename_" + UUID.randomUUID().toString().replace("-", "") }
            val result = data.renameBrand(id, name, base, mutationId)
            if (repository() !== data) return@launch
            if (result !is BrandRenameResult.Failed) renameMutationIds.remove(key)
            val open = panel?.takeIf { it.token == token }
            if (open == null) {
                if (result !is BrandRenameResult.Renamed) notify("「$name」沒有改成")
                return@launch
            }
            panel = when (result) {
                BrandRenameResult.Renamed -> null
                is BrandRenameResult.Conflict -> {
                    panelRevision = result.latest.revision
                    open.copy(busy = false, conflictName = result.latest.displayName)
                }
                is BrandRenameResult.Failed -> open.copy(busy = false, error = result.message)
            }
            rebuild()
        }
    }
}
