package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.db.beginShortRecordingDeletion
import com.toptomcruise.missy.v2.data.db.beginSilentRecordingDeletion
import com.toptomcruise.missy.v2.data.db.forceExpireSilentRecordingDeletion
import com.toptomcruise.missy.v2.data.db.isShortRecordingDeleted
import com.toptomcruise.missy.v2.data.db.recordedDurationMs
import com.toptomcruise.missy.v2.data.db.restoreShortRecordingDeletion
import com.toptomcruise.missy.v2.data.db.restoreSilentRecordingDeletion
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.upload.ProcessingScheduler
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming

/** 票 #535：沒聽到說話的錄音刪除 4 秒復原 token；只在記憶體，重開就沒有。 */
internal const val SILENT_RECORDING_DELETE_UNDO_PREFIX = "silent-delete:"
/** 票 #547：65 秒以內錄音自動不留的 4 秒復原 token；只在記憶體，重開就沒有。 */
internal const val SHORT_RECORDING_DELETE_UNDO_PREFIX = "short-delete:"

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

/** 票 #547：停止時實際長度 65 秒以內的錄音直接不留；4 秒內不上傳，復原才排進整理。 */
fun MissyRepository.discardShortRecording(recordingId: String): RecordingRuntime.ShortRecordingDiscarded? {
    val now = clock.nowMs()
    vault.expirePrivateDeletions(now)
    val token = synchronized(privateUndoLock) { "${SHORT_RECORDING_DELETE_UNDO_PREFIX}${++privateUndoCounter}" }
    val expiresAt = now + MissySnackbarTiming.UNDOABLE_MILLIS
    if (!vault.beginShortRecordingDeletion(recordingId, now, token, expiresAt)) return null
    scheduleDeletionWindow(token, syncCloud = false) { vault.forceExpireSilentRecordingDeletion(token) }
    return RecordingRuntime.ShortRecordingDiscarded(workspaceId, recordingId, token, expiresAt)
}

fun MissyRepository.restoreShortRecordingDeletion(token: String): Boolean {
    synchronized(privateUndoLock) { privateUndoJobs.remove(token) }?.cancel()
    val recordingId = vault.restoreShortRecordingDeletion(token, clock.nowMs())
    if (recordingId != null) {
        ProcessingScheduler.enqueue(appContext, workspaceId, recordingId)
    }
    homeRevision.bumpRevision()
    return recordingId != null
}

fun MissyRepository.isShortRecordingDiscarded(recordingId: String): Boolean =
    vault.isShortRecordingDeleted(recordingId)

fun MissyRepository.recordedSegmentsDurationMs(recordingId: String): Long =
    recordedDurationMs(vault.segments(recordingId))
