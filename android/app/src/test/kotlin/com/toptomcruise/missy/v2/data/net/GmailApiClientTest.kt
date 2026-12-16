package com.toptomcruise.missy.v2.data.net

import com.toptomcruise.missy.v2.GmailConnectionState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.auth.AuthRepository
import com.toptomcruise.missy.v2.data.auth.SessionAccess
import com.toptomcruise.missy.v2.data.auth.SessionPair
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

/**
 * 票 #60 的手機對雲端邊界：GET/POST/DELETE /v1/gmail/connection 的方法、路徑、proto JSON 本文與 401 過期回報。
 * 佐證授權碼只在 POST 本文裡出現一次，不在其他請求或 URL。
 */
class GmailApiClientTest {
    private lateinit var server: MockWebServer
    private lateinit var store: MemorySession
    private lateinit var auth: AuthRepository
    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = MemorySession(SessionPair("token_a", "ws_a"))
        auth = AuthRepository(
            api = FakeCloudApi(),
            session = store,
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        api = ApiClient(
            baseUrl = server.url("/").toString(),
            tokens = { store.session()?.token },
            deviceId = { "device_test" },
            sessions = auth.watch,
        )
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `GET 狀態回應解析成契約 GmailConnection`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"state":"GMAIL_CONNECTION_STATE_CONNECTED","googleAccountEmail":"tom@qinghe.example",""" +
                    """"scopes":["https://www.googleapis.com/auth/gmail.readonly"],"connectedAt":"2026-12-17T01:00:00Z"}""",
            ),
        )
        val result = api.gmailConnection()
        assertEquals(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, result.state)
        assertEquals("tom@qinghe.example", result.googleAccountEmail)
        assertEquals(listOf("https://www.googleapis.com/auth/gmail.readonly"), result.scopesList)
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/v1/gmail/connection", request.path)
        assertEquals("Bearer token_a", request.getHeader("authorization"))
    }

    @Test
    fun `POST 連接本文送 clientMutationId 與 serverAuthCode，回應以雲端狀態為準`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"state":"GMAIL_CONNECTION_STATE_CONNECTED","googleAccountEmail":"tom@qinghe.example"}""",
            ),
        )
        val result = api.connectGmail("cm_gmail_1", "4/server-auth-code")
        assertEquals(GmailConnectionState.GMAIL_CONNECTION_STATE_CONNECTED, result.state)
        assertEquals("tom@qinghe.example", result.googleAccountEmail)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/gmail/connection", request.path)
        assertTrue(request.getHeader("content-type").orEmpty().startsWith("application/json"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("cm_gmail_1", body.getString("clientMutationId"))
        assertEquals("4/server-auth-code", body.getString("serverAuthCode"))
        assertFalse(request.path.orEmpty().contains("server-auth-code"), "授權碼不放在網址")
    }

    @Test
    fun `DELETE 中斷只打雲端端點，回應解析未連接`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody("""{"state":"GMAIL_CONNECTION_STATE_NOT_CONNECTED"}"""),
        )
        val result = api.disconnectGmail()
        assertEquals(GmailConnectionState.GMAIL_CONNECTION_STATE_NOT_CONNECTED, result.state)
        assertEquals("", result.googleAccountEmail)
        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/v1/gmail/connection", request.path)
        assertEquals("Bearer token_a", request.getHeader("authorization"))
    }

    @Test
    fun `Gmail 端點回 401 會讓既有登入記成過期`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(401).setBody("""{"error":{"code":"unauthorized","message":"登入已失效"}}"""),
        )
        val failure = runCatching { api.connectGmail("cm_gmail_1", "4/server-auth-code") }.exceptionOrNull()
        assertTrue((failure as? ApiException)?.isUnauthorized == true)
        assertTrue(store.expired())
        assertTrue(auth.state.value.expired)
        assertTrue(auth.state.value.signedIn)
        assertEquals(SessionPair("token_a", "ws_a"), store.saved)
        assertEquals("token_a", server.takeRequest(5, TimeUnit.SECONDS)?.getHeader("authorization")?.removePrefix("Bearer "), "401 不寫入新登入")
    }

    private class MemorySession(var saved: SessionPair? = null) : SessionAccess {
        private var marked = false
        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
            marked = false
        }

        override fun clear() {
            saved = null
            marked = false
        }

        override fun markExpired() {
            marked = true
        }

        override fun expired(): Boolean = marked
    }
}
