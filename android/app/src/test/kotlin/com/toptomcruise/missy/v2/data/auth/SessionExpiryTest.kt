package com.toptomcruise.missy.v2.data.auth

import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 登入過期與自動延長，只看兩個邊界：真的 [ApiClient] 的 HTTP 進出（MockWebServer），
 * 以及 [AuthRepository] 對外的 [AuthState] 與它存下來的登入。
 *
 * 雲端（PR #41）在同一個帳號、重新算 30 天時回 `x-missy-session`；帶登入的請求回 401
 * 代表這一個登入過期。兩件事都只有「目前存的還是這次帶出去的那一個」才算數。
 */
class SessionExpiryTest {
    private lateinit var server: MockWebServer
    private lateinit var store: MemorySession
    private lateinit var loginApi: FakeCloudApi
    private lateinit var auth: AuthRepository
    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = MemorySession(SessionPair(token = "token_a", workspaceId = "ws_a"))
        loginApi = FakeCloudApi().apply { googleSessionResult = GoogleSession("token_renewed", "ws_a") }
        auth = AuthRepository(
            api = loginApi,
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
    fun `回應帶新登入就存起來，取代目前這一個`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setHeader("x-missy-session", "token_renewed").setBody("{}"),
        )

        api.transcription("rec_1")

