package com.toptomcruise.missy.v2.data.recording

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 一段 16 kHz／單聲道／16-bit PCM 的 WAV（乾淨移植 v0 WavSegmentWriter 的容錯做法）。
 * 取樣直接 append 到檔案、RIFF 大小每秒重寫一次，所以行程被殺掉也還讀得到，
 * 標頭最多落後資料約一秒。[close] 會依檔案實際長度重算大小，不信任記憶體計數。
 */
class WavSegmentWriter(val file: File, private val sampleRate: Int = SAMPLE_RATE) {
    private val raf: RandomAccessFile = RandomAccessFile(file, "rw").apply {
        setLength(0)
        write(header(sampleRate, 0))
    }
    private var bytes = ByteArray(0)
    private var framesSinceHeader = 0L
    private var framesSinceSync = 0L
    private var closed = false

    var frames = 0L
        private set

    val durationMs: Long get() = frames * 1000 / sampleRate

    fun write(samples: ShortArray, offset: Int, count: Int) {
        if (count <= 0) return
        if (bytes.size < count * BYTES_PER_FRAME) bytes = ByteArray(count * BYTES_PER_FRAME)
        ByteBuffer.wrap(bytes, 0, count * BYTES_PER_FRAME).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            .put(samples, offset, count)
        raf.write(bytes, 0, count * BYTES_PER_FRAME)
        frames += count
        framesSinceHeader += count
        framesSinceSync += count
        if (framesSinceHeader >= sampleRate) {
            writeSizes(raf, frames * BYTES_PER_FRAME)
            framesSinceHeader = 0
        }
        if (framesSinceSync >= sampleRate * SYNC_EVERY_SECONDS) {
            raf.fd.sync()
            framesSinceSync = 0
        }
    }

    fun close() {
        if (closed) return
        closed = true
        try {
            raf.fd.sync()
            val length = raf.length()
            if (length >= HEADER_BYTES) writeSizes(raf, length - HEADER_BYTES)
            raf.fd.sync()
        } finally {
            raf.close()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val BYTES_PER_FRAME = 2
        const val HEADER_BYTES = 44
        private const val SYNC_EVERY_SECONDS = 5L

        /**
         * 行程被殺後沒有 close，標頭可能還停在 0 秒。依檔案實際長度重寫 RIFF／data 大小，
         * 回傳完整幀數；不足一個標頭或 0 幀回 0（呼叫端不登記）。不建立新檔。
         */
        fun repairHeader(file: File, sampleRate: Int = SAMPLE_RATE): Long {
            if (!file.isFile) return 0
            RandomAccessFile(file, "rw").use { raf ->
                val length = raf.length()
                if (length < HEADER_BYTES) return 0
                val frames = (length - HEADER_BYTES) / BYTES_PER_FRAME
                val dataBytes = frames * BYTES_PER_FRAME
                if (length != HEADER_BYTES + dataBytes) raf.setLength(HEADER_BYTES + dataBytes)
                raf.seek(0)
                raf.write(header(sampleRate, dataBytes))
                raf.fd.sync()
                return frames
            }
        }

        private fun header(sampleRate: Int, dataBytes: Long): ByteArray {
            val out = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            out.put("RIFF".toByteArray(Charsets.US_ASCII))
            out.putInt((36 + dataBytes).toInt())
            out.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
            out.putInt(16)
            out.putShort(1)
            out.putShort(1)
            out.putInt(sampleRate)
            out.putInt(sampleRate * BYTES_PER_FRAME)
            out.putShort(BYTES_PER_FRAME.toShort())
            out.putShort(16)
            out.put("data".toByteArray(Charsets.US_ASCII))
            out.putInt(dataBytes.toInt())
            return out.array()
        }

        private fun writeSizes(raf: RandomAccessFile, dataBytes: Long) {
            // 先把檔案指標存起來再還原：不還原的話下一次 append 會從標頭覆寫資料。
            val position = raf.filePointer
            raf.seek(4)
            raf.write(intLe((36 + dataBytes).toInt()))
            raf.seek(40)
            raf.write(intLe(dataBytes.toInt()))
            raf.seek(position)
        }

        private fun intLe(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
    }
}
