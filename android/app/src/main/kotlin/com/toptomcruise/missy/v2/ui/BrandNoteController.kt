package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.timeline.NoteWriteResult
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 票 #396：品牌頁的備註面板；只走連網，寫法照 [DealNameController] 的改名。 */
internal class BrandNoteController(
    private val repository: () -> MissyRepository?,
    private val page: () -> BrandPageUi?,
    private val currentScreen: () -> T1Screen,
    private val online: () -> Boolean,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    private var panel: BrandNotePanelView? = null
    private var panelSeq = 0
    private var panelRevision: Long? = null
    private val mutationIds = mutableMapOf<String, String>()

    /** 換帳號整組清掉。 */
    fun reset() {
        panel = null
        mutationIds.clear()
    }

    fun view(): BrandNotePanelView? {
        panel = panel?.takeIf { currentScreen() == T1Screen.Brand && page()?.brandId == it.brandId }
        return panel?.copy(online = online())
    }

    fun open() {
        val data = repository() ?: return
        val brand = page() ?: return
        val note = brand.brandNote ?: return
        if (currentScreen() != T1Screen.Brand) return
        // 版本認打開面板當下看到的；之後別處改過就會撞版本，不會蓋掉。
        panelRevision = data.brandRevision(brand.brandId)
        panel = BrandNotePanelView(++panelSeq, brand.brandId, note, online())
        rebuild()
    }

    fun close() {
        panel = null
        rebuild()
    }

    fun submit(text: String) {
        val data = repository() ?: return
        val open = panel ?: return
        if (open.busy || !online()) return
        val base = panelRevision
        if (base == null) {
            panel = open.copy(error = NoteWriteResult.SAVE_FAILED)
            rebuild()
            return
        }
        val key = "${open.brandId}|$base|${text.trim()}"
        val mutationId = mutationIds.getOrPut(key) { "brand_note_" + UUID.randomUUID().toString().replace("-", "") }
        panel = open.copy(busy = true, error = null)
        rebuild()
        launchBound launch@{
            val result = data.timeline.setBrandNote(open.brandId, text, base, mutationId)
            if (repository() !== data) return@launch
            if (result !is NoteWriteResult.Failed) mutationIds.remove(key)
            val current = panel?.takeIf { it.token == open.token }
            if (current == null) {
                if (result !is NoteWriteResult.Saved) notify("備註沒有存成")
                return@launch
            }
            panel = when (result) {
                NoteWriteResult.Saved -> null
                is NoteWriteResult.Conflict -> {
                    panelRevision = result.revision ?: panelRevision
                    current.copy(busy = false, conflict = result.latest.orEmpty())
                }
                is NoteWriteResult.Failed -> current.copy(busy = false, error = result.message)
            }
            rebuild()
        }
    }
}
