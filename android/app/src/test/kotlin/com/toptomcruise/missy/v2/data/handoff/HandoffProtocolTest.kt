package com.toptomcruise.missy.v2.data.handoff

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 助手 → V2 的交接協定（票 #181）：解析小 app 真的會送出的那一份 JSON。
 * 電話號碼、姓名、雙聲道標籤都在 payload 裡，但 V2 的模型不帶它們：不入庫、不進檔名。
 */
class HandoffProtocolTest {
    private val occurred = Instant.parse("2026-12-18T06:00:00Z")

    @Test
    fun `合法交接解析出段數來源與各段時長`() {
        val handoff = ok(payload())

        assertEquals("hnd_20261218_abc", handoff.handoffId)
        assertEquals(HandoffSource.PHONE_INCOMING, handoff.sourceKind)
        assertEquals(occurred.toEpochMilli(), handoff.occurredAtMs)
        assertEquals(1_200_000L, handoff.durationMs)
        assertEquals(listOf(1, 2), handoff.segments.map { it.sequence })
        assertEquals(listOf(600_000L, 600_000L), handoff.segments.map { it.durationMs })
        assertTrue(handoff.complete)
    }

    @Test
    fun `電話號碼與姓名不進入 V2 的模型`() {
        val handoff = ok(payload(phone = "+886912345678", name = "王小明"))

        val text = handoff.toString()
        assertFalse(text.contains("886912345678"), "電話號碼不進 V2 的模型：$text")
        assertFalse(text.contains("王小明"), "對方姓名不進 V2 的模型：$text")
    }

    @Test
    fun `同一份交接得到同一個場次識別且檔名不含電話或姓名`() {
        val first = HandoffProtocol.recordingIdFor("hnd_20261218_abc")
        val again = HandoffProtocol.recordingIdFor("hnd_20261218_abc")
        val other = HandoffProtocol.recordingIdFor("hnd_20261218_xyz")

        assertEquals(first, again, "重送同一份要認回同一場")
        assertNotEquals(first, other, "不同交接不能撞同一場")
        assertTrue(first.matches(Regex("""rec_[0-9a-f]{30}""")), "場次識別只能是固定長度的十六進位：$first")
    }

    @Test
    fun `缺段整份拒收`() {
        val parsed = HandoffProtocol.parse(
            payload(segments = listOf(segment(1, 600_000), segment(3, 600_000))),
        )

        assertEquals("segment.sequence", invalidReason(parsed))
    }

    @Test
    fun `長通話單段超過十分鐘仍可解析，交由收件端本機分段`() {
        val long = 2 * 60 * 60_000L + 3_000L
        val handoff = ok(payload(segments = listOf(segment(1, long)), durationMs = long))

        assertEquals(1, handoff.segments.size)
        assertEquals(long, handoff.segments.single().durationMs)
        assertEquals(long, handoff.durationMs)
    }

    @Test
    fun `長通話超過可分段上限時回報超限，留下永久收據`() {
        val tooLong = HandoffProtocol.MAX_SEGMENTS * HandoffProtocol.MAX_SEGMENT_MS + 1
        assertEquals(
            HandoffIntake.REASON_TOO_MANY_SEGMENTS,
            invalidReason(HandoffProtocol.parse(payload(segments = listOf(segment(1, tooLong)), durationMs = tooLong))),
        )
    }

    @Test
    fun `超過二十四段整份拒收`() {
        val many = (1..25).map { segment(it, 1_000) }
        assertEquals(
            HandoffIntake.REASON_TOO_MANY_SEGMENTS,
            invalidReason(HandoffProtocol.parse(payload(segments = many))),
            "超限要與缺段分開，接收器才知道要留下永久收據",
        )
    }

    @Test
    fun `段檔不在這一份交接的目錄裡整份拒收`() {
        assertEquals(
            "segment.uri",
            invalidReason(HandoffProtocol.parse(payload(segments = listOf(segment(1, 1_000, handoffId = "hnd_other"))))),
        )
    }

    @Test
    fun `沒有音訊的交接不建立錄音`() {
        val parsed = HandoffProtocol.parse(payload(kind = "NO_AUDIO", segments = emptyList()))

        assertEquals(HandoffKind.METADATA_ONLY, ok(parsed).kind)
        assertTrue(ok(parsed).segments.isEmpty())
    }

