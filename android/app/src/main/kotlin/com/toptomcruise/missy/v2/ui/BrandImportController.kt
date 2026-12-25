package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.brandimport.BrandImportRun
import com.toptomcruise.missy.v2.data.brandimport.OpportunityLoadState
import com.toptomcruise.missy.v2.data.brandimport.writable
import com.toptomcruise.missy.v2.data.brandimport.ImportAnalyzed
import com.toptomcruise.missy.v2.data.brandimport.ImportItem
import com.toptomcruise.missy.v2.data.brandimport.ImportKind
import com.toptomcruise.missy.v2.data.brandimport.ImportMask
import com.toptomcruise.missy.v2.data.brandimport.ImportRead
import com.toptomcruise.missy.v2.data.brandimport.ImportSession
import com.toptomcruise.missy.v2.data.brandimport.ImportStage
import com.toptomcruise.missy.v2.data.brandimport.additionsOf
import com.toptomcruise.missy.v2.data.brandimport.checkedEdit
import com.toptomcruise.missy.v2.data.brandimport.matchImport
import com.toptomcruise.missy.v2.data.brandimport.planDeals
import com.toptomcruise.missy.v2.data.brandimport.readImportFile
import com.toptomcruise.missy.v2.data.brandimport.readPastedText
import com.toptomcruise.missy.v2.data.brandimport.unclearItem
import com.toptomcruise.missy.v2.data.deal.BrandNameRules
import com.toptomcruise.missy.v2.data.state.MissyRepository
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

internal const val BUSY_WRITING = "上一份名單還在加入，等一下再試"

private val LIST_DATE = Regex("\\d{1,2}/\\d{1,2}|\\d{4}-\\d{1,2}")
/** 「Acme Co., Ltd.」的逗號不是分隔。 */
private val COMPANY_TAIL = Regex(",\\s*(?=(?:Ltd|Inc|LLC|Co)\\b)", RegexOption.IGNORE_CASE)

/** 「新增品牌」框裡的字像一整串名單，而不是一個品牌名稱。 */
internal fun looksLikeList(text: String): Boolean {
    val trimmed = text.trim().replace(COMPANY_TAIL, " ")
    return trimmed.length > BrandNameRules.MAX_CHARS || trimmed.any { it in "\n\r\t、，,；;" } || '@' in trimmed ||
        LIST_DATE.containsMatchIn(trimmed) || ImportMask().mask(trimmed) != trimmed
}

