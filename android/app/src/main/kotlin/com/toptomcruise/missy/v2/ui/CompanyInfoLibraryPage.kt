package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.CompanyInfoAction
import com.toptomcruise.missy.v2.CompanyInfoChoice
import com.toptomcruise.missy.v2.CompanyInfoItem
import com.toptomcruise.missy.v2.ListCompanyInfoResponse
import com.toptomcruise.missy.v2.data.companyinfo.PendingCompanyInfoEdit
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.security.MessageDigest
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay

enum class CompanyInfoPart { LIST, DETAIL, EDIT, DELETED }

enum class CompanyInfoFilter(val label: String) { ALL("全部"), REVIEW("待確認"), ACTIVE("使用中"), DISABLED("已停用") }

enum class CompanyInfoSheet { SOURCE, DELETE, DISCARD }

data class CompanyInfoSearchHits(val query: String, val ids: List<String>)

data class CompanyInfoEditView(
    /** 每開一次修改換一個，打到一半的字才不會串到別次。 */
    val token: Int,
    val baseRevision: Long,
    /** 雲端目前的內容；跟打的字不同才算有修改。 */
    val original: String,
    /** 打開時欄位裡放的字：上次沒存到的那段，或目前內容。 */
    val draft: String,
    val error: String? = null,
    /** 別處改過：連最新內容一起給使用者看。 */
    val changedElsewhere: Boolean = false,
    val saving: Boolean = false,
)

data class CompanyInfoPageView(
    val part: CompanyInfoPart = CompanyInfoPart.LIST,
    val items: List<CompanyInfoItem> = emptyList(),
    val deleted: List<CompanyInfoItem> = emptyList(),
    /** 讀到過清單（手機副本或雲端）。沒讀到時不能說「還沒有」。 */
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val online: Boolean = true,
    val selected: CompanyInfoItem? = null,
    val edit: CompanyInfoEditView? = null,
    val picks: Map<Int, String> = emptyMap(),
    val busy: Boolean = false,
    val unsavedEditId: String? = null,
    val searchHits: CompanyInfoSearchHits? = null,
    val nowMs: Long = 0,
    val filter: CompanyInfoFilter = CompanyInfoFilter.ALL,
    /** 以下兩個只給目錄狀態用：先填好搜尋或打開面板。 */
    val seedQuery: String = "",
    val seedSheet: CompanyInfoSheet? = null,
)

/** 公司資料頁的導覽與讀取；寫入動作在 [T1Actions]，讓能力對照表數得到。 */
interface CompanyInfoPageActions {
    fun open() = Unit

    /** 從對話卡進來：[infoId] 有值直接看那一則；一路返回最後回到對話。 */
    fun openFromChat(infoId: String?) = Unit
    fun back() = Unit
    fun openDetail(infoId: String) = Unit
    fun openEdit() = Unit
    fun discardEdit() = Unit
    fun openDeleted() = Unit

    /** 去對話補充。 */
    fun supplement() = Unit
    fun search(query: String) = Unit
    fun show(filter: CompanyInfoFilter) = Unit
    fun refresh() = Unit
}

const val COMPANY_INFO_UNDO_PREFIX = "cinfo_undo:"
private const val SUPPLEMENT_HINT = "想記公司資料，直接貼上文字、傳檔案、貼網址，或用說的給我。"
private const val OFFLINE_EDIT = "沒有網路，還沒存到。你改的字還留著，連上網後再按一次儲存。"
private const val CHANGED_ELSEWHERE = "這則資料剛在別處改過。你打的字還留著，看過最新內容再按一次儲存。"
private const val SEARCH_DEBOUNCE_MS = 250L

/** 號碼、代碼裡接在字中間的符號：「21.5」「LED-21」裡的 21 不是完整的 21。 */
private const val JOINERS = ".,-_/"
private const val CHINESE_NUMERALS = "〇一二三四五六七八九十百千萬億兩"

/** 每組目前的值在內容裡的位置。有一組不是剛好一處就回 null：手機不猜要改哪一段。 */
internal fun companyInfoSpans(content: String, choices: List<CompanyInfoChoice>): List<IntRange>? {
    val spans = choices.map { onlyPlaceOf(content, it.optionsList.firstOrNull().orEmpty()) ?: return null }
    // 兩組指到同一段一樣分不出來。
    return spans.takeIf { found -> found.sortedBy { it.first }.zipWithNext().none { (a, b) -> b.first <= a.last } }
}

/**
 * 票 #527：雲端每個選項都帶了「選了以後的完整內容」，就整段換上，不在文字裡找要改哪個數字。
 * 第一個選項要等於現在的內容（內容改過就不算數）。
 */
