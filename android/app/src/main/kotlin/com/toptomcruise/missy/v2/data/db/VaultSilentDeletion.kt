package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File

/** 票 #535：沒聽到說話的錄音刪除記號；沒有草稿可存快照，4 秒內只留記號、到期才清原音與本機列。 */
internal const val SILENT_RECORDING_DELETE_MARKER_PREFIX = "silent:"

internal data class SilentRecordingDeletion(
    val recordingId: String,
    val markerDraftId: String,
    val deletedAtMs: Long,
    val expiresAtMs: Long,
)

internal class VaultSilentDeletions(
    private val q: VaultQueries,
    private val callSkips: CallSkipStore,
) {
    private val entries = LinkedHashMap<String, SilentRecordingDeletion>()
    private val lock = Any()

    /** 只能刪沒有草稿、已結束、沒有失敗段落，而且結果就是「沒聽到說話」的那一場。 */
    fun eligible(recordingId: String): Boolean {
        val session = q.selectRecordingSession(recordingId).executeAsOneOrNull() ?: return false
        if (session.ended_at == null) return false
        if (q.selectDraftForRecording(recordingId).executeAsOneOrNull() != null) return false
        val processing = q.selectProcessingState(recordingId).executeAsOneOrNull() ?: return false
        val hasFailedSegment = q.selectRecordingSegments(recordingId).executeAsList()
            .any { it.state == ProcessingCoordinator.PHASE_FAILED }
        return ProcessingCoordinator.isSilentRecording(processing.phase, processing.detail, false, hasFailedSegment)
    }

    fun begin(recordingId: String, token: String, atMs: Long, expiresAtMs: Long): Boolean {
        expire(atMs)
        synchronized(lock) {
            if (!eligible(recordingId)) return false
            val markerDraftId = SILENT_RECORDING_DELETE_MARKER_PREFIX + recordingId
            val inserted = q.transactionWithResult {
                if (q.selectDeletedDraftByRecordingId(recordingId).executeAsOneOrNull() != null) {
                    return@transactionWithResult false
                }
                q.insertDeletedDraft(markerDraftId, recordingId, atMs, recordingId, DELETION_KIND_SILENT)
                true
            }
            if (!inserted) return false
            entries[token] = SilentRecordingDeletion(recordingId, markerDraftId, atMs, expiresAtMs)
            return true
        }
    }

    fun restore(token: String, nowMs: Long): Boolean {
        val entry = synchronized(lock) { entries.remove(token) } ?: return false
        if (nowMs > entry.expiresAtMs) {
            finalize(entry)
            return false
        }
        return q.transactionWithResult {
            val marker = q.selectDeletedDraft(entry.markerDraftId).executeAsOneOrNull()
            if (marker == null || marker.deleted_at != entry.deletedAtMs) return@transactionWithResult false
            q.deleteDeletedDraft(entry.markerDraftId)
            true
        }
    }

    fun forceExpire(token: String): Boolean {
        val entry = synchronized(lock) { entries.remove(token) } ?: return false
        finalize(entry)
        return true
    }

    /** 4 秒到期：只處理記憶體裡的復原窗，不在資料庫交易中再查資料庫。 */
    fun expire(nowMs: Long) {
        val due = mutableListOf<SilentRecordingDeletion>()
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val item = iterator.next()
                if (nowMs > item.value.expiresAtMs) {
                    due += item.value
                    iterator.remove()
                }
            }
        }
        due.forEach(::finalize)
    }

    /** App 重開：上一個 process 留下、還沒清完的記號照樣收尾；進行中的 4 秒復原窗不動。 */
    fun finalizeOrphans() {
        val markers = q.selectAllDeletedDrafts().executeAsList()
            .filter { it.deletion_kind == DELETION_KIND_SILENT && it.identifiers.isNotBlank() }
        val due = synchronized(lock) {
            val active = entries.values.mapTo(HashSet()) { it.markerDraftId }
            markers.filter { it.draft_id !in active }.map {
                SilentRecordingDeletion(it.recording_id, it.draft_id, it.deleted_at, Long.MIN_VALUE)
            }
        }
        due.forEach(::finalize)
    }

    fun undoableMarkerIds(): Set<String> = synchronized(lock) {
        entries.values.mapTo(HashSet()) { it.markerDraftId }
    }

    private fun finalize(entry: SilentRecordingDeletion) {
        // 先把原音清掉再刪資料列：中途被系統關掉時，下次還看得到記號與列可以重跑。
        val files = q.selectRecordingSegments(entry.recordingId).executeAsList().map { File(it.file_path) }
        files.forEach { file -> runCatching { if (file.exists()) file.delete() } }
        files.mapNotNull { it.parentFile }.distinct()
            .filter { it.name == entry.recordingId }
            .forEach { dir -> runCatching { if (dir.exists()) dir.deleteRecursively() } }
        q.transaction {
            q.deleteTranscriptLines(entry.recordingId)
            q.deleteTranscriptMeta(entry.recordingId)
            q.deleteSpeakerNames(entry.recordingId)
            q.deleteCallLabel(entry.recordingId)
            q.deleteMeetingLabel(entry.recordingId)
            q.deleteLocalCallMatch(entry.recordingId)
            q.selectAllSettings().executeAsList()
                .filter { it.key.contains(entry.recordingId) || it.value_.contains(entry.recordingId) }
                .forEach { q.deleteSetting(it.key) }
            callSkips.deleteIdentity(entry.recordingId)
            q.deleteSkippedCall(entry.recordingId)
            q.deleteCallJudgement(entry.recordingId)
            q.deleteProcessingState(entry.recordingId)
            q.deleteRecordingSegments(entry.recordingId)
            q.deleteRecordingSession(entry.recordingId)
            q.setDeletedDraftIdentifiers(identifiers = "", draft_id = entry.markerDraftId)
        }
    }
}

fun Vault.isSilentRecording(recordingId: String): Boolean = silentDeletions.eligible(recordingId)

fun Vault.beginSilentRecordingDeletion(
    recordingId: String,
    token: String,
    atMs: Long,
    expiresAtMs: Long,
): Boolean = silentDeletions.begin(recordingId, token, atMs, expiresAtMs)

fun Vault.restoreSilentRecordingDeletion(token: String, nowMs: Long): Boolean =
    silentDeletions.restore(token, nowMs)

fun Vault.forceExpireSilentRecordingDeletion(token: String): Boolean =
    silentDeletions.forceExpire(token)

fun Vault.finalizeOrphanSilentRecordings() = silentDeletions.finalizeOrphans()
