package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.db.beginDraftDeletion
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 票 #484：統一草稿刪除的 4 秒復原 token 前綴（只在記憶體，重開就沒有）。 */
internal const val DRAFT_DELETE_UNDO_PREFIX = "draft-delete:"

/** 先排好：4 秒內被滑掉、斷網或程序被收掉，之後仍會刪到雲端那一份。 */
internal fun MissyRepository.scheduleDeletionWindow(
    token: String,
    syncCloud: Boolean = true,
    finalize: () -> Unit = { vault.forceExpirePrivateDeletion(token) },
) {
    if (syncCloud) schedulePrivateDeletion(MissySnackbarTiming.UNDOABLE_MILLIS)
    val window = MissySnackbarTiming.UNDOABLE_MILLIS
    val job = scope.launch(Dispatchers.Default) {
        try {
            delay(window)
            finalize()
            homeRevision.bumpRevision()
            if (syncCloud) privateDeletionSync.run()
        } finally {
            synchronized(privateUndoLock) { privateUndoJobs.remove(token) }
        }
    }
    synchronized(privateUndoLock) {
        privateUndoJobs[token]?.cancel()
        privateUndoJobs[token] = job
    }
    homeRevision.bumpRevision()
}

/** 統一刪除確認面板要的資料；草稿不在就回 null。 */
fun MissyRepository.deleteDraftPrompt(draftId: String): DraftDeletePromptUi? = draftDeletePrompt(vault, draftId)

/**
 * 票 #484：刪除草稿。走 Vault 唯一完整刪除路徑並寫刪除記號，4 秒內可用回傳 token 復原。
 * 不勾「以後都略過」就只刪草稿與其內容；不動略過清單或通話判斷。
 */
fun MissyRepository.deleteDraft(draftId: String, alwaysSkip: Boolean = false): String? {
    val now = clock.nowMs()
    vault.expirePrivateDeletions(now)
    val token = synchronized(privateUndoLock) { "${DRAFT_DELETE_UNDO_PREFIX}${++privateUndoCounter}" }
    val expiresAt = now + MissySnackbarTiming.UNDOABLE_MILLIS
    if (!vault.beginDraftDeletion(draftId, token, now, expiresAt, alwaysSkip)) return null
    scheduleDeletionWindow(token)
    return token
}

fun MissyRepository.restoreDraftDeletion(token: String): Boolean {
    synchronized(privateUndoLock) { privateUndoJobs.remove(token) }?.cancel()
    val restored = vault.restorePrivateDeletion(token, clock.nowMs())
    homeRevision.bumpRevision()
    return restored
}
