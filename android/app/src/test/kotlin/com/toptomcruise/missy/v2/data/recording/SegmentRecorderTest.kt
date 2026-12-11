package com.toptomcruise.missy.v2.data.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class SegmentRecorderTest {
    @Test
    fun `25 分鐘切成 3 段且最後一段不補滿`() {
        val dir = Files.createTempDirectory("rec").toFile()
        val segments = mutableListOf<SegmentFile>()
        val recorder = SegmentRecorder(dir, sampleRate = 100) { segments += it }
        recorder.start("rec_test")
        val oneSecond = ShortArray(100)
        // 25 分鐘＝1500 秒
        repeat(1500) { recorder.write(oneSecond, 0, oneSecond.size) }
        recorder.finish()

        assertEquals(3, segments.size)
        assertEquals(0L, segments[0].startMs)
        assertEquals(600_000L, segments[0].endMs)
        assertEquals(600_000L, segments[1].startMs)
        assertEquals(1_200_000L, segments[1].endMs)
        assertEquals(1_200_000L, segments[2].startMs)
        assertEquals(1_500_000L, segments[2].endMs)
        assertEquals(3, recorder.segmentsSaved)
        assertTrue(segments.all { it.file.isFile && it.digest.startsWith("sha256:") })
    }

    @Test
    fun `空段不落庫`() {
        val dir = Files.createTempDirectory("rec").toFile()
        val segments = mutableListOf<SegmentFile>()
        val recorder = SegmentRecorder(dir, sampleRate = 100) { segments += it }
        recorder.start("rec_empty")
        recorder.finish()
        assertEquals(0, segments.size)
        assertEquals(0, recorder.segmentsSaved)
    }
}
