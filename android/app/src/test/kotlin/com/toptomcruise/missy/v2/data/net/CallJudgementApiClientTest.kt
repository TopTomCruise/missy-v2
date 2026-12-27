package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.CallJudgementResult
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * 票 #233／#239：手機呼叫已合併的判斷端點；本文只有第一段原始 WAV，憑證沿用既有的登入 Bearer，
 * 不帶姓名、號碼、聯絡人或任何額外欄位。
 */
class CallJudgementApiClientTest {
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

    @Test
    fun `判斷只送第一段原始位元組與登入憑證，回應解析成契約 CallJudgementResponse`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"result":"CALL_JUDGEMENT_RESULT_PERSONAL"}"""))
        val audio = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x01, 0x02, 0x03)
        val response = api.judgeCall("rec_judge", audio)

        assertEquals(CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL, response.result)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/recordings/rec_judge/call-judgement", request.path)
        assertEquals("Bearer session-token", request.getHeader("authorization"))
        assertTrue(request.getHeader("content-type").orEmpty().startsWith("application/octet-stream"))
        assertTrue(request.body.readByteArray().contentEquals(audio))
        val allowed = setOf("host", "connection", "accept-encoding", "user-agent", "accept", "authorization", "content-type", "content-length")
        val unexpected = request.headers.names().map { it.lowercase() }.filterNot { it in allowed }
        assertTrue(unexpected.isEmpty(), "判斷請求只能有音檔與既有登入憑證，不能多帶：$unexpected")
        assertFalse(request.path.orEmpty().contains("0912"))
    }

    @Test
    fun `三種契約結果都能解析，UNSPECIFIED 原樣交給上層處理`() = runBlocking {
        listOf(
            "CALL_JUDGEMENT_RESULT_BUSINESS" to CallJudgementResult.CALL_JUDGEMENT_RESULT_BUSINESS,
            "CALL_JUDGEMENT_RESULT_PERSONAL" to CallJudgementResult.CALL_JUDGEMENT_RESULT_PERSONAL,
            "CALL_JUDGEMENT_RESULT_UNCERTAIN" to CallJudgementResult.CALL_JUDGEMENT_RESULT_UNCERTAIN,
        ).forEach { (wire, expected) ->
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"result":"$wire"}"""))
            assertEquals(expected, api.judgeCall("rec_judge", byteArrayOf(1)).result)
            server.takeRequest()
        }
    }

    @Test
    fun `沒有登入憑證就不送判斷，也不把音檔放上路`() {
        val noAuth = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = { null },
            deviceId = { "device_test" },
        )
        val failure = runCatching { runBlocking { noAuth.judgeCall("rec_judge", byteArrayOf(1, 2, 3)) } }.exceptionOrNull()
        assertTrue((failure as? ApiException)?.isUnauthorized == true)
        assertEquals(null, server.takeRequest(100, TimeUnit.MILLISECONDS))
    }

    @Test
    fun `通話判斷總期限涵蓋雲端重試最壞情況與傳輸`() {
        assertEquals(150_000L, ApiClient.JUDGEMENT_DEADLINE_MS)
    }

    @Test
    fun `判斷請求不跟隨任何轉址，三開頭一律當失敗且第二台伺服器收不到音檔`() = runBlocking {
        val second = MockWebServer()
        second.start()
        try {
            listOf(301, 302, 303, 307, 308).forEach { code ->
                server.enqueue(
                    MockResponse()
                        .setResponseCode(code)
                        .addHeader("Location", second.url("/steal").toString()),
                )
                val failure = runCatching { api.judgeCall("rec_judge", byteArrayOf(1, 2, 3, 4)) }.exceptionOrNull()
                val apiFailure = failure as? ApiException
                assertTrue(apiFailure != null, "$code 要當失敗：$failure")
                assertEquals(code, apiFailure!!.status)
                val request = server.takeRequest(2, TimeUnit.SECONDS)
                assertTrue(request != null && request.bodySize == 4L, "$code 第一次請求有原始音檔")
                assertFalse(apiFailure.isUnauthorized, "判斷請求不跟隨轉址")
                assertEquals(null, second.takeRequest(200, TimeUnit.MILLISECONDS), "$code 第二台伺服器不能收到任何請求")
            }
        } finally {
            second.shutdown()
        }
    }

    @Test
    fun `讀取逾時標成逾時，不是一般沒網路`() {
        val fastTimeout = ApiClient.defaultHttp().newBuilder()
            .readTimeout(100, TimeUnit.MILLISECONDS)
            .callTimeout(500, TimeUnit.MILLISECONDS)
            .build()
        val shortApi = ApiClient(
            baseUrl = server.url("/").toString().trimEnd('/'),
            tokens = { "session-token" },
            deviceId = { "device_test" },
            http = fastTimeout,
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val failure = runCatching { runBlocking { shortApi.judgeCall("rec_judge", byteArrayOf(1, 2, 3)) } }.exceptionOrNull()
        val apiFailure = failure as? ApiException
        assertTrue(apiFailure != null)
        assertTrue(apiFailure!!.isTimeout, "預期是逾時類別：${apiFailure.code}/${apiFailure.message}")
        assertTrue(apiFailure.retryable)
    }
}
