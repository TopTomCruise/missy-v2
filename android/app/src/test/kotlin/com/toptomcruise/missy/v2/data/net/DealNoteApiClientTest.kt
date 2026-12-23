package com.toptomcruise.missy.v2.data.net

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

/** 票 #396：紀錄與品牌備註四個端點的路徑；舊雲端沒有端點時照實說。 */
class DealNoteApiClientTest {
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
    fun `四個寫入各打自己的端點`() = runBlocking {
        repeat(4) { server.enqueue(MockResponse().setResponseCode(200).setBody("{}")) }

        api.createDealNote("deal_a", "{}")
        api.editDealNote("note_a", "{}")
        api.deleteDealNote("note_a", "{}")
        api.setBrandNote("brand_a", "{}")

        assertEquals(
            listOf(
                "POST /v1/deals/deal_a/notes",
                "POST /v1/notes/note_a/edits",
                "POST /v1/notes/note_a/delete",
                "POST /v1/brands/brand_a/note",
            ),
            List(4) { server.takeRequest().let { "${it.method} ${it.path}" } },
        )
    }

    @Test
    fun `舊雲端沒有端點_說這個版本的雲端還不能`() {
        repeat(2) { server.enqueue(MockResponse().setResponseCode(404).setBody("404 Not Found")) }

        val note = assertThrows(ApiException::class.java) { runBlocking { api.createDealNote("deal_a", "{}") } }
        val brand = assertThrows(ApiException::class.java) { runBlocking { api.setBrandNote("brand_a", "{}") } }

        assertEquals(listOf("unsupported_action", "unsupported_action"), listOf(note.code, brand.code))
        assertEquals("這個版本的雲端還不能記往來", note.message)
        assertEquals("這個版本的雲端還不能寫備註", brand.message)
    }
}
