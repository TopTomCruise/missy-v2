package com.toptomcruise.missy.v2.data.profile

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.toptomcruise.missy.v2.data.recording.WavSegmentWriter
import java.io.File
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/** 16 kHz 單聲道 PCM 的來源；測試換成假的。 */
interface PcmSource {
    /** 回讀到的樣本數；0＝暫時沒有。 */
    fun read(buffer: ShortArray): Int
    fun release()
}

private class MicSource : PcmSource {
    private val record: AudioRecord

    init {
        val minimum = max(
            AudioRecord.getMinBufferSize(WavSegmentWriter.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT),
            WavSegmentWriter.SAMPLE_RATE / 5,
        )
        @Suppress("MissingPermission")
        record = AudioRecord(MediaRecorder.AudioSource.MIC, WavSegmentWriter.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minimum)
        record.startRecording()
        check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone not recording" }
    }

    override fun read(buffer: ShortArray): Int = record.read(buffer, 0, buffer.size)

    override fun release() {
        runCatching { record.stop() }
        record.release()
    }
}

/**
 * 票 #495：錄一段自我介紹，最多 [MAX_MS]。只在畫面開著時收音；會議與通話錄音走另一條，不共用。
 */
class ProfileRecorder private constructor(val file: File, private val source: PcmSource, private val maxMs: Long) {
    private val writer = WavSegmentWriter(file)

    @Volatile private var stopped = false

    @Volatile var elapsedMs = 0L
        private set

    /** 最近幾格音量（0～1），畫波形用。 */
    @Volatile var levels: List<Float> = emptyList()
        private set

    /** 到時間上限或麥克風斷了。 */
    @Volatile var done = false
        private set

    private val thread = Thread(::capture, "profile-recorder").apply { start() }

    private fun capture() {
        val buffer = ShortArray(WavSegmentWriter.SAMPLE_RATE / 20)
        try {
            while (!stopped && writer.durationMs < maxMs) {
                val read = source.read(buffer)
                if (read < 0) break
                if (read == 0) {
                    Thread.sleep(10)
                    continue
                }
                writer.write(buffer, 0, read)
                elapsedMs = writer.durationMs
                levels = (levels + level(buffer, read)).takeLast(LEVEL_BARS)
            }
        } finally {
            done = true
        }
    }

    /** 停止並寫完檔；回錄到的毫秒數。 */
    fun stop(): Long {
        stopped = true
        thread.join(2_000)
        source.release()
        writer.close()
        return writer.durationMs
    }

    private fun level(samples: ShortArray, count: Int): Float {
        var sum = 0.0
        for (index in 0 until count) {
            val value = samples[index] / 32768.0
            sum += value * value
        }
        return ((20 * log10(max(sqrt(sum / count), 1e-6)) + 60) / 60).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val MAX_MS = 3 * 60_000L
        private const val LEVEL_BARS = 24

        /** 測試換掉麥克風；正式路徑就是 [AudioRecord]。 */
        internal var sourceFactory: () -> PcmSource = ::MicSource

        /** 麥克風打不開回 null。 */
        fun start(file: File, maxMs: Long = MAX_MS): ProfileRecorder? {
            file.parentFile?.mkdirs()
            val source = runCatching { sourceFactory() }.getOrNull() ?: return null
            return ProfileRecorder(file, source, maxMs)
        }
    }
}
