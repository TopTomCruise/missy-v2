package com.toptomcruise.missy.v2.data.recording

import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.SegmentPlan
import java.io.File

/**
 * App 被強制關閉時，[WavSegmentWriter] 已經把音訊寫到磁碟（每秒重寫標頭、每 5 秒 fsync），
 * 但 `onSegmentClosed` 來不及把它登記進資料庫。查詢中斷場次前先掃該場目錄，
 * 把沒登記的 `%05d.wav` 依實際長度修好標頭、算 digest、登記成已存分段。
 *
 * 只處理已存在的檔案：0 幀不登記、已登記的不重複、正在錄的那一場不掃；
 * 重跑是冪等的。接著錄的段號交給 [SegmentRecorder] 從磁碟最大段號之後開始，
 * 所以救回來的檔案不會被新一輪的 `setLength(0)` 蓋掉。
 */
class RecordingRecovery(
    private val baseDir: File,
    private val vault: Vault,
    private val sampleRate: Int = WavSegmentWriter.SAMPLE_RATE,
) {
    /** App 啟動或 B4 出現前呼叫：處理目前唯一的中斷場次。回傳新登記的段數。 */
    fun recoverInterrupted(): Int {
        val session = vault.interruptedSession() ?: return 0
        return recover(session.recording_id)
    }

    /** 只恢復未結束（被殺掉）的場次；正常結束的場次不會再被掃。 */
    fun recover(recordingId: String): Int {
        val session = vault.session(recordingId) ?: return 0
        if (session.ended_at != null) return 0
        // 正在錄的那一場不要掃：writer 還持有檔案，而且標頭會由它自己更新。
        if (RecordingRuntime.isActive(recordingId)) return 0
        if (RecorderState.capturing) return 0

        val directory = SegmentRecorder.directoryFor(baseDir, recordingId)
        val files = directory.listFiles()
            ?.filter { it.isFile && WAV_NAME.matches(it.name) }
            ?.sortedBy { it.name }
            ?: return 0
        val registered = vault.segments(recordingId).map { it.idx }.toSet()
        var recovered = 0
        for (file in files) {
            val index = file.nameWithoutExtension.toLongOrNull() ?: continue
            if (index in registered) continue
            val frames = WavSegmentWriter.repairHeader(file, sampleRate)
            if (frames <= 0) continue
            val startMs = index * SegmentPlan.SEGMENT_MS
            val durationMs = frames * 1000 / sampleRate
            vault.saveSegment(
                Recording_segment(
                    recording_id = recordingId,
                    idx = index,
                    start_ms = startMs,
                    end_ms = startMs + durationMs,
                    file_path = file.absolutePath,
                    local_digest = segmentDigest(file),
                    state = RecordingService.SEGMENT_LOCAL,
                    attempts = 0,
                    failure = null,
                    transcribed_at = null,
                    audio_removed = 0,
                ),
            )
            recovered++
        }
        if (recovered > 0) noteProgress(session)
        return recovered
    }

    /** 中斷場次的時長要算進救回來的部分；ended_at 仍留 null，B4 才會出現。 */
    private fun noteProgress(session: Recording_session) {
        val segments = vault.segments(session.recording_id)
        val durationMs = maxOf(session.duration_ms, segments.maxOfOrNull { it.end_ms } ?: 0)
        vault.finishSession(
            recordingId = session.recording_id,
            endedAt = session.ended_at,
            durationMs = durationMs,
            segmentCount = segments.size,
            interruptedAt = session.interrupted_at,
        )
    }

    private companion object {
        val WAV_NAME = Regex("""(\d{5})\.wav""")
    }
}
