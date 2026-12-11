package com.toptomcruise.missy.v2.data.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class WavSegmentWriterTest {
    @Test
    fun `關檔後標頭長度與實際資料一致`() {
        val dir = Files.createTempDirectory("wav").toFile()
        val file = java.io.File(dir, "00000.wav")
        val writer = WavSegmentWriter(file, sampleRate = 100)
        val samples = ShortArray(100) { it.toShort() }
        repeat(3) { writer.write(samples, 0, samples.size) }
        writer.close()

        val bytes = file.readBytes()
        val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 8, header.getInt(4))
        assertEquals("data", String(bytes, 36, 4, Charsets.US_ASCII))
        assertEquals(bytes.size - 44, header.getInt(40))
        assertEquals(300, header.getInt(40) / 2)
        assertTrue(bytes.size > 44)
    }

    @Test
    fun `空檔也是合法 WAV`() {
        val dir = Files.createTempDirectory("wav").toFile()
        val file = java.io.File(dir, "00001.wav")
        WavSegmentWriter(file, sampleRate = 100).close()
        val bytes = file.readBytes()
        assertEquals(44, bytes.size)
        assertEquals(0, ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(40))
    }

    @Test
    fun `重開同一路徑會截斷舊內容`() {
        val dir = Files.createTempDirectory("wav").toFile()
        val file = java.io.File(dir, "00002.wav")
        WavSegmentWriter(file, 100).apply {
            write(ShortArray(200), 0, 200)
            close()
        }
        assertFalse(file.length() == 44L)
        WavSegmentWriter(file, 100).apply {
            write(ShortArray(10), 0, 10)
            close()
        }
        assertEquals(44 + 20, file.length())
    }
}
