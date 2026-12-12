package com.toptomcruise.missy.v2.data.recording

import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * 停止後主執行緒的 AudioRecordingCallback 仍可能比 clear 晚一步。
 * 這裡用隨機 begin／publish／end 交錯驗證：一旦結束，同一場的遲到 publish 不能把
 * live 寫回來；B4「接著錄」同一場要能重新開始。
 */
class RecordingRuntimeTest {
    private fun live(recordingId: String, elapsedMs: Long = 1) = RecordingRuntime.Live(
        recordingId = recordingId,
        workspaceId = "ws_test",
        startedAtMs = 0,
        elapsedMs = elapsedMs,
        segmentsSaved = 0,
        silencedSinceMs = null,
        levels = emptyList(),
        autoStopAtMs = 0,
    )

    @Property(tries = 100)
    fun `隨機 begin publish end 序列的 live 與參考狀態一致`(
        @ForAll @Size(min = 0, max = 40) ops: List<@IntRange(min = 0, max = 5) Int>,
    ) {
        RecordingRuntime.reset()
        var active: String? = null
        var ended = false
        var expected: RecordingRuntime.Live? = null

        for ((step, op) in ops.withIndex()) {
            val recordingId = if (op % 2 == 0) "rec_a" else "rec_b"
            when (op % 3) {
                0 -> {
                    RecordingRuntime.begin(recordingId)
                    active = recordingId
                    ended = false
                    expected = null
                }
                1 -> {
                    val value = live(recordingId, elapsedMs = step.toLong())
                    RecordingRuntime.publish(value)
                    if (active == recordingId && !ended) expected = value
                }
                2 -> {
                    RecordingRuntime.end(recordingId)
                    if (active == recordingId) {
                        ended = true
                        expected = null
                    }
                }
            }
            assertEquals(expected, RecordingRuntime.live.value, "op=$op ops=$ops")
        }
    }

    @Test
    fun `結束後遲到的 publish 不會把 live 寫回來`() {
        RecordingRuntime.reset()
        RecordingRuntime.begin("rec_a")
        RecordingRuntime.publish(live("rec_a", elapsedMs = 10))
        RecordingRuntime.end("rec_a")

        assertNull(RecordingRuntime.live.value)
        RecordingRuntime.publish(live("rec_a", elapsedMs = 20))
        assertNull(RecordingRuntime.live.value)
    }

    @Test
    fun `B4 接著錄同一場要能重新開始`() {
        RecordingRuntime.reset()
        RecordingRuntime.begin("rec_a")
        RecordingRuntime.publish(live("rec_a", elapsedMs = 10))
        RecordingRuntime.end("rec_a")

        RecordingRuntime.begin("rec_a")
        val resumed = live("rec_a", elapsedMs = 20)
        RecordingRuntime.publish(resumed)

        assertEquals(resumed, RecordingRuntime.live.value)
    }

    @Test
    fun `下一場開始後只接受新場次`() {
        RecordingRuntime.reset()
        RecordingRuntime.begin("rec_a")
        RecordingRuntime.publish(live("rec_a"))
        RecordingRuntime.end("rec_a")

        RecordingRuntime.begin("rec_b")
        RecordingRuntime.publish(live("rec_a", elapsedMs = 99))
        assertNull(RecordingRuntime.live.value)
        val next = live("rec_b", elapsedMs = 1)
        RecordingRuntime.publish(next)
        assertEquals(next, RecordingRuntime.live.value)
    }
}
