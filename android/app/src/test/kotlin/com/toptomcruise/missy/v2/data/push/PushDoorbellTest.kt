package com.toptomcruise.missy.v2.data.push

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 票 #487：FCM 門鈴訊號只認 event 與不透明編號；多帶任何欄位或格式不對都丟掉。 */
class PushDoorbellTest {
    @Test
    fun `只接受事件類型與不透明編號兩個欄位`() {
        val id = PushDoorbell.opaqueId("ws_test", "rec_1")
        assertEquals("e00622621d64fec0bbaf85b3d8ed24c8c253858b982e90a0de1852216d5ec37f", id)
        assertEquals(
            PushDoorbell("draft_ready", id),
            PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to id)),
        )
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to id, "brand" to "晴禾")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to id, "title" to "林經理")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to id, "body" to "摘要")))
        assertNull(PushDoorbell.parse(mapOf("event" to "other_event", "id" to id)))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "rec_0900000000")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "有中文")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "$id ")))
    }
}
