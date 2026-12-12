package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.state.RecordingUi

internal sealed interface RecordingNavigationEvent {
    data object EnterRecording : RecordingNavigationEvent
    data class ProcessEnded(val recordingId: String) : RecordingNavigationEvent
}

/**
 * 錄音導覽政策：只有真正開始錄音或 App 重開發現正在錄才自動進錄音頁；
 * 計時更新不得把人從處理頁或首頁拉回去。
 */
internal class RecordingNavigation {
    private var lastLiveId: String? = null
    private var userStopped = false

    fun onUserStart(recordingId: String?) {
        if (recordingId != null) lastLiveId = recordingId
        userStopped = false
    }

    fun onUserStop(recordingId: String?) {
        if (recordingId != null) lastLiveId = recordingId
        userStopped = true
    }

    fun onRecording(value: RecordingUi?, current: T1Screen): RecordingNavigationEvent? {
        if (value != null) {
            val newSession = value.recordingId != lastLiveId
            lastLiveId = value.recordingId
            return if (newSession && !userStopped && current == T1Screen.Home) {
                RecordingNavigationEvent.EnterRecording
            } else {
                null
            }
        }
        val endedId = lastLiveId
        val autoEnded = !userStopped
        lastLiveId = null
        userStopped = false
        return if (endedId != null && autoEnded) RecordingNavigationEvent.ProcessEnded(endedId) else null
    }
}
