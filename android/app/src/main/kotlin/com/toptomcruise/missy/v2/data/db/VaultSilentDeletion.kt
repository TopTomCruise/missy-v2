package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.data.judgement.SHORT_CALL_MAX_MS
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import java.io.File

/** 票 #535：沒聽到說話的錄音刪除記號；沒有草稿可存快照，4 秒內只留記號、到期才清原音與本機列。 */
internal const val SILENT_RECORDING_DELETE_MARKER_PREFIX = "silent:"
/** 票 #547：65 秒以內停止的錄音刪除記號；共用同一套 4 秒復原與清理。 */
internal const val SHORT_RECORDING_DELETE_MARKER_PREFIX = "short:"

/** 各段實際錄到音訊的總毫秒數；沒有段落或任何一段長度讀不到就回 0（不算短）。 */
internal fun recordedDurationMs(segments: List<Recording_segment>): Long {
    if (segments.isEmpty()) return 0L
    var total = 0L
    for (segment in segments) {
        val length = segment.end_ms - segment.start_ms
        if (length <= 0L) return 0L
        total += length
    }
    return total
}

/** 與通話共用門檻 [SHORT_CALL_MAX_MS]；0 代表長度讀不到，不算短。 */
internal fun isShortRecordingDuration(durationMs: Long): Boolean = durationMs in 1..SHORT_CALL_MAX_MS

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

    /**
     * 票 #547：停止時實際長度在 [SHORT_CALL_MAX_MS] 以內（含）的錄音，在同一個資料庫交易內
     * 完成場次結束與本機刪除記號（標記不送雲端）；中途被殺掉重開仍會清掉、不會上傳。
     */
    fun beginShort(
        recordingId: String,
        endedAtMs: Long,
        token: String,
        expiresAtMs: Long,
    ): Boolean {
        expire(endedAtMs)
        synchronized(lock) {
            val markerDraftId = SHORT_RECORDING_DELETE_MARKER_PREFIX + recordingId
            val inserted = q.transactionWithResult {
                val session = q.selectRecordingSession(recordingId).executeAsOneOrNull() ?: return@transactionWithResult false
                if (session.ended_at != null) return@transactionWithResult false
                if (q.selectDraftForRecording(recordingId).executeAsOneOrNull() != null) return@transactionWithResult false
                if (q.selectProcessingState(recordingId).executeAsOneOrNull() != null) return@transactionWithResult false
                if (q.selectDeletedDraftByRecordingId(recordingId).executeAsOneOrNull() != null) {
                    return@transactionWithResult false
                }
                val segments = q.selectRecordingSegments(recordingId).executeAsList()
                val actualMs = recordedDurationMs(segments)
                if (!isShortRecordingDuration(actualMs)) return@transactionWithResult false
                q.finishRecordingSession(
                    ended_at = endedAtMs,
                    duration_ms = actualMs,
                    segment_count = segments.size.toLong(),
                    interrupted_at = null,
                    recording_id = recordingId,
                )
                q.insertDeletedDraft(markerDraftId, recordingId, endedAtMs, recordingId, DELETION_KIND_SHORT)
                q.setDeletedDraftCloudState(CLOUD_DELETION_CONFIRMED, markerDraftId, endedAtMs)
                true
            }
            if (!inserted) return false
            entries[token] = SilentRecordingDeletion(recordingId, markerDraftId, endedAtMs, expiresAtMs)
            return true
        }
    }

    fun restore(token: String, nowMs: Long): Boolean =
        restoreRecordingId(token, nowMs, SILENT_RECORDING_DELETE_MARKER_PREFIX) != null

    fun restoreRecordingId(token: String, nowMs: Long, expectedPrefix: String? = null): String? {
        val entry = synchronized(lock) {
            val candidate = entries[token] ?: return null
            if (expectedPrefix != null && !candidate.markerDraftId.startsWith(expectedPrefix)) return null
            entries.remove(token)
        } ?: return null
        if (nowMs > entry.expiresAtMs) {
            finalize(entry)
            return null
        }
        val restored = q.transactionWithResult {
            val marker = q.selectDeletedDraft(entry.markerDraftId).executeAsOneOrNull()
            if (marker == null || marker.deleted_at != entry.deletedAtMs) return@transactionWithResult false
            q.deleteDeletedDraft(entry.markerDraftId)
            true
        }
        return if (restored) entry.recordingId else null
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
            .filter {
                (it.deletion_kind == DELETION_KIND_SILENT || it.deletion_kind == DELETION_KIND_SHORT) &&
                    it.identifiers.isNotBlank()
            }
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

fun Vault.beginShortRecordingDeletion(
    recordingId: String,
    endedAtMs: Long,
    token: String,
    expiresAtMs: Long,
): Boolean = silentDeletions.beginShort(recordingId, endedAtMs, token, expiresAtMs)

fun Vault.restoreShortRecordingDeletion(token: String, nowMs: Long): String? =
    silentDeletions.restoreRecordingId(token, nowMs, SHORT_RECORDING_DELETE_MARKER_PREFIX)

fun Vault.isShortRecordingDeleted(recordingId: String): Boolean =
    q.selectDeletedDraftByRecordingId(recordingId).executeAsOneOrNull()?.deletion_kind == DELETION_KIND_SHORT