    @Test
    fun `S-152 來電交接使用原識別且在傳送五秒後到期`() {
        val call = okCallStart(
            """{"schemaVersion":1,"protocol":1,"kind":"CALL_STARTED","handoffId":"qa-call-123",""" +
                """"sourceKind":"PHONE_INCOMING","occurredAt":"$occurred"}""",
        )

        assertEquals("qa-call-123", call.handoffId)
        assertEquals(HandoffSource.PHONE_INCOMING, call.sourceKind)
        assertEquals(2_000L, call.remainingMillis(occurred.plusSeconds(3)))
        assertEquals(0L, call.remainingMillis(occurred.plusSeconds(5)))
        assertEquals(5_000L, call.remainingMillis(occurred.minusSeconds(1)))
    }

    @Test
    fun `壞掉的 payload 仍能從中讀出交接識別以回覆拒收`() {
        assertEquals("hnd_broken_1", HandoffProtocol.handoffId(raw = """{"handoffId":"hnd_broken_1","kind":"AUDIO"}"""))
        assertNull(HandoffProtocol.handoffId(raw = "{not json"))
    }

    @Test
    fun `回覆助手的話只帶識別狀態與原因`() {
        assertEquals(
            """{"schemaVersion":1,"protocol":1,"handoffId":"hnd_1","status":"REJECTED","problem":"BAD_AUDIO"}""",
            HandoffProtocol.ack("hnd_1", "REJECTED", "BAD_AUDIO"),
        )
    }

    // ---------------------------------------------------------------- 測試資料

    private fun ok(raw: String): Handoff {
        val parsed = HandoffProtocol.parse(raw)
        assertTrue(parsed is HandoffProtocol.Parsed.Ok, "預期合法：$parsed")
        return (parsed as HandoffProtocol.Parsed.Ok).value
    }

    private fun ok(parsed: HandoffProtocol.Parsed<Handoff>): Handoff {
        assertTrue(parsed is HandoffProtocol.Parsed.Ok, "預期合法：$parsed")
        return (parsed as HandoffProtocol.Parsed.Ok).value
    }

    private fun okCallStart(raw: String): CallStart {
        val parsed = HandoffProtocol.parseCallStart(raw)
        assertTrue(parsed is HandoffProtocol.Parsed.Ok, "預期合法：$parsed")
        return (parsed as HandoffProtocol.Parsed.Ok).value
    }

    private fun invalidReason(parsed: HandoffProtocol.Parsed<Handoff>): String {
        assertTrue(parsed is HandoffProtocol.Parsed.Invalid, "預期拒收：$parsed")
        return (parsed as HandoffProtocol.Parsed.Invalid).reason
    }

    private fun segment(sequence: Int, durationMs: Long, handoffId: String = "hnd_20261218_abc") =
        """{"sequence":$sequence,"durationMs":$durationMs,""" +
            """"uri":"content://com.toptomcruise.missy.recorderhelper.files/handoffs/$handoffId/$sequence.wav"}"""

    /** 助手 HandoffEntry.toJson 的形狀；括號順序照小 app，V2 不能只認自己想像的格式。 */
    private fun payload(
        kind: String = "AUDIO",
        phone: String? = "+886900000000",
        name: String? = "客戶",
        channelLayout: String = "MONO_MIXED",
        segments: List<String> = listOf(segment(1, 600_000), segment(2, 600_000)),
        durationMs: Long? = null,
    ): String = buildString {
        append('{')
        append(""""schemaVersion":1,"protocol":1,"kind":"$kind","handoffId":"hnd_20261218_abc",""")
        append(""""sourceKind":"PHONE_INCOMING","occurredAt":"$occurred","durationMs":${durationMs ?: 1200000},""")
        if (kind == "AUDIO") {
            append(""""direction":"INCOMING","phoneNumber":"$phone","callerName":"$name",""")
            append(""""audioSides":"BOTH","complete":true,""")
            append(""""channelLayout":"$channelLayout","segments":[${segments.joinToString(",")}]""")
        } else {
            append(""""direction":"INCOMING","phoneNumber":"$phone","callerName":"$name","audioSides":null,""")
            append(""""complete":false,"segments":[]""")
        }
        append('}')
    }
}
