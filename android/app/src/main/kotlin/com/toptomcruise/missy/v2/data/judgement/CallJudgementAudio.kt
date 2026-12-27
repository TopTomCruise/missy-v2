package com.toptomcruise.missy.v2.data.judgement

import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 判斷端點只收手機自己寫出的 WAV 形狀（PR #249）：PCM、16 kHz、單聲道、16-bit，
 * 檔長剛好等於 44-byte 標頭加 data，RIFF 與 data 大小都與實際長度一致。
 * 不在手機上另轉檔；不符合的整段不送。
 * 票 #385／#483：只送第一段的開頭 [SEND_MS]，超過的部分裁掉並重寫兩個大小欄位；原檔不動。
 * 1–2 小時的單段通話也只看標頭與開頭 3 分鐘，不把整份檔案讀進記憶體，也不當壞檔放行。
 */
object CallJudgementAudio {
    const val SEND_MS = 180_000L
    private const val HEADER_BYTES = 44
    private const val BYTE_RATE = 32_000L
    private const val MAX_U32 = 0xffffffffL

    fun read(file: File): ByteArray? {
        if (!file.isFile) return null
        val length = file.length()
        if (length < HEADER_BYTES) return null
        val dataBytes = length - HEADER_BYTES
        if (dataBytes <= 0 || dataBytes % 2L != 0L || dataBytes > MAX_U32 || length - 8 > MAX_U32) return null
        val header = ByteArray(HEADER_BYTES)
        try {
            file.inputStream().use { input ->
                var read = 0
                while (read < HEADER_BYTES) {
                    val got = input.read(header, read, HEADER_BYTES - read)
                    if (got < 0) return null
                    read += got
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (String(header, 0, 4, Charsets.US_ASCII) != "RIFF") return null
        if (String(header, 8, 4, Charsets.US_ASCII) != "WAVE") return null
        if (String(header, 12, 4, Charsets.US_ASCII) != "fmt ") return null
        if (String(header, 36, 4, Charsets.US_ASCII) != "data") return null
        val buffer = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        fun u32(at: Int): Long = buffer.getInt(at).toLong() and 0xffffffffL
        if (u32(16) != 16L) return null
        if (buffer.getShort(20).toInt() != 1) return null
        if (buffer.getShort(22).toInt() != 1) return null // 端點只收單聲道
        if (u32(24) != 16_000L) return null
        if (u32(28) != BYTE_RATE) return null
        if (buffer.getShort(32).toInt() != 2) return null
        if (buffer.getShort(34).toInt() != 16) return null
        if (u32(40) != dataBytes) return null
        if (u32(4) != length - 8) return null
        val durationMs = dataBytes * 1000 / BYTE_RATE
        if (durationMs <= 0) return null
        val sendBytes = minOf(dataBytes, SEND_MS * BYTE_RATE / 1000).toInt()
        return try {
            val audio = ByteArray(HEADER_BYTES + sendBytes)
            file.inputStream().use { DataInputStream(it).readFully(audio) }
            ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(4, HEADER_BYTES - 8 + sendBytes)
                .putInt(40, sendBytes)
            audio
        } catch (_: Exception) {
            null
        }
    }
}
