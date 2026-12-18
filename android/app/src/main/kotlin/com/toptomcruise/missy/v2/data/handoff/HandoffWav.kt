package com.toptomcruise.missy.v2.data.handoff

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 助手交進來的 WAV 只看標頭，不看它在 payload 裡給的 channelLayout。
 * 小 app 把雙聲道混成單聲道後仍標成 STEREO_CALLER_LEFT（HandoffAudio.kt:60-63），
 * 所以聲道數、取樣率、位元與長度全部由檔案自己算；不符合 V2 上傳格式的整段拒收。
 */
object HandoffWav {
    const val REASON_FORMAT = "BAD_AUDIO"
    const val REASON_TOO_LARGE = "SEGMENT_TOO_LARGE"

    private const val HEADER_BYTES = 44
    private const val SAMPLE_RATE = 16_000
    private const val BITS_PER_SAMPLE = 16

    data class Info(val channelCount: Int, val durationMs: Long, val dataBytes: Long)

    sealed interface Check {
        data class Valid(val info: Info) : Check
        data class Invalid(val reason: String) : Check
    }

    /** [maxBytes] 是協定上限（每段 25 MB），先看長度再讀標頭，不把整個檔案讀進記憶體。 */
    fun check(file: File, maxBytes: Long): Check {
        val length = file.length()
        if (length > maxBytes) return Check.Invalid(REASON_TOO_LARGE)
        if (length < HEADER_BYTES) return Check.Invalid(REASON_FORMAT)
        val header = ByteArray(HEADER_BYTES)
        file.inputStream().use { input ->
            var read = 0
            while (read < HEADER_BYTES) {
                val got = input.read(header, read, HEADER_BYTES - read)
                if (got < 0) return Check.Invalid(REASON_FORMAT)
                read += got
            }
        }
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF") return Check.Invalid(REASON_FORMAT)
        if (String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return Check.Invalid(REASON_FORMAT)
        if (String(header, 12, 4, Charsets.US_ASCII) != "fmt ") return Check.Invalid(REASON_FORMAT)
        if (buffer.getInt(16) != 16) return Check.Invalid(REASON_FORMAT)
        if (buffer.getShort(20).toInt() != 1) return Check.Invalid(REASON_FORMAT)
        val channels = buffer.getShort(22).toInt()
        if (channels !in 1..2) return Check.Invalid(REASON_FORMAT)
        if (buffer.getInt(24) != SAMPLE_RATE) return Check.Invalid(REASON_FORMAT)
        if (buffer.getShort(34).toInt() != BITS_PER_SAMPLE) return Check.Invalid(REASON_FORMAT)
        if (String(header, 36, 4, Charsets.US_ASCII) != "data") return Check.Invalid(REASON_FORMAT)
        val dataBytes = buffer.getInt(40).toLong() and 0xffffffffL
        if (dataBytes <= 0) return Check.Invalid(REASON_FORMAT)
        // 標頭說的大小不能超過真的檔案；截斷的段會讓逐字稿的時間軸對不上。
        if (dataBytes + HEADER_BYTES > length) return Check.Invalid(REASON_FORMAT)
        val durationMs = dataBytes * 1000 / (SAMPLE_RATE.toLong() * channels * BITS_PER_SAMPLE / 8)
        if (durationMs <= 0 || durationMs > HandoffProtocol.MAX_SEGMENT_MS) return Check.Invalid(REASON_FORMAT)
        return Check.Valid(Info(channels, durationMs, dataBytes))
    }
}
