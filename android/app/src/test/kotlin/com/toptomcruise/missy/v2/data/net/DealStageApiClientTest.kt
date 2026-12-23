package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.DealStage
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** 票 #395：改階段端點的方法與路徑；舊雲端沒有這個端點時照實說「這個版本還不能」。 */
class DealStageApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        val store = object : SessionAccess {
            override fun session(): SessionPair = SessionPair("token_a", "ws_a")
            override fun deviceId(): String = "device_test"
            override fun save(session: SessionPair) = Unit
            override fun clear() = Unit
        }
        val auth = AuthRepository(api = FakeCloudApi(), session = store, googleToken = { _, _ -> "id-token" }, clientId = "client-id")
        api = ApiClient(
            baseUrl = server.url("/").toString(),
            tokens = { store.session().token },
            deviceId = { "device_test" },
            sessions = auth.watch,
        )
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `POST 到商機的 stage 端點_回應照契約讀`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"deal":{"dealId":"deal_a","stage":"DEAL_STAGE_WON"}}"""))

        val result = api.changeDealStage("deal_a", "{}")

        assertEquals(DealStage.DEAL_STAGE_WON, result.deal.stage)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/deals/deal_a/stage", request.path)
    }

    @Test
    fun `舊雲端沒有這個端點_回這個版本的雲端還不能改階段`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("404 Not Found"))

        val error = assertThrows(ApiException::class.java) { runBlocking { api.changeDealStage("deal_a", "{}") } }

        assertEquals("unsupported_action", error.code)
        assertEquals("這個版本的雲端還不能改階段", error.message)
    }

    @Test
    fun `雲端說找不到商機_不說成版本太舊`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"找不到這個商機"}}"""))

        val error = assertThrows(ApiException::class.java) { runBlocking { api.changeDealStage("deal_a", "{}") } }

        assertEquals("not_found", error.code)
    }
}