private fun wholeContents(content: String, choices: List<CompanyInfoChoice>): CompanyInfoChoice? =
    choices.singleOrNull()?.takeIf { it.contentsCount == it.optionsCount && it.contentsList.firstOrNull() == content }

/** 這幾組能不能直接按選項改。 */
internal fun companyInfoPickable(content: String, choices: List<CompanyInfoChoice>): Boolean =
    wholeContents(content, choices) != null || companyInfoSpans(content, choices) != null

/** 把選好的值換進內容；定不出位置回 null。 */
internal fun applyCompanyInfoPicks(content: String, choices: List<CompanyInfoChoice>, picks: Map<Int, String>): String? {
    wholeContents(content, choices)?.let { whole ->
        val index = whole.optionsList.indexOf(picks[0])
        return if (index < 0) null else whole.getContents(index)
    }
    val spans = companyInfoSpans(content, choices) ?: return null
    val result = StringBuilder(content)
    spans.indices.sortedByDescending { spans[it].first }.forEach { group ->
        picks[group]?.let { result.replace(spans[group].first, spans[group].last + 1, it) }
    }
    return result.toString()
}

/** 值以完整的數字或代碼出現、而且只有一次，才回它的位置。 */
private fun onlyPlaceOf(content: String, value: String): IntRange? {
    if (value.isEmpty()) return null
    fun coded(c: Char?) = c != null && (c.isDigit() || c in 'a'..'z' || c in 'A'..'Z' || c in CHINESE_NUMERALS)
    // 旁邊是數字或英文字，或隔一個連接號還是，就是更長那一串的一部分。
    fun runsOn(at: Int, step: Int): Boolean {
        val next = content.getOrNull(at) ?: return false
        return coded(next) || (next in JOINERS && coded(content.getOrNull(at + step)))
    }
    return generateSequence(content.indexOf(value)) { content.indexOf(value, it + 1) }
        .takeWhile { it >= 0 }
        .filterNot { coded(value.first()) && runsOn(it - 1, -1) }
        .filterNot { coded(value.last()) && runsOn(it + value.length, 1) }
        .map { it until it + value.length }
        .singleOrNull()
}

