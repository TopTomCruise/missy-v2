package com.toptomcruise.missy.v2.data.push

import java.security.MessageDigest

/**
 * 票 #487：FCM 無內容門鈴訊號。只接受 event 與工作區限定的不透明編號兩個欄位；
 * 多帶任何欄位、事件不認得或編號不是 64 位十六進位都當雜訊丟掉，不寫資料也不通知。
 */
data class PushDoorbell(
    val event: String,
    val opaqueId: String,
) {
    companion object {
        const val EVENT_DRAFT_READY = "draft_ready"
        private val OPAQUE_ID = Regex("^[0-9a-f]{64}$")

        /** 與雲端相同的公式：SHA-256("missy.doorbell.v1\n" + workspaceId + "\n" + recordingId) 十六進位。 */
        fun opaqueId(workspaceId: String, recordingId: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("missy.doorbell.v1\n$workspaceId\n$recordingId".toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun parse(data: Map<String, String>): PushDoorbell? {
            if (data.size != 2) return null
            val event = data["event"] ?: return null
            val id = data["id"] ?: return null
            if (event != EVENT_DRAFT_READY || !OPAQUE_ID.matches(id)) return null
            return PushDoorbell(event, id)
        }
    }
}