        assertEquals("Bearer token_a", server.takeRequest().getHeader("authorization"), "請求帶的是舊的那一個")
        assertEquals(SessionPair(token = "token_renewed", workspaceId = "ws_a"), store.saved)
        assertEquals("ws_a", auth.state.value.workspaceId, "同一個帳號，只是換了登入")
        assertTrue(auth.state.value.signedIn)
        assertFalse(auth.state.value.expired)
    }

    @Test
    fun `非 2xx 的回應帶新登入也不存`() = runBlocking {
        // 只有成功的回應才算換新；錯的是這次請求時，手上這個登入先留著。
        for (code in listOf(409, 500, 502)) {
            server.enqueue(
                MockResponse().setResponseCode(code).setHeader("x-missy-session", "token_renewed").setBody(errorBody("conflict")),
            )

            val failure = runCatching { api.transcription("rec_$code") }.exceptionOrNull()

            assertEquals(code, (failure as? ApiException)?.status)
            assertEquals(SessionPair(token = "token_a", workspaceId = "ws_a"), store.saved)
            assertFalse(auth.state.value.expired)
        }
    }

    @Test
    fun `401 回應夾帶 x-missy-session 也不換登入，照樣記成過期`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(401).setHeader("x-missy-session", "token_injected").setBody(errorBody("unauthorized")),
        )

        runCatching { api.transcription("rec_1") }

        assertTrue(store.expired(), "401 還是要記成過期")
        assertTrue(auth.state.value.expired)
        assertEquals(SessionPair(token = "token_a", workspaceId = "ws_a"), store.saved, "401 不得寫入新登入")
    }

    @Test
    fun `非 ASCII 的 x-missy-session 不存，也不弄壞下一個請求`() = runBlocking {
        // 真的回應標頭可能夾帶非 ASCII 位元組（代理、異常閘道）：OkHttp 讀得進來，
        // 但寫進下一次的 authorization 會直接丟 IllegalArgumentException，不能讓它進手機。
        server.enqueue(MockResponse().setResponseCode(200).addHeaderLenient("x-missy-session", "token_badé").setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        api.transcription("rec_1")
        // 存了怪字的話，這一行就會丟 IllegalArgumentException。
        api.transcription("rec_2")

        assertEquals(SessionPair(token = "token_a", workspaceId = "ws_a"), store.saved)
        server.takeRequest()
        assertEquals("Bearer token_a", server.takeRequest().getHeader("authorization"), "下一個請求照常用原本的登入")
    }

    @Test
    fun `帶登入的請求回 401 就記成過期，但不算登出`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody(errorBody("unauthorized")))

        val failure = runCatching { api.transcription("rec_1") }.exceptionOrNull()

        assertTrue((failure as? ApiException)?.isUnauthorized == true, "401 要照舊丟出來給呼叫端")
        assertTrue(store.expired(), "記號存下來")
        assertTrue(auth.state.value.expired)
        assertTrue(auth.state.value.signedIn, "過期不是登出")
        assertEquals("ws_a", auth.state.value.workspaceId, "帳號還是同一個")
    }

    @Test
    fun `舊登入的請求還在路上，新登入已經存了，401 回來不算過期`() = runBlocking {
        val gate = CountDownLatch(1)
        server.dispatcher = gated(gate) { MockResponse().setResponseCode(401).setBody(errorBody("unauthorized")) }

        val inFlight = async(Dispatchers.IO) { runCatching { api.transcription("rec_1") } }
        // 請求真的已經在路上了，才換登入。
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS))
        store.save(SessionPair(token = "token_renewed", workspaceId = "ws_a"))
        gate.countDown()
        inFlight.await()

        assertFalse(store.expired(), "舊登入的 401 不關新登入的事")
        assertFalse(auth.state.value.expired)
        assertEquals(SessionPair(token = "token_renewed", workspaceId = "ws_a"), store.saved)
    }

    @Test
    fun `舊登入的回應晚到，帶著新的登入也不蓋掉已經存的那一個`() = runBlocking {
        val gate = CountDownLatch(1)
        server.dispatcher = gated(gate) {
            MockResponse().setResponseCode(200).setHeader("x-missy-session", "token_late").setBody("{}")
        }

        val inFlight = async(Dispatchers.IO) { runCatching { api.transcription("rec_1") } }
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS))
        store.save(SessionPair(token = "token_renewed", workspaceId = "ws_a"))
        gate.countDown()
        inFlight.await()

        assertEquals(SessionPair(token = "token_renewed", workspaceId = "ws_a"), store.saved)
    }

    @Test
    fun `延長的回應在登出之後才到就不存`() = runBlocking {
        val gate = CountDownLatch(1)
        server.dispatcher = gated(gate) {
            MockResponse().setResponseCode(200).setHeader("x-missy-session", "token_late").setBody("{}")
        }

        val inFlight = async(Dispatchers.IO) { runCatching { api.transcription("rec_1") } }
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS))
        auth.signOut()
        gate.countDown()
        inFlight.await()

        assertNull(store.saved, "登出後不該被晚到的延長叫回登入")
        assertFalse(auth.state.value.signedIn)
    }

    @Test
    fun `延長的回應在換帳號之後才到就不存`() = runBlocking {
        val gate = CountDownLatch(1)
        server.dispatcher = gated(gate) {
            MockResponse().setResponseCode(200).setHeader("x-missy-session", "token_late").setBody("{}")
        }

        val inFlight = async(Dispatchers.IO) { runCatching { api.transcription("rec_1") } }
        assertNotNull(server.takeRequest(10, TimeUnit.SECONDS))
        store.save(SessionPair(token = "token_b", workspaceId = "ws_b"))
        gate.countDown()
        inFlight.await()

        assertEquals(SessionPair(token = "token_b", workspaceId = "ws_b"), store.saved)
    }

    @Test
    fun `登入用的路由回 401 跟過期無關`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody(errorBody("unauthorized")))

        val failure = runCatching { api.googleSession("google-id-token") }.exceptionOrNull()

        assertTrue((failure as? ApiException)?.isUnauthorized == true)
        assertFalse(store.expired(), "登入失敗不是過期")
        assertFalse(auth.state.value.expired)
    }

    @Test
    fun `登入失敗的 401 不會把記號記上`() = runBlocking {
        val expiredLogin = object : CloudApi by FakeCloudApi() {
            override suspend fun googleSession(idToken: String): GoogleSession =
                throw ApiException(ApiException.CODE_UNAUTHORIZED, 401, "登入失敗")
        }
        val repository = AuthRepository(
            api = expiredLogin,
            session = store,
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )

        assertEquals(SignInFailure.Other, repository.signInWithGoogle { "id-token" })
        assertFalse(repository.state.value.expired)
        assertTrue(repository.state.value.signedIn)
    }

    @Test
    fun `沒有網路不會記成過期`() = runBlocking {
        server.shutdown()

        val failure = runCatching { api.transcription("rec_1") }.exceptionOrNull()

        assertEquals(ApiException.CODE_NETWORK, (failure as? ApiException)?.code)
        assertFalse(store.expired())
        assertFalse(auth.state.value.expired)
    }

    @Test
    fun `空的或超長的 x-missy-session 不存也不當掉`() = runBlocking {
        for (header in listOf("", "   ", "x".repeat(5000))) {
            server.enqueue(MockResponse().setResponseCode(200).setHeader("x-missy-session", header).setBody("{}"))

            api.transcription("rec_1")

            assertEquals(SessionPair(token = "token_a", workspaceId = "ws_a"), store.saved, "怪字不該蓋掉現在這一個：$header")
        }
    }

    @Test
    fun `好幾件背景工作同時 401 只留一個記號，不會互相蓋掉`() = runBlocking {
        store.save(SessionPair(token = "token_a", workspaceId = "ws_a"))
        // 另一個帳號的連線也在同時被回 401：它的 401 不該蓋掉目前帳號的記號，也不該把記號記到別人身上。
        val otherStore = MemorySession(SessionPair(token = "token_b", workspaceId = "ws_b"))
        val otherAuth = AuthRepository(
            api = FakeCloudApi(),
            session = otherStore,
            googleToken = { _, _ -> "id-token" },
            clientId = "client-id",
        )
        val otherApi = ApiClient(
            baseUrl = server.url("/").toString(),
            tokens = { otherStore.session()?.token },
            deviceId = { "device_test" },
            sessions = otherAuth.watch,
        )
        repeat(2) { server.enqueue(MockResponse().setResponseCode(401).setBody(errorBody("unauthorized"))) }
        repeat(2) { server.enqueue(MockResponse().setResponseCode(401).setBody(errorBody("unauthorized"))) }

        runCatching { api.transcription("rec_1") }
        runCatching { otherApi.transcription("rec_2") }
        runCatching { api.transcription("rec_3") }

        assertTrue(store.expired())
        assertTrue(otherStore.expired())
        assertTrue(auth.state.value.expired)
        assertTrue(otherAuth.state.value.expired)
        assertEquals(SessionPair(token = "token_a", workspaceId = "ws_a"), store.saved, "記號不會把登入弄丟")
        assertEquals(SessionPair(token = "token_b", workspaceId = "ws_b"), otherStore.saved)
    }

    @Test
    fun `同一個帳號重新登入就清掉過期記號`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401).setBody(errorBody("unauthorized")))
        runCatching { api.transcription("rec_1") }
        assertTrue(auth.state.value.expired)

        val failure = auth.signInWithGoogle { "id-token" }

        assertNull(failure)
        assertFalse(auth.state.value.expired)
        assertTrue(auth.state.value.signedIn)
        assertEquals("ws_a", auth.state.value.workspaceId)
        assertEquals(SessionPair(token = "token_renewed", workspaceId = "ws_a"), store.saved)
    }

    @Test
    fun `帶換行或控制字元的新登入不算`() {
        // 真的 HTTP 標頭到不了這裡（OkHttp 會先擋），但契約上的怪字不能蓋掉現在這一個。
        assertNull(renewedToken("token_one\ntoken_two"))
        // 標頭前後的空白本來就會被去掉：去掉之後還是同一個 token，不算怪字。
        assertEquals("token_one", renewedToken("token_one\n"))
        assertNull(renewedToken("token\u0000one"))
        assertNull(renewedToken("token one"))
        assertNull(renewedToken(null))
        assertEquals("token_ok", renewedToken(" token_ok "))
    }

    private fun gated(gate: CountDownLatch, response: () -> MockResponse) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            gate.await(10, TimeUnit.SECONDS)
            return response()
        }
    }

    private fun errorBody(code: String): String = """{"error":{"code":"$code","message":"登入過期"}}"""

    /** 手機上的一組登入；記號跟登入一起換，跟 [SessionStore] 一樣。 */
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
