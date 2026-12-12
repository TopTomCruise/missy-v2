package com.toptomcruise.missy.v2.data.recording

import com.toptomcruise.missy.v2.data.domain.SegmentPlan
import java.io.File
import java.security.MessageDigest

/** 一段落檔後要寫進本機金庫的資訊；digest 是 x-local-digest 的值。 */
data class SegmentFile(
    val index: Int,
    val startMs: Long,
    val endMs: Long,
    val file: File,
    val digest: String,
    val durationMs: Long,
)

/**
 * 每 10 分鐘切一段（recording.proto segment_count）。切點只由音訊幀數換算的毫秒決定，
 * 所以同一場重跑得到同一組段落；檔案只在 app 沙盒，永不 external。
 */
class SegmentRecorder(
    private val directory: File,
    private val sampleRate: Int = WavSegmentWriter.SAMPLE_RATE,
    private val onSegmentClosed: (SegmentFile) -> Unit,
) {
    private var recordingId: String = ""
    @Volatile private var index = 0
    private var frames = 0L
    private var segmentFrames = 0L
    private var writer: WavSegmentWriter? = null
    private var closed = false

    val segmentsSaved: Int get() = index

    @Synchronized
    fun start(recordingId: String, firstIndex: Int = 0) {
        this.recordingId = recordingId
        directory.mkdirs()
        // B4 接著錄：即使呼叫端沿用舊的 firstIndex，也不能蓋掉磁碟上已救回的分段。
        index = maxOf(firstIndex, nextFreeIndex())
        openSegment()
    }

    @Synchronized
    fun write(samples: ShortArray, offset: Int, count: Int) {
        if (count <= 0 || closed) return
        var remaining = count
        var cursor = offset
        while (remaining > 0) {
            val room = (SegmentPlan.SEGMENT_MS * sampleRate / 1000 - segmentFrames).toInt()
            val take = minOf(remaining.toLong(), room.toLong()).toInt()
            val current = writer ?: return
            current.write(samples, cursor, take)
            frames += take
            segmentFrames += take
            remaining -= take
            cursor += take
            if (segmentFrames * 1000 / sampleRate >= SegmentPlan.SEGMENT_MS) closeSegment(complete = true)
        }
    }

    /** 停止錄音；最後一段不補滿，回傳它（若不足一個緩衝大小仍保留，避免丟掉尾段）。 */
    @Synchronized
    fun finish() {
        if (closed) return
        closed = true
        closeSegment(complete = false)
    }

    private fun openSegment() {
        val file = File(directory, "%05d.wav".format(index))
        writer = WavSegmentWriter(file, sampleRate)
        segmentFrames = 0
    }

    private fun closeSegment(complete: Boolean) {
        val current = writer ?: return
        val startMs = index * SegmentPlan.SEGMENT_MS
        current.close()
        val durationMs = current.frames * 1000 / sampleRate
        writer = null
        // 空段（按下停止前還沒收到音訊）不留 0 秒檔，否則上傳會多送一段空音訊。
        if (current.frames == 0L) {
            current.file.delete()
        } else {
            onSegmentClosed(
                SegmentFile(
                    index = index,
                    startMs = startMs,
                    endMs = startMs + durationMs,
                    file = current.file,
                    digest = segmentDigest(current.file),
                    durationMs = durationMs,
                ),
            )
            index++
        }
        if (complete) openSegment()
    }

    /** 磁碟上已存在的段號之後才算空位：恢復後接著錄不能覆寫還沒登記的檔案。 */
    private fun nextFreeIndex(): Int {
        val maxOnDisk = directory.listFiles()
            ?.mapNotNull { file -> WAV_NAME.matchEntire(file.name)?.groupValues?.get(1)?.toIntOrNull() }
            ?.maxOrNull()
            ?: -1
        return maxOnDisk + 1
    }

    companion object {
        /** v0 的錄音檔名格式是 missy-<recordingId>；這裡多一層目錄，清理時整場刪。 */
        fun directoryFor(base: File, recordingId: String): File = File(File(base, "recordings"), recordingId)

        private val WAV_NAME = Regex("""(\d{5})\.wav""")
    }
}

/** 分段檔的 x-local-digest；恢復與正常關檔用同一個算法。 */
internal fun segmentDigest(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            digest.update(buffer, 0, read)
        }
    }
    return "sha256:" + digest.digest().joinToString("") { "%02x".format(it) }
}
