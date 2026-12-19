package com.toptomcruise.missy.v2.data.handoff

import java.time.Instant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 助手狀態 provider 的公開線路格式（票 #183）。
 * 字串照小 app HandoffService.statusJson 真的會送出的形狀：sources 的線路順序是
 * PHONE_INCOMING、CLOUD_PBX、LINE_CALL、GOOGLE_MEET；畫面投影固定排成電話→LINE→分機→Meet。
 */
class RecorderHelperStatusTest {
    @Test
    fun `READY 回報解析出待交接段數、來源與 canonical 順序`() {
        val raw = """
            {"schemaVersion":1,"protocol":1,"state":"READY","problem":null,
             "pendingHandoffs":0,"oldestPendingAt":null,
             "sources":[
               {"kind":"PHONE_INCOMING","enabled":true},
               {"kind":"CLOUD_PBX","enabled":false},
               {"kind":"LINE_CALL","enabled":true},
               {"kind":"GOOGLE_MEET","enabled":false}
             ]}
        """.trimIndent()

        val report = RecorderHelperStatus.parse(raw)

        assertNotNull(report)
        assertEquals(RecorderHelperState.READY, report!!.state)
        assertNull(report.problem)
        assertEquals(0, report.pendingHandoffs)
        assertNull(report.oldestPendingAtMs)
        assertEquals(
            listOf(
                RecorderSource(RecorderSourceKind.PHONE, true),
                RecorderSource(RecorderSourceKind.LINE_CALL, true),
                RecorderSource(RecorderSourceKind.CLOUD_PBX, false),
                RecorderSource(RecorderSourceKind.GOOGLE_MEET, false),
            ),
            report.sources,
        )
    }

    @Test
    fun `UNAVAILABLE 回報保留實際原因、最早待交接時間與來源`() {
        val oldest = "2026-12-19T05:34:00Z"
        val raw = """
            {"schemaVersion":1,"protocol":1,"state":"UNAVAILABLE","problem":"NOT_RESTORED_AFTER_BOOT",
             "pendingHandoffs":2,"oldestPendingAt":"$oldest",
             "sources":[
               {"kind":"PHONE_INCOMING","enabled":true},
               {"kind":"CLOUD_PBX","enabled":false},
               {"kind":"LINE_CALL","enabled":false},
               {"kind":"GOOGLE_MEET","enabled":false}
             ]}
        """.trimIndent()

        val report = RecorderHelperStatus.parse(raw)!!

        assertEquals(RecorderHelperState.UNAVAILABLE, report.state)
        assertEquals(RecorderHelperProblem.NOT_RESTORED_AFTER_BOOT, report.problem)
        assertEquals(2, report.pendingHandoffs)
        assertEquals(Instant.parse(oldest).toEpochMilli(), report.oldestPendingAtMs)
        assertEquals(
            listOf(true, false, false, false),
            report.sources.map { it.enabled },
        )
    }

    @Test
    fun `SETUP_INCOMPLETE 回報即使來源全關也能解析`() {
        val raw = """
            {"schemaVersion":1,"protocol":1,"state":"SETUP_INCOMPLETE","problem":null,
             "pendingHandoffs":0,"oldestPendingAt":null,
             "sources":[
               {"kind":"PHONE_INCOMING","enabled":false},
               {"kind":"CLOUD_PBX","enabled":false},
               {"kind":"LINE_CALL","enabled":false},
               {"kind":"GOOGLE_MEET","enabled":false}
             ]}
        """.trimIndent()

        val report = RecorderHelperStatus.parse(raw)!!

        assertEquals(RecorderHelperState.SETUP_INCOMPLETE, report.state)
        assertNull(report.problem)
        assertEquals(4, report.sources.size)
    }

    @Test
    fun `電話來源也接受去電種類並合併成同一個電話列`() {
        val raw = readyJson(phoneKind = "PHONE_OUTGOING")

        val report = RecorderHelperStatus.parse(raw)!!

        assertEquals(RecorderSourceKind.PHONE, report.sources.first().kind)
        assertEquals(4, report.sources.size)
    }

    @Test
    fun `待交接段數缺欄位或負數是壞資料，不能當成 0 段`() {
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"pendingHandoffs\":0,", "")))
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"pendingHandoffs\":0", "\"pendingHandoffs\":-1")))
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"pendingHandoffs\":0", "\"pendingHandoffs\":\"0\"")))
    }

    @Test
    fun `未知狀態、版本不符、未知原因字串或壞格式都不信任`() {
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"state\":\"READY\"", "\"state\":\"CHECKING\"")))
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"protocol\":1", "\"protocol\":2")))
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"schemaVersion\":1", "\"schemaVersion\":2")))
        assertNull(RecorderHelperStatus.parse(readyJson().replace("\"problem\":null", "\"problem\":\"BOGUS\"")))
        assertNull(RecorderHelperStatus.parse(null))
        assertNull(RecorderHelperStatus.parse(""))
        assertNull(RecorderHelperStatus.parse("{"))
    }

    @Test
    fun `來源清單缺項、重複或未知種類是壞資料`() {
        val missing = """
            {"schemaVersion":1,"protocol":1,"state":"READY","problem":null,
             "pendingHandoffs":0,"oldestPendingAt":null,
             "sources":[
               {"kind":"PHONE_INCOMING","enabled":true},
               {"kind":"CLOUD_PBX","enabled":false},
               {"kind":"LINE_CALL","enabled":true}
             ]}
        """.trimIndent()
        val duplicate = readyJson().replace("\"kind\":\"LINE_CALL\"", "\"kind\":\"PHONE_INCOMING\"")
        val unknown = readyJson().replace("\"kind\":\"LINE_CALL\"", "\"kind\":\"TELEGRAM_CALL\"")

        assertNull(RecorderHelperStatus.parse(missing))
        assertNull(RecorderHelperStatus.parse(duplicate))
        assertNull(RecorderHelperStatus.parse(unknown))
    }

    @Test
    fun `只有最早待交接時間格式壞掉時丟掉該欄，其餘照常`() {
        val raw = """
            {"schemaVersion":1,"protocol":1,"state":"UNAVAILABLE","problem":"PAIRING_LOST",
             "pendingHandoffs":1,"oldestPendingAt":"not-a-date",
             "sources":[
               {"kind":"PHONE_INCOMING","enabled":true},
               {"kind":"CLOUD_PBX","enabled":false},
               {"kind":"LINE_CALL","enabled":false},
               {"kind":"GOOGLE_MEET","enabled":false}
             ]}
        """.trimIndent()

        val report = RecorderHelperStatus.parse(raw)!!

        assertEquals(RecorderHelperState.UNAVAILABLE, report.state)
        assertEquals(RecorderHelperProblem.PAIRING_LOST, report.problem)
        assertEquals(1, report.pendingHandoffs)
        assertNull(report.oldestPendingAtMs)
        assertTrue(report.sources.isNotEmpty())
    }

    private fun readyJson(phoneKind: String = "PHONE_INCOMING"): String = """
        {"schemaVersion":1,"protocol":1,"state":"READY","problem":null,
         "pendingHandoffs":0,"oldestPendingAt":null,
         "sources":[
           {"kind":"$phoneKind","enabled":true},
           {"kind":"CLOUD_PBX","enabled":false},
           {"kind":"LINE_CALL","enabled":true},
           {"kind":"GOOGLE_MEET","enabled":false}
         ]}
    """.trimIndent()
}
