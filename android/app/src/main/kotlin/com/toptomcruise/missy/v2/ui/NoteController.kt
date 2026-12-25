package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.BrandPageUi
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.timeline.NoteWriteResult
import com.toptomcruise.missy.v2.data.timeline.TimelineKind
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 票 #396：商機頁往來的手動紀錄（新增、改、刪）與「更新狀況」唯讀面板；由 T1Presenter 接線。 */
internal class NoteController(
    private val repository: () -> MissyRepository?,
    private val page: () -> BrandPageUi?,
    private val currentScreen: () -> T1Screen,
    private val openedDealId: () -> String?,
    private val online: () -> Boolean,
    private val today: () -> LocalDate,
    private val launchBound: (suspend () -> Unit) -> Job,
    private val rebuild: () -> Unit,
    private val notify: (String) -> Unit,
) {
    private var editor: NoteEditorView? = null
    private var editorSeq = 0
    /** 改、刪要帶的版本；打開時看到的那一版。 */
    private var editorRevision = 0L
    private var recordId: Pair<String, String>? = null
    /** 票 #421：從對話的出處打開的那一則；商機頁讀到了才開得起來。 */
    private var wanted: Pair<String, String>? = null
    private val mutationIds = mutableMapOf<String, String>()

    /** 換帳號整組清掉。 */
    fun reset() {
        editor = null
        recordId = null
        wanted = null
        mutationIds.clear()
    }

    /** 編輯頁跟著打開它的那一案；換了頁就收掉。 */
    fun view(): NoteEditorView? {
        wanted?.let { (dealId, noteId) ->
            if (currentScreen() != T1Screen.Deal || openedDealId() != dealId) {
                wanted = null
            } else {
                editorFor(noteId)?.let {
                    editor = it
                    wanted = null
                }
            }
        }
        editor = editor?.takeIf { currentScreen() == T1Screen.Deal && openedDealId() == it.dealId }
        return editor?.copy(online = online(), today = today())
    }

    /** 「更新狀況」面板的內容（哪一案的哪一次）；換了頁就收掉。 */
    fun openedRecord(): Pair<String, String>? {
        recordId = recordId?.takeIf { currentScreen() == T1Screen.Deal && openedDealId() == it.first }
        return recordId
    }

    fun open(noteId: String?) {
        editor = editorFor(noteId) ?: return
        rebuild()
    }

    fun openWhenLoaded(dealId: String, noteId: String) {
        wanted = dealId to noteId
        rebuild()
    }

    private fun editorFor(noteId: String?): NoteEditorView? {
        if (repository() == null || currentScreen() != T1Screen.Deal) return null
        val brand = page() ?: return null
        val deal = brand.deals.firstOrNull { it.dealId == openedDealId() } ?: return null
        val note = noteId?.let { id ->
            deal.timeline.mapNotNull { it.item }.firstOrNull { it.kind == TimelineKind.NOTE && it.noteId == id }
                ?: return null
        }
        editorRevision = note?.revision ?: 0
        return NoteEditorView(
            token = ++editorSeq,
            dealId = deal.dealId,
            brandName = brand.brandDisplayName,
            noteId = noteId,
            initialText = note?.title.orEmpty(),
            initialDate = if (note == null) today() else note.date.takeUnless { note.undated },
            today = today(),
            online = online(),
        )
    }

    /** 送出中也能離開；重送沿用同一個編號，不會多記。 */
    fun close() {
        editor = null
        rebuild()
    }

    fun openRecord(suggestionId: String) {
        val dealId = openedDealId() ?: return
        recordId = dealId to suggestionId
        rebuild()
    }

    fun closeRecord() {
        recordId = null
        rebuild()
    }

    fun submit(text: String, date: LocalDate?) {
        val data = repository() ?: return
        val open = editor ?: return
        if (open.busy || !online() || open.conflict?.latest == null && open.conflict != null) return
        val noteId = open.noteId
        val base = editorRevision
        send("save|${open.dealId}|$noteId|$base|$date|${text.trim()}", "紀錄沒有存成") { mutationId ->
            if (noteId == null) {
                data.timeline.addNote(open.dealId, text, date ?: today(), today(), mutationId)
            } else {
                data.timeline.editNote(noteId, text, date, today(), base, mutationId)
            }
        }
    }

    fun delete() {
        val data = repository() ?: return
        val open = editor ?: return
        val noteId = open.noteId ?: return
        if (open.busy || !online()) return
        val base = editorRevision
        send("delete|$noteId|$base", "紀錄沒有刪掉") { mutationId -> data.timeline.deleteNote(noteId, base, mutationId) }
    }

    private fun send(key: String, failedNotice: String, call: suspend (String) -> NoteWriteResult) {
        val data = repository() ?: return
        val open = editor ?: return
        // 同一版送同樣內容沿用同一個編號：回應遺失後再按不會多一筆。
        val mutationId = mutationIds.getOrPut(key) { "note_" + UUID.randomUUID().toString().replace("-", "") }
        editor = open.copy(busy = true, error = null)
        rebuild()
        launchBound launch@{
            val result = call(mutationId)
            if (repository() !== data) return@launch
            if (result !is NoteWriteResult.Failed) mutationIds.remove(key)
            val current = editor?.takeIf { it.token == open.token }
            if (current == null) {
                if (result !is NoteWriteResult.Saved) notify(failedNotice)
                return@launch
            }
            editor = when (result) {
                NoteWriteResult.Saved -> null
                is NoteWriteResult.Conflict -> {
                    // 打到一半的字留著；要蓋掉別處改的內容，得再按一次。
                    editorRevision = result.revision ?: editorRevision
                    current.copy(busy = false, conflict = NoteConflictView(result.latest))
                }
                is NoteWriteResult.Failed -> current.copy(busy = false, error = result.message)
            }
            rebuild()
        }
    }
}
