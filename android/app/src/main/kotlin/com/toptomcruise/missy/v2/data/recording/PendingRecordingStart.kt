package com.toptomcruise.missy.v2.data.recording

import org.json.JSONObject

/** local_setting key：待開始的錄音請求（只存帳號、行程編號與請求編號，不存標題）。 */
internal const val PENDING_RECORDING_START_KEY = "pending_recording_start_v1"

/**
 * 票 #186 退修：按下開始錄音那一刻產生的待開始請求。
 * 權限／空間回呼只認這筆；撐過 Activity 重建；帳號不同、登出、取消或壞掉都不開始。
 */
internal data class PendingRecordingStart(
    val workspaceId: String,
    val occurrenceKey: String?,
    val requestId: String,
)

internal object PendingRecordingStarts {
    fun encode(request: PendingRecordingStart): String =
        JSONObject()
            .put("workspaceId", request.workspaceId)
            .put("requestId", request.requestId)
            .put("occurrenceKey", request.occurrenceKey ?: JSONObject.NULL)
            .toString()

    /** 讀不懂、欄位缺、型別不對、行程編號空白都算壞掉，回 null 讓呼叫端清掉不開始。 */
    fun decode(raw: String?): PendingRecordingStart? {
        if (raw.isNullOrBlank()) return null
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val workspaceId = json.opt("workspaceId") as? String ?: return null
        val requestId = json.opt("requestId") as? String ?: return null
        if (workspaceId.isBlank() || requestId.isBlank()) return null
        val occurrenceKey = when {
            !json.has("occurrenceKey") || json.isNull("occurrenceKey") -> null
            else -> json.opt("occurrenceKey") as? String ?: return null
        }
        if (occurrenceKey != null && occurrenceKey.isBlank()) return null
        return PendingRecordingStart(
            workspaceId = workspaceId,
            occurrenceKey = occurrenceKey,
            requestId = requestId,
        )
    }
}