/** 票 #526：設定裡的「公司資料」頁。讀手機副本先顯示，寫入一律線上、雲端回了才改畫面。 */
internal class CompanyInfoLibraryPage(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val now: () -> Long,
    private val host: Host,
) : CompanyInfoPageActions {
    interface Host {
        fun show()
        fun leave()
        fun openChat(invitation: String?)
        fun closeChat()
        fun notice(message: String)
        fun noticeWithUndo(message: String, undoId: String)
    }

    private val writer = CompanyInfoController()
    private var library: ListCompanyInfoResponse? = null
    private var part = CompanyInfoPart.LIST
    private var selectedId: String? = null
    private var fromChat = false
    private var edit: CompanyInfoEditView? = null
    private var editToken = 0
    private var picks = emptyMap<Int, String>()
    private var busy = false
    private var loading = false
    private var searchHits: CompanyInfoSearchHits? = null
    private var latestQuery = ""
    private var unsavedEditId: String? = null
    private var filter = CompanyInfoFilter.ALL
    private var seen = -1

    fun reset() {
        library = null
        seen = -1
        part = CompanyInfoPart.LIST
        selectedId = null
        fromChat = false
        edit = null
        picks = emptyMap()
        busy = false
        loading = false
        searchHits = null
        latestQuery = ""
        unsavedEditId = null
        filter = CompanyInfoFilter.ALL
    }

    fun view(): CompanyInfoPageView {
        sync()
        val items = library?.itemsList.orEmpty()
        return CompanyInfoPageView(
            part = part,
            items = items,
            deleted = library?.deletedList.orEmpty(),
            loaded = library != null,
            loading = loading,
            online = online(),
            selected = items.firstOrNull { it.infoId == selectedId },
            edit = edit,
            picks = picks,
            busy = busy,
            unsavedEditId = unsavedEditId,
            searchHits = searchHits,
            filter = filter,
            // 只有「最近刪除」要算幾天前；其他頁不帶時間，免得每次重組都像有變化。
            nowMs = if (part == CompanyInfoPart.DELETED) now() else 0,
        )
    }

    // ---------------------------------------------------------------- 導覽

    override fun show(filter: CompanyInfoFilter) {
        this.filter = filter
        rebuild()
    }

    override fun open() {
        fromChat = false
        filter = CompanyInfoFilter.ALL
        enter(CompanyInfoPart.LIST, null)
    }

    override fun openFromChat(infoId: String?) {
        fromChat = true
        filter = CompanyInfoFilter.ALL
        host.closeChat()
        enter(if (infoId == null) CompanyInfoPart.LIST else CompanyInfoPart.DETAIL, infoId)
    }

    private fun enter(to: CompanyInfoPart, infoId: String?) {
        part = to
        selectedId = infoId
        edit = null
        picks = emptyMap()
        searchHits = null
        sync()
        host.show()
        refresh()
    }

    override fun back() {
        when (part) {
            CompanyInfoPart.EDIT -> {
                edit = null
                part = CompanyInfoPart.DETAIL
            }
            CompanyInfoPart.DETAIL, CompanyInfoPart.DELETED -> {
                part = CompanyInfoPart.LIST
                picks = emptyMap()
            }
            CompanyInfoPart.LIST -> {
                host.leave()
                if (fromChat) host.openChat(null)
                fromChat = false
                return
            }
        }
        rebuild()
    }

    override fun openDetail(infoId: String) {
        selectedId = infoId
        picks = emptyMap()
        part = CompanyInfoPart.DETAIL
        rebuild()
    }

    override fun openEdit() {
        val item = selected() ?: return
        val pending = repository()?.companyInfoCache?.pendingEdit()?.takeIf { it.infoId == item.infoId }
        edit = CompanyInfoEditView(
            token = ++editToken,
            baseRevision = pending?.baseRevision ?: item.revision,
            original = item.content,
            draft = pending?.content ?: item.content,
        )
        part = CompanyInfoPart.EDIT
        rebuild()
    }

    override fun discardEdit() {
        keep(null)
        back()
    }

    override fun openDeleted() {
        part = CompanyInfoPart.DELETED
        rebuild()
    }

    override fun supplement() = host.openChat(SUPPLEMENT_HINT)

    // ---------------------------------------------------------------- 讀取

    /** 手機副本改過就重讀：對話蓋在頁面上時的新增、修改、復原，收起來要看得到。 */
    private fun sync() {
        val cache = repository()?.companyInfoCache ?: return
        if (cache.version == seen) return
        seen = cache.version
        cache.library()?.let { library = it }
        unsavedEditId = cache.pendingEdit()?.infoId
        // 看到一半的那則不在清單裡了（別處刪掉、在對話復原）：回清單。
        if (library != null && (part == CompanyInfoPart.DETAIL || part == CompanyInfoPart.EDIT) && selected() == null) {
            part = CompanyInfoPart.LIST
            edit = null
        }
    }

    override fun refresh() {
        val data = repository() ?: return
        sync()
        if (!online()) {
            rebuild()
            return
        }
        loading = true
        rebuild()
        launchBound {
            val before = data.companyInfoCache.version
            val fresh = writer.load(data)
            if (repository() !== data) return@launchBound
            // 送出之後手機副本改過：這份回覆是舊的，重讀一次。
            if (data.companyInfoCache.version != before) return@launchBound refresh()
            if (fresh != null) data.companyInfoCache.save(fresh)
            loading = false
            rebuild()
        }
    }

    override fun search(query: String) {
        latestQuery = query.trim()
        val data = repository() ?: return
        val wanted = latestQuery
        if (wanted.isEmpty() || !online()) return
        launchBound {
            delay(SEARCH_DEBOUNCE_MS)
            if (wanted != latestQuery) return@launchBound
            val ids = writer.search(data, wanted) ?: return@launchBound
            if (repository() !== data || wanted != latestQuery) return@launchBound
            searchHits = CompanyInfoSearchHits(wanted, ids)
            rebuild()
        }
    }

    // ---------------------------------------------------------------- 寫入

    fun setEnabled(enabled: Boolean, insteadOfDelete: Boolean) {
        val item = selected() ?: return
        val action = if (enabled) CompanyInfoAction.COMPANY_INFO_ACTION_ENABLE else CompanyInfoAction.COMPANY_INFO_ACTION_DISABLE
        change(item, action) {
            host.notice(
                when {
                    enabled -> "已恢復使用"
                    insteadOfDelete -> "已改成停用，回答不會用到"
                    else -> "回答不會用到這則了"
                },
            )
        }
    }

    fun delete() {
        val item = selected() ?: return
        change(item, CompanyInfoAction.COMPANY_INFO_ACTION_DELETE) {
            part = CompanyInfoPart.LIST
            host.noticeWithUndo("已刪除「${item.category}」", COMPANY_INFO_UNDO_PREFIX + item.infoId)
        }
    }

    fun restore(infoId: String) {
        if (!online()) return host.notice("沒有網路，還沒復原。連上網後到「最近刪除」救回。")
        val item = library?.deletedList?.firstOrNull { it.infoId == infoId } ?: return
        change(item, CompanyInfoAction.COMPANY_INFO_ACTION_RESTORE) { host.notice("已復原「${item.category}」") }
    }

    private fun change(item: CompanyInfoItem, action: CompanyInfoAction, done: () -> Unit) {
        val data = repository() ?: return
        if (busy || !online()) return
        busy = true
        rebuild()
        launchBound {
            val write = writer.changeState(data, item, action)
            if (repository() !== data) return@launchBound
            busy = false
            when (write) {
                is CompanyInfoStateWrite.Saved -> {
                    adopt(data, write.item)
                    done()
                }
                is CompanyInfoStateWrite.Conflict -> {
                    host.notice(write.message)
                    refresh()
                }
                is CompanyInfoStateWrite.Failed -> host.notice(write.message)
            }
            rebuild()
        }
    }

    /** 待確認：每組都選完就把值換進內容並確認，回答才用得到。 */
    fun pickChoice(group: Int, option: String) {
        val item = selected() ?: return
        val data = repository() ?: return
        if (busy || !online() || item.reviewChoicesCount == 0) return
        picks = picks + (group to option)
        if (picks.size < item.reviewChoicesCount) {
            rebuild()
            return
        }
        val content = applyCompanyInfoPicks(item.content, item.reviewChoicesList, picks) ?: return
        busy = true
        rebuild()
        launchBound {
            val write = writer.update(data, updateId(item.infoId, item.revision, content), item.infoId, item.revision, item.category, content)
            if (repository() !== data) return@launchBound
            busy = false
            when (write) {
                is CompanyInfoUpdateWrite.Saved -> {
                    adopt(data, write.result.item)
                    picks = emptyMap()
                    host.notice("已確認，回答現在會用到")
                }
                is CompanyInfoUpdateWrite.Conflict -> {
                    picks = emptyMap()
                    host.notice(write.message)
                    refresh()
                }
                is CompanyInfoUpdateWrite.Failed -> host.notice(write.message)
            }
            rebuild()
        }
    }

    fun save(content: String) {
        val current = edit ?: return
        val item = selected() ?: return
        val data = repository() ?: return
        val trimmed = content.trim()
        if (current.saving || trimmed.isEmpty() || trimmed.codePointCount(0, trimmed.length) > MAX_COMPANY_INFO_CONTENT_CHARS) return
        val pending = PendingCompanyInfoEdit(item.infoId, current.baseRevision, content)
        if (!online()) {
            keep(pending)
            edit = current.copy(draft = content, error = OFFLINE_EDIT)
            rebuild()
            return
        }
        edit = current.copy(draft = content, saving = true, error = null)
        rebuild()
        launchBound {
            val write = writer.update(
                data, updateId(item.infoId, current.baseRevision, trimmed), item.infoId, current.baseRevision, item.category, trimmed,
            )
            if (repository() !== data) return@launchBound
            val failed = current.copy(draft = content)
            when (write) {
                is CompanyInfoUpdateWrite.Saved -> {
                    adopt(data, write.result.item)
                    keep(null)
                    edit = null
                    part = CompanyInfoPart.DETAIL
                    host.notice("已儲存修改")
                }
                is CompanyInfoUpdateWrite.Conflict -> {
                    val fresh = writer.load(data)
                    if (repository() !== data) return@launchBound
                    if (fresh != null) {
                        data.companyInfoCache.save(fresh)
                        library = fresh
                        seen = data.companyInfoCache.version
                    }
                    val latest = selected()
                    keep(pending.copy(baseRevision = latest?.revision ?: current.baseRevision))
                    if (latest == null) {
                        edit = null
                        part = CompanyInfoPart.LIST
                        host.notice("這則已經在別處刪除，沒有存到。")
                    } else {
                        edit = failed.copy(
                            baseRevision = latest.revision,
                            original = latest.content,
                            error = CHANGED_ELSEWHERE,
                            changedElsewhere = true,
                        )
                    }
                }
                is CompanyInfoUpdateWrite.Failed -> {
                    keep(pending)
                    edit = failed.copy(error = "${write.message}你改的字還留著。")
                }
            }
            rebuild()
        }
    }

    private fun keep(pending: PendingCompanyInfoEdit?) {
        repository()?.companyInfoCache?.keepEdit(pending)
        unsavedEditId = pending?.infoId
    }

    private fun adopt(data: MissyRepository, item: CompanyInfoItem) {
        data.companyInfoCache.put(item, restorable = true)
        sync()
    }

    private fun selected(): CompanyInfoItem? = library?.itemsList?.firstOrNull { it.infoId == selectedId }

    private fun updateId(infoId: String, revision: Long, content: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(content.toByteArray(Charsets.UTF_8))
        return "ci_upd_${infoId}_r${revision}_" + digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
