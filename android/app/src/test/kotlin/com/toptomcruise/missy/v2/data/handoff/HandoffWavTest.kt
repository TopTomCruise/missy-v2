package com.toptomcruise.missy.v2.data.handoff

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * 助手把小 app 的雙聲道來源混成單聲道，卻仍標成 STEREO_CALLER_LEFT（小 app HandoffAudio.kt:60-63）。
 * V2 只信 WAV 標頭：聲道、取樣率、位元與長度都從檔案自己算。
 */
class HandoffWavTest {
    @Test
    fun `單聲道 16k 16bit 的合法段算出實際長度`() {
        // 一秒 = 16000 樣本 * 2 bytes。
        val file = wavFile(channels = 1, sampleRate = 16_000, bits = 16, dataBytes = 32_000)

        val info = valid(HandoffWav.check(file, MAX_BYTES))

        assertEquals(1, info.channelCount)
        assertEquals(1_000L, info.durationMs)
        assertEquals(32_000L, info.dataBytes)
    }

    @Test
    fun `標籤說立體聲但標頭是單聲道時以標頭為準`() {
        val file = wavFile(channels = 1, dataBytes = 32_000)

        val info = valid(HandoffWav.check(file, MAX_BYTES))

        assertEquals(1, info.channelCount, "標頭說單聲道就是單聲道，不受 STEREO_CALLER_LEFT 影響")
    }

    @Test
    fun `取樣率不是 16k 的段拒收`() {
        val file = wavFile(channels = 1, sampleRate = 8_000, dataBytes = 32_000)

        assertEquals(HandoffWav.REASON_FORMAT, invalid(HandoffWav.check(file, MAX_BYTES)))
    }

    @Test
    fun `雙聲道 16k 的段照標頭的聲道理，長度不能用單聲道算`() {
        val file = wavFile(channels = 2, dataBytes = 64_000)

        val info = valid(HandoffWav.check(file, MAX_BYTES))

        assertEquals(2, info.channelCount)
        assertEquals(1_000L, info.durationMs, "64,000 bytes /（16k * 2ch * 2byte）= 1 秒")
    }

    @Test
    fun `壞掉的 RIFF 標頭拒收`() {
        val file = File.createTempFile("handoff", ".wav").apply {
            writeBytes(ByteArray(64) { 0x41 })
            deleteOnExit()
        }

        assertEquals(HandoffWav.REASON_FORMAT, invalid(HandoffWav.check(file, MAX_BYTES)))
    }

    @Test
    fun `超過二十五 MB 的段拒收`() {
        val file = wavFile(channels = 1, dataBytes = (MAX_BYTES + 2).toInt())

        assertEquals(HandoffWav.REASON_TOO_LARGE, invalid(HandoffWav.check(file, MAX_BYTES)))
    }

    @Test
    fun `沒有音訊資料的段拒收`() {
        val file = wavFile(channels = 1, dataBytes = 0)

        assertEquals(HandoffWav.REASON_FORMAT, invalid(HandoffWav.check(file, MAX_BYTES)))
    }

    // ---------------------------------------------------------------- 測試資料

    private fun valid(check: HandoffWav.Check): HandoffWav.Info {
        assertTrue(check is HandoffWav.Check.Valid, "預期合法：$check")
        return (check as HandoffWav.Check.Valid).info
    }

    private fun invalid(check: HandoffWav.Check): String {
        assertTrue(check is HandoffWav.Check.Invalid, "預期拒收：$check")
        return (check as HandoffWav.Check.Invalid).reason
    }

    private fun wavFile(
        channels: Int,
        sampleRate: Int = 16_000,
        bits: Int = 16,
        dataBytes: Int,
    ): File {
        val header = ByteArray(44)
        fun put(at: Int, text: String) = text.forEachIndexed { i, c -> header[at + i] = c.code.toByte() }
        fun int(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
            header[at + 2] = ((value shr 16) and 0xff).toByte()
            header[at + 3] = ((value shr 24) and 0xff).toByte()
        }
        fun short(at: Int, value: Int) {
            header[at] = (value and 0xff).toByte()
            header[at + 1] = ((value shr 8) and 0xff).toByte()
        }
        put(0, "RIFF")
        int(4, 36 + dataBytes)
        put(8, "WAVEfmt ")
        int(16, 16)
        short(20, 1)
        short(22, channels)
        int(24, sampleRate)
        int(28, sampleRate * channels * bits / 8)
        short(32, channels * bits / 8)
        short(34, bits)
        put(36, "data")
        int(40, dataBytes)
        val file = File.createTempFile("handoff", ".wav")
        file.outputStream().use { out ->
            out.write(header)
            if (dataBytes > 0) out.write(ByteArray(dataBytes))
        }
        file.deleteOnExit()
        return file
    }

    private companion object {
        const val MAX_BYTES = 25L * 1024 * 1024
    }
}
