package com.toptomcruise.missy.v2.data.recording

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 錄音中的即時狀態只留在手機（recording.proto：錄音中不上傳）。
 * Service 是唯一寫入者；畫面的 B1／B2／B3／B4 都讀 [live] 與 [lastError]。
 *
 * 停止錄音時 AudioRecordingCallback 仍可能在 main thread 晚一步執行，
 * 所以「這場結束了沒」由這裡的狀態擋，不靠 Service 的呼叫順序：
 * [end] 之後同一個 recordingId 的 [publish] 一律丟掉；下一場或 B4 接著錄
 * 同一場要先 [begin] 才會再接受。狀態檢查與寫入在同一個鎖內完成，
 * 避免 capture thread 與 main thread 交錯時把已清掉的 live 寫回來。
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

    private val lock = Any()
    private var activeRecordingId: String? = null
    private var ended = false

    private val _live = MutableStateFlow<Live?>(null)
    val live: StateFlow<Live?> = _live.asStateFlow()

    /** 錯誤帶著帳號：甲的收音錯誤只給甲看，換成乙不會在乙的畫面出現。 */
    data class Failure(val workspaceId: String, val message: String)

    const val NO_WORKSPACE = ""

    /**
     * 不知道帳號的錯誤（舊呼叫端）歸給「當下登入的那個帳號」，由 [com.toptomcruise.missy.v2.data.account.Accounts]
     * 接上；沒有人登入就記成不屬於任何帳號，任何畫面都看不到。
     */
    @Volatile
    var currentWorkspace: () -> String? = { null }

    private val _failure = MutableStateFlow<Failure?>(null)
    val failure: StateFlow<Failure?> = _failure.asStateFlow()

    /** 每個帳號自己看得到的那一則錯誤；同步更新，讀 `.value` 不會拿到上一則。 */
    private val perWorkspace = java.util.concurrent.ConcurrentHashMap<String, MutableStateFlow<String?>>()

    fun errorFor(workspaceId: String): StateFlow<String?> =
        perWorkspace.getOrPut(workspaceId) { MutableStateFlow(messageFor(workspaceId)) }

    private fun messageFor(workspaceId: String): String? =
        _failure.value
            ?.takeIf { workspaceId != NO_WORKSPACE && it.workspaceId == workspaceId }
            ?.message

    /** 開始（或 B4 重新開始）一場錄音；即使是同一個 recordingId 也重新開放 publish。 */
    fun begin(recordingId: String) {
        synchronized(lock) {
            activeRecordingId = recordingId
            ended = false
            _live.value = null
        }
    }

    /** 只有目前這場、還沒結束的狀態可以寫入；遲到的回呼會落在這個判斷外。 */
    fun publish(value: Live) {
        synchronized(lock) {
            if (ended || activeRecordingId != value.recordingId) return
            _live.value = value
        }
    }

    /** 結束這場；live 立刻變 null，之後同一場的 publish 都被拒絕直到下一次 [begin]。 */
    fun end(recordingId: String) {
        synchronized(lock) {
            if (activeRecordingId != recordingId) return
            ended = true
            _live.value = null
        }
    }

    fun isActive(recordingId: String): Boolean = synchronized(lock) { !ended && activeRecordingId == recordingId }

    fun fail(workspaceId: String, message: String) {
        _failure.value = Failure(workspaceId, message)
        perWorkspace.forEach { (workspace, flow) -> flow.value = messageFor(workspace) }
    }

    /** 不知道帳號的呼叫端（測試、舊路徑）：歸給當下登入的帳號；沒人就誰都看不到。 */
    fun fail(message: String) = fail(currentWorkspace() ?: NO_WORKSPACE, message)

    fun clearError() {
        _failure.value = null
        perWorkspace.forEach { (workspace, flow) -> flow.value = messageFor(workspace) }
    }

    internal fun reset() {
        synchronized(lock) {
            activeRecordingId = null
            ended = false
            _live.value = null
            _failure.value = null
            perWorkspace.values.forEach { it.value = null }
        }
    }
}
