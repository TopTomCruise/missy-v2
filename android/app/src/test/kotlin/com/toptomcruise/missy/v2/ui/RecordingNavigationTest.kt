package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.RecordingUi
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 停止後計時更新不能再把人拉回錄音頁；自動停止要自己進處理頁。 */
class RecordingNavigationTest {
    private fun live(id: String) = RecordingUi(
        recordingId = id,
        startedAtMs = 1_000,
        elapsedMs = 5_000,
        segmentsSaved = 1,
        silencedSinceMs = null,
        levels = listOf(0.4f),
        autoStopAtMs = 100_000,
        error = null,
    )

    private fun apply(
        navigation: RecordingNavigation,
        flow: MutableStateFlow<RecordingUi?>,
        screen: T1Screen,
    ): T1Screen = when (navigation.onRecording(flow.value, screen)) {
        RecordingNavigationEvent.EnterRecording -> T1Screen.Recording
        is RecordingNavigationEvent.ProcessEnded -> T1Screen.Processing
        null -> screen
    }

    @Test
    fun userStopStaysOnProcessingWhileTimerValuesKeepComing() {
        val flow = MutableStateFlow<RecordingUi?>(live("rec_1"))
        val navigation = RecordingNavigation()
        var screen = apply(navigation, flow, T1Screen.Home)
        assertEquals(T1Screen.Recording, screen)

        navigation.onUserStop("rec_1")
        screen = T1Screen.Processing
        repeat(3) {
            flow.value = live("rec_1")
            screen = apply(navigation, flow, screen)
        }
        assertEquals(T1Screen.Processing, screen)

        flow.value = null
        screen = apply(navigation, flow, screen)
        assertEquals(T1Screen.Processing, screen)
    }

    @Test
    fun autoStopEndsOnProcessing() {
        val flow = MutableStateFlow<RecordingUi?>(live("rec_1"))
        val navigation = RecordingNavigation()
        var screen = apply(navigation, flow, T1Screen.Home)
        assertEquals(T1Screen.Recording, screen)

        flow.value = null
        screen = apply(navigation, flow, screen)
        assertEquals(T1Screen.Processing, screen)
    }

    @Test
    fun backHomeIsNotPulledBackByTimerUpdates() {
        val flow = MutableStateFlow<RecordingUi?>(live("rec_1"))
        val navigation = RecordingNavigation()
        var screen = apply(navigation, flow, T1Screen.Home)
        assertEquals(T1Screen.Recording, screen)

        screen = T1Screen.Home
        repeat(3) {
            flow.value = live("rec_1")
            screen = apply(navigation, flow, screen)
        }
        assertEquals(T1Screen.Home, screen)
    }
}
