package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.db.isShortRecordingDuration
import com.toptomcruise.missy.v2.data.recording.RecordingRuntime
import com.toptomcruise.missy.v2.data.state.MissyRepository
import com.toptomcruise.missy.v2.data.state.RecordingUi
import com.toptomcruise.missy.v2.data.state.SHORT_RECORDING_DELETE_UNDO_PREFIX
import com.toptomcruise.missy.v2.data.state.SILENT_RECORDING_DELETE_UNDO_PREFIX
import com.toptomcruise.missy.v2.data.state.isShortRecordingDiscarded
import com.toptomcruise.missy.v2.data.state.recordedSegmentsDurationMs
import com.toptomcruise.missy.v2.data.state.restoreShortRecordingDeletion
import com.toptomcruise.missy.v2.data.state.restoreSilentRecordingDeletion
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach

/** 票 #547：停止時實際長度 65 秒以內的底部復原提示文案。 */
internal const val SHORT_RECORDING_DISCARDED_MESSAGE = "不到 65${NO_BREAK_SPACE}秒，沒有留下"

internal sealed interface RecordingNavigationEvent {
    data object EnterRecording : RecordingNavigationEvent
    data class ProcessEnded(val recordingId: String) : RecordingNavigationEvent
}

internal fun isLikelyShortRecording(repository: MissyRepository?, current: RecordingUi?): Boolean {
    if (current == null) return false
    val priorMs = repository?.recordedSegmentsDurationMs(current.recordingId) ?: 0L
    return isShortRecordingDuration(priorMs + current.elapsedMs)
}

internal fun shouldGoHomeAfterShortRecording(
    screen: T1Screen,
    recordingId: String?,
    shownProcessingId: String?,
): Boolean = screen == T1Screen.Recording ||
    (screen == T1Screen.Processing && (recordingId == null || shownProcessingId == recordingId))

internal fun isRecordingDeletionUndo(clientMutationId: String): Boolean =
    clientMutationId.startsWith(SILENT_RECORDING_DELETE_UNDO_PREFIX) ||
        clientMutationId.startsWith(SHORT_RECORDING_DELETE_UNDO_PREFIX)

internal fun restoreRecordingDeletion(repository: MissyRepository?, clientMutationId: String): Boolean =
    if (clientMutationId.startsWith(SHORT_RECORDING_DELETE_UNDO_PREFIX)) {
        repository?.restoreShortRecordingDeletion(clientMutationId) == true
    } else {
        repository?.restoreSilentRecordingDeletion(clientMutationId) == true
    }

internal fun bindRecordingEvents(
    source: MissyRepository,
    scope: CoroutineScope,
    navigation: () -> RecordingNavigation,
    currentScreen: () -> T1Screen,
    onRecording: (RecordingUi?) -> Unit,
    onEnterRecording: () -> Unit,
    onProcessEnded: (String) -> Unit,
    onShortDiscarded: (String, String?) -> Unit,
) {
    source.recording.onEach { value ->
        onRecording(value)
        when (val event = navigation().onRecording(value, currentScreen())) {
            RecordingNavigationEvent.EnterRecording -> if (currentScreen() == T1Screen.Home) onEnterRecording()
            is RecordingNavigationEvent.ProcessEnded -> {
                if (source.isShortRecordingDiscarded(event.recordingId)) onShortDiscarded(event.recordingId, null)
                else onProcessEnded(event.recordingId)
            }
            null -> Unit
        }
    }.launchIn(scope)
    RecordingRuntime.shortDiscarded.onEach { event ->
        if (event == null || event.workspaceId != source.workspaceId) return@onEach
        RecordingRuntime.consumeShortDiscarded(event.token)
        // 只在該場仍在前景錄音流裡時才標成使用者停止；背景已結束時不可把 userStopped 卡在 true，否則下一場待錄不會自動進錄音頁。
        if (source.recording.value?.recordingId == event.recordingId) {
            navigation().onUserStop(event.recordingId)
        }
        val token = event.token.takeIf { event.expiresAtMs > source.clock.nowMs() }
        onShortDiscarded(event.recordingId, token)
    }.launchIn(scope)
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
