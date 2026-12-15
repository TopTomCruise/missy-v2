package com.toptomcruise.missy.v2.data.auth

import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.GoogleSession
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** 真的 ApiClient 對契約端點的 HTTP 進出：POST /v1/session/logout-all、204 與 401 算登出、5xx／斷網失敗。 */
class LogoutAllApiTest {
    private lateinit var server: MockWebServer
    private lateinit var store: Store
    private lateinit var auth: AuthRepository

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = Store(SessionPair("token_a", "ws_a"))
        val api = ApiClient(server.url("/").toString(), { store.session()?.token }, { "device_test" })
        val login = FakeCloudApi().apply { googleSessionResult = GoogleSession("token_b", "ws_b") }
        auth = AuthRepository(login, store, { _, _ -> "id-token" }, "client-id", logoutAllRemote = { api.logoutAll() })
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `POST logout-all 帶登入送出，204 就清掉本機登入`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))

        assertEquals(LogoutAllResult.SignedOut, auth.logoutAll())
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/v1/session/logout-all", request.path)
        assertEquals("Bearer token_a", request.getHeader("authorization"))
        assertNull(store.saved)
        assertFalse(auth.state.value.signedIn)
    }

    @Test
    fun `401 也算登出，5xx 與斷網保留本機登入`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"code":"unauthorized","message":"登入過期"}}"""))
        assertEquals(LogoutAllResult.SignedOut, auth.logoutAll())
        assertNull(store.saved)

        assertNull(auth.signInWithGoogle { "id-token" })
        assertTrue(auth.state.value.signedIn)
        server.enqueue(MockResponse().setResponseCode(500).setBody("""{"error":{"code":"internal","message":"失敗"}}"""))
        assertEquals(LogoutAllResult.Failed, auth.logoutAll())
        assertEquals(SessionPair("token_b", "ws_b"), store.saved)
        assertTrue(auth.state.value.signedIn)

        server.shutdown()
        assertEquals(LogoutAllResult.Failed, auth.logoutAll())
        assertEquals(SessionPair("token_b", "ws_b"), store.saved)
        assertTrue(auth.state.value.signedIn)
    }

    private class Store(var saved: SessionPair?) : SessionAccess {
        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
        }
        override fun clear() {
            saved = null
        }
    }
}
