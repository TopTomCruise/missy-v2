package com.toptomcruise.missy.v2.data.push

/**
 * 票 #487：FCM 無內容門鈴訊號。只接受 event 與不透明編號兩個欄位；
 * 多帶任何欄位、事件不認得或編號格式不對都當雜訊丟掉，不寫資料也不通知。
 */
data class PushDoorbell(
    val event: String,
    val opaqueId: String,
) {
    companion object {
        const val EVENT_DRAFT_READY = "draft_ready"
        private val OPAQUE_ID = Regex("^[A-Za-z0-9_:-]{1,160}$")

        fun parse(data: Map<String, String>): PushDoorbell? {
            if (data.size != 2) return null
            val event = data["event"] ?: return null
            val id = data["id"] ?: return null
            if (event != EVENT_DRAFT_READY || !OPAQUE_ID.matches(id)) return null
            return PushDoorbell(event, id)
        }
    }
}
