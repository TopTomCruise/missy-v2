package com.toptomcruise.missy.v2.data.auth

import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.GoogleSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 真的 ApiClient + SessionWatch 對契約端點的 HTTP 進出：204/401 算登出、換發競態、換新登入與 5xx／斷網失敗。 */
class LogoutAllApiTest {
    private lateinit var server: MockWebServer
    private lateinit var store: Store
    private lateinit var login: FakeCloudApi
    private lateinit var auth: AuthRepository
    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = Store(SessionPair("token_a", "ws_a"))
        login = FakeCloudApi().apply { googleSessionResult = GoogleSession("token_b", "ws_b") }
        lateinit var client: ApiClient
        auth = AuthRepository(login, store, { _, _ -> "id-token" }, "client-id", logoutAllRemote = { client.logoutAll() })
        client = ApiClient(
            baseUrl = server.url("/").toString(),
            tokens = { store.session()?.token },
            deviceId = { "device_test" },
            sessions = auth.watch,
        )
        api = client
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
        assertFalse(store.expired())
        assertFalse(auth.state.value.expired)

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

    @Test
    fun `併發同世代換發在 204 前回來，仍清掉已被撤銷的本機登入`() = runBlocking {
        val logoutArrived = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/v1/session/logout-all" -> {
                    logoutArrived.countDown()
                    allowFinish.await(10, TimeUnit.SECONDS)
                    MockResponse().setResponseCode(204)
                }
                "/v1/recordings/rec_1/transcription" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader(SESSION_HEADER, "token_gen0_renewed")
                    .setBody("{}")
                else -> MockResponse().setResponseCode(404)
            }
        }

        val logoutJob = async(Dispatchers.IO) { auth.logoutAll() }
        assertTrue(logoutArrived.await(10, TimeUnit.SECONDS), "logout-all 應已送達")
        api.transcription("rec_1")
        assertEquals(SessionPair("token_gen0_renewed", "ws_a"), store.saved)
        allowFinish.countDown()

        assertEquals(LogoutAllResult.SignedOut, logoutJob.await())
        assertNull(store.saved, "換發出來的同世代 token 也已被雲端撤銷，必須一起清掉")
        assertFalse(auth.state.value.signedIn)
    }

    @Test
    fun `logout-all 途中真的換了新登入，晚到 204 不清新登入也不算已登出`() = runBlocking {
        val logoutArrived = CountDownLatch(1)
        val allowFinish = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.path == "/v1/session/logout-all") {
                    logoutArrived.countDown()
                    allowFinish.await(10, TimeUnit.SECONDS)
                    return MockResponse().setResponseCode(204)
                }
                return MockResponse().setResponseCode(404)
            }
        }

        val logoutJob = async(Dispatchers.IO) { auth.logoutAll() }
        assertTrue(logoutArrived.await(10, TimeUnit.SECONDS), "logout-all 應已送達")
        login.googleSessionResult = GoogleSession("token_gen1_new", "ws_a")
        assertNull(auth.signInWithGoogle { "id-token" })
        assertEquals(SessionPair("token_gen1_new", "ws_a"), store.saved)
        allowFinish.countDown()

        assertEquals(LogoutAllResult.Superseded, logoutJob.await())
        assertEquals(SessionPair("token_gen1_new", "ws_a"), store.saved)
        assertTrue(auth.state.value.signedIn)
    }

    private class Store(var saved: SessionPair?) : SessionAccess {
        private var markedExpired = false
        override fun session(): SessionPair? = saved
        override fun deviceId(): String = "device_test"
        override fun save(session: SessionPair) {
            saved = session
            markedExpired = false
        }
        override fun clear() {
            saved = null
            markedExpired = false
        }
        override fun markExpired() {
            markedExpired = true
        }
        override fun expired(): Boolean = markedExpired
    }
}
