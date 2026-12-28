package com.toptomcruise.missy.v2.data.push

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 票 #487：FCM 門鈴訊號只認 event 與不透明編號；多帶任何欄位或格式不對都丟掉。 */
class PushDoorbellTest {
    @Test
    fun `只接受事件類型與不透明編號兩個欄位`() {
        assertEquals(
            PushDoorbell("draft_ready", "rec_20261228_abc"),
            PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "rec_20261228_abc")),
        )
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "rec_1", "brand" to "晴禾")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "rec_1", "title" to "林經理")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "rec_1", "body" to "摘要")))
        assertNull(PushDoorbell.parse(mapOf("event" to "other_event", "id" to "rec_1")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "有中文")))
        assertNull(PushDoorbell.parse(mapOf("event" to "draft_ready", "id" to "rec_1 ")))
    }
}
