package com.toptomcruise.missy.v2.data.recording

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 錄音中的即時狀態只留在手機（recording.proto：錄音中不上傳）。
 * Service 是唯一寫入者；畫面的 B1／B2／B3／B4 都讀 [live] 與 [lastError]。
 */
object RecordingRuntime {
    data class Live(
        val recordingId: String,
        val workspaceId: String,
        val startedAtMs: Long,
        val elapsedMs: Long,
        val segmentsSaved: Int,
        val silencedSinceMs: Long?,
        val levels: List<Float>,
        val autoStopAtMs: Long,
    )

    const val LEVEL_BARS = 24

    private val _live = MutableStateFlow<Live?>(null)
    val live: StateFlow<Live?> = _live.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    fun publish(value: Live) {
        _live.value = value
    }

    fun clear() {
        _live.value = null
    }

    fun fail(message: String) {
        _lastError.value = message
    }

    fun clearError() {
        _lastError.value = null
    }
}
