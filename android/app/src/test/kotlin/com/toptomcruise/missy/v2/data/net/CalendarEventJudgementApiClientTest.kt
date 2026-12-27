package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.CalendarEventJudgementEvent
import com.toptomcruise.missy.v2.CalendarEventJudgementExample
import com.toptomcruise.missy.v2.CalendarEventJudgementRequest
import com.toptomcruise.missy.v2.CalendarEventVerdict
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/**
 * 票 #258：手機呼叫行程判斷端點；本文沿用契約 proto JSON，只帶標題、起訖時間與例子（標題＋錄或不錄），
 * 不帶與會者、地點、內文或行事曆名稱。總期限 20 秒且不跟隨轉址，沿用 #256 的做法。
 */
class CalendarEventJudgementApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = { "session-token" },
            deviceId = { "device_test" },
        )
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun request(examples: List<CalendarEventJudgementExample> = listOf(
        CalendarEventJudgementExample.newBuilder().setTitle("泓宇科技・年度提案").setRecord(true).build(),
        CalendarEventJudgementExample.newBuilder().setTitle("晚間聚餐").setRecord(false).build(),
    )) = CalendarEventJudgementRequest.newBuilder()
        .addEvents(
            CalendarEventJudgementEvent.newBuilder()
                .setOccurrenceKey("work|ev1|0").setTitle("晴禾選品・五店擴點討論")
                .setStartMs(1_797_559_200_000L).setEndMs(1_797_562_800_000L),
        )
        .addEvents(
            CalendarEventJudgementEvent.newBuilder()
                .setOccurrenceKey("work|ev2|0").setTitle("晚間聚餐")
                .setStartMs(1_797_577_200_000L).setEndMs(1_797_580_800_000L),
        )
        .addAllExamples(examples)
        .build()

    @Test
    fun `判斷只送契約行程與例子，回應解析成契約 results`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"results":[{"occurrenceKey":"work|ev1|0","verdict":"CALENDAR_EVENT_VERDICT_BUSINESS"},{"occurrenceKey":"work|ev2|0","verdict":"CALENDAR_EVENT_VERDICT_NOT_BUSINESS"}]}""",
            ),
        )
        val response = api.judgeCalendarEvents(request())

        assertEquals(2, response.resultsCount)
        assertEquals("work|ev1|0", response.resultsList[0].occurrenceKey)
        assertEquals(CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS, response.resultsList[0].verdict)
        assertEquals(CalendarEventVerdict.CALENDAR_EVENT_VERDICT_NOT_BUSINESS, response.resultsList[1].verdict)

        val sent = server.takeRequest()
        assertEquals("POST", sent.method)
        assertEquals("/v1/calendar/event-judgements", sent.path)
        assertEquals("Bearer session-token", sent.getHeader("authorization"))
        assertTrue(sent.getHeader("content-type").orEmpty().startsWith("application/json"))
        val raw = sent.body.readUtf8()
        val json = JSONObject(raw)
        assertEquals(setOf("events", "examples"), json.keys().asSequence().toSet())
        val events = json.getJSONArray("events")
        val first = events.getJSONObject(0)
        assertEquals(setOf("occurrenceKey", "title", "startMs", "endMs"), first.keys().asSequence().toSet())
        assertEquals("work|ev1|0", first.getString("occurrenceKey"))
        assertEquals("晴禾選品・五店擴點討論", first.getString("title"))
        assertEquals("1797559200000", first.getString("startMs"))
        assertEquals("1797562800000", first.getString("endMs"))
        val examples = json.getJSONArray("examples")
        assertEquals(setOf("title", "record"), examples.getJSONObject(0).keys().asSequence().toSet())
        assertEquals("泓宇科技・年度提案", examples.getJSONObject(0).getString("title"))
        assertTrue(examples.getJSONObject(0).getBoolean("record"))
        assertEquals("晚間聚餐", examples.getJSONObject(1).getString("title"))
        assertFalse(examples.getJSONObject(1).optBoolean("record", false))
        assertTrue(raw.isNotBlank())
    }

    @Test
    fun `沒有例子就不附 examples 欄位，三種結果列舉都解析`() = runBlocking {
        listOf(
            "CALENDAR_EVENT_VERDICT_BUSINESS" to CalendarEventVerdict.CALENDAR_EVENT_VERDICT_BUSINESS,
            "CALENDAR_EVENT_VERDICT_NOT_BUSINESS" to CalendarEventVerdict.CALENDAR_EVENT_VERDICT_NOT_BUSINESS,
            "CALENDAR_EVENT_VERDICT_UNCERTAIN" to CalendarEventVerdict.CALENDAR_EVENT_VERDICT_UNCERTAIN,
        ).forEach { (wire, expected) ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"results":[{"occurrenceKey":"work|ev1|0","verdict":"$wire"}]}"""))
            assertEquals(expected, api.judgeCalendarEvents(request(examples = emptyList())).resultsList.single().verdict)
            val sent = server.takeRequest()
            val json = JSONObject(sent.body.readUtf8())
            assertFalse(json.has("examples"), "沒有例子時不附 examples：$json")
            assertEquals(setOf("events"), json.keys().asSequence().toSet())
        }
    }

    @Test
    fun `沒有登入憑證就不送行程，也不讓標題上路`() {
        val noAuth = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = { null },
            deviceId = { "device_test" },
        )
        val failure = runCatching { runBlocking { noAuth.judgeCalendarEvents(request()) } }.exceptionOrNull()
        assertTrue((failure as? ApiException)?.isUnauthorized == true)
        assertEquals(null, server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `判斷請求不跟隨任何轉址，三開頭一律當失敗且第二台伺服器收不到標題`() = runBlocking {
        val second = MockWebServer()
        second.start()
        try {
            listOf(301, 302, 303, 307, 308).forEach { code ->
                server.enqueue(MockResponse().setResponseCode(code).addHeader("Location", second.url("/steal").toString()))
                val failure = runCatching { api.judgeCalendarEvents(request()) }.exceptionOrNull()
                val apiFailure = failure as? ApiException
                assertTrue(apiFailure != null, "$code 要當失敗：$failure")
                assertEquals(code, apiFailure!!.status)
                val sent = server.takeRequest(2, TimeUnit.SECONDS)
                assertTrue(sent != null && sent.bodySize > 0, "$code 第一次請求有本文")
                assertFalse(apiFailure.isUnauthorized, "判斷請求不跟隨轉址")
                assertEquals(null, second.takeRequest(200, TimeUnit.MILLISECONDS), "$code 第二台伺服器不能收到請求")
            }
        } finally {
            second.shutdown()
        }
    }

    @Test
    fun `總期限涵蓋讀完整份回應，不只靠讀取逾時`() = runBlocking {
        val deadlineApi = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = { "session-token" },
            deviceId = { "device_test" },
            judgementDeadlineMs = 150,
        )
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"results":[]}""").setBodyDelay(2, TimeUnit.SECONDS),
        )
        val startedAt = System.nanoTime()
        val failure = runCatching { deadlineApi.judgeCalendarEvents(request()) }.exceptionOrNull()
        val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
        val apiFailure = failure as? ApiException
        assertTrue(apiFailure != null, "慢回應要在總期限到點失敗：$failure")
        assertTrue(apiFailure!!.isTimeout, "預期是逾時類別：${apiFailure.code}/${apiFailure.message}")
        assertTrue(elapsedMs < 1_500, "總期限應在 150ms 左右到點，不是等 body 2 秒：${elapsedMs}ms")
    }

    @Test
    fun `總期限是 20 秒，讀取逾時標成逾時而不是一般沒網路`() {
        assertEquals(20_000L, ApiClient.CALENDAR_EVENT_JUDGEMENT_DEADLINE_MS)
        val fastTimeout = ApiClient.defaultHttp().newBuilder()
            .readTimeout(100, TimeUnit.MILLISECONDS)
            .build()
        val shortApi = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = { "session-token" },
            deviceId = { "device_test" },
            http = fastTimeout,
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val failure = runCatching { runBlocking { shortApi.judgeCalendarEvents(request()) } }.exceptionOrNull()
        val apiFailure = failure as? ApiException
        assertTrue(apiFailure != null)
        assertTrue(apiFailure!!.isTimeout, "預期是逾時類別：${apiFailure.code}/${apiFailure.message}")
        assertTrue(apiFailure.retryable)
    }
}
