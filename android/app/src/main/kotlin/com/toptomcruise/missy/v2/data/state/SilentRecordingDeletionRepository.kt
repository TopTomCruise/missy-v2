package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.db.beginSilentRecordingDeletion
import com.toptomcruise.missy.v2.data.db.forceExpireSilentRecordingDeletion
import com.toptomcruise.missy.v2.data.db.restoreSilentRecordingDeletion
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming

/** 票 #535：沒聽到說話的錄音刪除 4 秒復原 token；只在記憶體，重開就沒有。 */
internal const val SILENT_RECORDING_DELETE_UNDO_PREFIX = "silent-delete:"

/** 只有沒有草稿、結果是「沒聽到說話」的錄音才能刪；其他狀態回 null。 */
fun MissyRepository.deleteSilentRecording(recordingId: String): String? {
    val now = clock.nowMs()
    vault.expirePrivateDeletions(now)
    val token = synchronized(privateUndoLock) { "${SILENT_RECORDING_DELETE_UNDO_PREFIX}${++privateUndoCounter}" }
    val expiresAt = now + MissySnackbarTiming.UNDOABLE_MILLIS
    if (!vault.beginSilentRecordingDeletion(recordingId, token, now, expiresAt)) return null
    scheduleDeletionWindow(token) { vault.forceExpireSilentRecordingDeletion(token) }
    return token
}

fun MissyRepository.restoreSilentRecordingDeletion(token: String): Boolean {
    synchronized(privateUndoLock) { privateUndoJobs.remove(token) }?.cancel()
    val restored = vault.restoreSilentRecordingDeletion(token, clock.nowMs())
    homeRevision.bumpRevision()
    return restored
}
