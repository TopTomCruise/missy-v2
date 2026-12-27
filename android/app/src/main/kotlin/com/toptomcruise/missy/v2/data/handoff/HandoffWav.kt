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

    const val HEADER_BYTES = 44
    const val SAMPLE_RATE = 16_000
    const val BITS_PER_SAMPLE = 16

    data class Info(val channelCount: Int, val durationMs: Long, val dataBytes: Long)

    /** 已驗過格式的 44-byte 標頭；[dataBytes] 是標頭宣稱的音訊資料長度。 */
    data class Header(
        val raw: ByteArray,
        val channelCount: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val dataBytes: Long,
    ) {
        val blockAlign: Int get() = channelCount * bitsPerSample / 8
        val durationMs: Long get() = dataBytes * 1000 / (sampleRate.toLong() * blockAlign)
    }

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
        val parsed = parseHeader(header) ?: return Check.Invalid(REASON_FORMAT)
        // 標頭說的大小不能超過真的檔案；截斷的段會讓逐字稿的時間軸對不上。
        if (parsed.dataBytes + HEADER_BYTES > length) return Check.Invalid(REASON_FORMAT)
        val durationMs = parsed.durationMs
        if (durationMs <= 0 || durationMs > HandoffProtocol.MAX_SEGMENT_MS) return Check.Invalid(REASON_FORMAT)
        return Check.Valid(Info(parsed.channelCount, durationMs, parsed.dataBytes))
    }

    /** 只驗 44-byte 標頭本身；長通話串流切段時先靠它拿到實際格式與總長。 */
    fun parseHeader(header: ByteArray): Header? {
        if (header.size < HEADER_BYTES) return null
        val buffer = ByteBuffer.wrap(header, 0, HEADER_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        if (String(header, 12, 4, Charsets.US_ASCII) != "fmt ") return null
        if (buffer.getInt(16) != 16) return null
        if (buffer.getShort(20).toInt() != 1) return null
        val channels = buffer.getShort(22).toInt()
        if (channels !in 1..2) return null
        if (buffer.getInt(24) != SAMPLE_RATE) return null
        val blockAlign = channels * BITS_PER_SAMPLE / 8
        if (buffer.getInt(28) != SAMPLE_RATE * blockAlign) return null
        if (buffer.getShort(32).toInt() != blockAlign) return null
        if (buffer.getShort(34).toInt() != BITS_PER_SAMPLE) return null
        if (String(header, 36, 4, Charsets.US_ASCII) != "data") return null
        val dataBytes = buffer.getInt(40).toLong() and 0xffffffffL
        if (dataBytes <= 0 || dataBytes % blockAlign != 0L) return null
        return Header(header.copyOf(HEADER_BYTES), channels, SAMPLE_RATE, BITS_PER_SAMPLE, dataBytes)
    }

    /** 用同一份格式欄位重寫 RIFF／data 長度，切成小段後每段仍是完整合法的 WAV。 */
    fun headerBytes(header: Header, dataBytes: Long): ByteArray {
        require(dataBytes in 1..(Int.MAX_VALUE - 36)) { "分段大小超出 WAV 標頭：$dataBytes" }
        val out = header.raw.copyOf(HEADER_BYTES)
        val buffer = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(4, (36 + dataBytes).toInt())
        buffer.putInt(40, dataBytes.toInt())
        return out
    }
}