/** 票 #442：匯入名單畫面的狀態。寫入與復原在 [BrandImportRun]。 */
internal class BrandImportController(
    private val repository: () -> MissyRepository?,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) : BrandImportActions {
    private var shown = false
    private var busy: String? = null
    /** 正在加入或復原：這段時間不能放棄，也不能開始另一份。 */
    var writing = false
        private set
    /** 晚到的讀檔結果認這個編號。 */
    private var reading = 0
    private var error: String? = null
    private var over: ImportRead.Rows? = null
    /** 畫面上講的是剛讀的那一份（讀不了、超過上限），不是上次沒做完的。 */
    private var newRead = false
    private var undone: List<String>? = null
    private var notes: List<String> = emptyList()
    private var session: ImportSession? = null
    private var loadedFor: MissyRepository? = null

    /** 換帳號整組清掉；上一個帳號沒做完的名單留在它自己的資料裡。 */
    fun reset() {
        repository()?.deals?.opportunities?.clearLoadState()
        clearScreen()
        session = null
        loadedFor = null
    }

    private fun clearScreen() {
        shown = false
        busy = null
        writing = false
        reading += 1
        error = null
        over = null
        newRead = false
        undone = null
        notes = emptyList()
    }

    private fun current(): ImportSession? {
        val data = repository() ?: return null
        if (data !== loadedFor) {
            loadedFor = data
            session = data.brandImport.session()
        }
        return session
    }

    fun view(): BrandImportView? {
        val open = current()
        if (!shown && open == null) return null
        val run = repository()?.brandImport
        val preview = open?.takeIf { shown && run != null && it.stage == ImportStage.PREVIEW }
        val today = run?.day() ?: LocalDate.now()
        val plans = preview?.draft?.let { draft ->
            draft.items.filter { it.kind != ImportKind.UNSURE }.associate { it.id to planDeals(it, draft.known, draft.keepOverdue, today) }
        }.orEmpty()
        val additions = if (preview != null && run != null) {
            val brands = run.brands()
            val contacts = run.allContacts()
            preview.draft.items.filter { it.kind == ImportKind.EXISTING }
                .associate { it.id to additionsOf(it, brands, contacts, plans[it.id].orEmpty()) }
        } else {
            emptyMap()
        }
        val opps = repository()?.deals?.opportunities
        val briefBrands = repository()?.deals?.brief?.snapshot { null }?.cards?.map { it.brandId }?.toSet().orEmpty()
        return BrandImportView(
            plans = plans,
            today = today,
            open = shown,
            // 剛讀的那一份出問題時不帶舊名單：畫面上的按鈕不能動到它。
            session = open.takeUnless { shown && newRead },
            busy = busy,
            error = error,
            over = over?.let { ImportOverView(it.total, it.rows.size) },
            additions = additions,
            undone = undone,
            notes = notes,
            online = online(),
            opportunities = opps?.snapshot(briefBrands).orEmpty(),
            opportunityLoad = opps?.loadState?.value ?: OpportunityLoadState.Idle,
        )
    }

    override fun start(text: String) {
        if (writing) return notify(BUSY_WRITING)
        show(readPastedText(text))
    }

    override fun pickFile(name: String, load: () -> ByteArray?) {
        val data = repository() ?: return
        if (writing) return notify(BUSY_WRITING)
        clearScreen()
        val ticket = reading
        shown = true
        newRead = true
        busy = "讀取中…"
        rebuild()
        launchBound launch@{
            val read = withContext(Dispatchers.IO) {
                runCatching { load()?.let { readImportFile(name, it) } }.getOrNull() ?: ImportRead.Unreadable
            }
            if (repository() !== data || ticket != reading) return@launch
            busy = null
            if (shown) show(read)
        }
    }

    private fun show(read: ImportRead) {
        clearScreen()
        shown = true
        newRead = true
        when (read) {
            is ImportRead.Rows -> if (read.over) over = read else return begin(read)
            ImportRead.Unreadable -> error = "讀不了這個檔案。有密碼、壞掉或舊的 .xls，請另存成 .xlsx 或 CSV 再選一次。"
            ImportRead.TooLarge -> error = "這個檔案太大了，請分成幾份再選。"
            ImportRead.Empty -> error = "裡面沒有名單。"
        }
        rebuild()
    }

    private fun begin(read: ImportRead.Rows) {
        newRead = false
        val run = repository()?.brandImport ?: return
        current()
        session = ImportSession(UUID.randomUUID().toString().replace("-", ""), read.rows, read.total, read.over).also(run::save)
        analyze()
    }

    private fun analyze() {
        val data = repository() ?: return
        val started = current() ?: return
        busy = "整理中…"
        error = null
        rebuild()
        launchBound launch@{
            val result = data.brandImport.analyze(started)
            // 中途放棄或換了一份：晚到的結果不算。
            if (repository() !== data || session?.batch != started.batch) return@launch
            busy = null
            when (result) {
                is ImportAnalyzed.Ready -> {
                    session = result.session
                    if (!shown) notify("名單整理好了，按「新增品牌」接著看")
                }
                is ImportAnalyzed.Failed -> error = result.message
            }
            rebuild()
        }
    }

    override fun resume() {
        if (current() == null) return
        shown = true
        rebuild()
    }

    override fun close() {
        shown = false
        over = null
        error = null
        newRead = false
        if (session == null) undone = null
        rebuild()
    }

    override fun discard() {
        repository()?.deals?.opportunities?.clearLoadState()
        repository()?.brandImport?.clear()
        clearScreen()
        session = null
        rebuild()
    }

    override fun finish() = discard()

    override fun takeFirst() {
        val read = over ?: return
        over = null
        begin(read)
    }

    override fun retry() {
        if (busy != null) return
        when (current()?.stage) {
            ImportStage.APPLIED -> apply()
            ImportStage.UNDOING -> undo()
            else -> analyze()
        }
    }

    override fun apply() {
        val data = repository() ?: return
        val started = current()?.takeIf { it.stage == ImportStage.PREVIEW || it.stage == ImportStage.APPLIED } ?: return
        if (busy != null || !online()) return
        busy = "加入中…"
        writing = true
        error = null
        notes = emptyList()
        rebuild()
        launchBound launch@{
            val result = data.brandImport.apply(started)
            if (repository() !== data) return@launch
            busy = null
            writing = false
            session = result
            if (!shown) notify(importSummary(result))
            rebuild()
            // 票 #444：匯入已經算完成；接著在背景整理「近期有機會」建議，失敗不影響匯入。
            val allDone = result.draft.writable.all { result.outcomes[it.id]?.done == true }
            val request = if (allDone) data.brandImport.opportunityRequest(result) else null
            val opportunities = data.deals?.opportunities
            if (request != null && opportunities != null) {
                opportunities.generate(request)
                if (repository() === data) rebuild()
            }
        }
    }

    override fun retryOpportunities() {
        val data = repository() ?: return
        val opportunities = data.deals?.opportunities ?: return
        if (!online()) return
        launchBound launch@{
            opportunities.retryGenerate()
            if (repository() === data) rebuild()
        }
    }

    override fun undo() {
        val data = repository() ?: return
        val started = current() ?: return
        if (busy != null || !online()) return
        busy = "復原中…"
        writing = true
        notes = emptyList()
        rebuild()
        launchBound launch@{
            val result = data.brandImport.undo(started)
            if (repository() !== data) return@launch
            busy = null
            writing = false
            session = result.session
            val kept = result.kept.map { "「$it」後來改過，留著" }
            if (result.session == null) {
                shown = true
                undone = kept
            } else {
                notes = kept + result.failed.map { "「$it」沒有收回，再按一次「整批復原」" }
            }
            rebuild()
        }
    }

    private fun change(transform: (ImportSession, BrandImportRun) -> ImportSession) {
        val run = repository()?.brandImport ?: return
        val open = current()?.takeIf { it.stage == ImportStage.PREVIEW && busy == null } ?: return
        session = transform(open, run).also(run::save)
        rebuild()
    }

    private fun changeItem(id: Int, transform: (ImportItem, BrandImportRun) -> ImportItem) = change { open, run ->
        open.copy(draft = open.draft.copy(items = open.draft.items.map { if (it.id == id) transform(it, run) else it }))
    }

    override fun edit(item: ImportItem) = changeItem(item.id) { before, run ->
        val checked = checkedEdit(before, item, run.day())
        // 改了名字要重新比一次；沒改名就維持原本的歸屬。
        if (checked.name == before.name) checked else rematch(checked.copy(unsure = false), run)
    }

    private fun rematch(item: ImportItem, run: BrandImportRun): ImportItem =
        matchImport(listOf(item), run.brands(), run.allContacts(), current()?.draft?.known.orEmpty(), run.day()).single()

    override fun keepOverdue(keep: Boolean) = change { open, _ -> open.copy(draft = open.draft.copy(keepOverdue = keep)) }

    override fun exclude(id: Int) = changeItem(id) { item, _ -> item.copy(excluded = true) }

    override fun merge(id: Int, target: String) = changeItem(id) { item, run ->
        val brand = run.brands().firstOrNull { BrandNameRules.sameName(it.displayName, target) }
        item.copy(
            name = target,
            unsure = false,
            targets = emptyList(),
            kind = if (brand == null) ImportKind.NEW else ImportKind.EXISTING,
            brandId = brand?.brandId,
        )
    }

    override fun separate(id: Int) = changeItem(id) { item, _ ->
        item.copy(kind = ImportKind.NEW, brandId = null, unsure = false, targets = emptyList())
    }

    override fun addRow(row: Int, name: String) = change { open, run ->
        val unclear = open.draft.unclear.firstOrNull { it.row == row }
        if (unclear == null || name.isBlank()) return@change open
        val item = unclearItem((open.draft.items.maxOfOrNull { it.id } ?: -1) + 1, name, unclear)
        val matched = matchImport(listOf(item), run.brands(), run.allContacts(), open.draft.known, run.day()).single()
        open.copy(draft = open.draft.copy(items = open.draft.items + matched, unclear = open.draft.unclear - unclear))
    }

    override fun dropRow(row: Int) = change { open, _ ->
        open.copy(draft = open.draft.copy(unclear = open.draft.unclear.filter { it.row != row }))
    }
}
