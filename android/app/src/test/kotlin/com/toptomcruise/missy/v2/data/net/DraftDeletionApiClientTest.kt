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

/** 票 #484：一般草稿刪除走獨立路由，舊雲端 404 視為不支援，不退回私人刪除路由。 */
class DraftDeletionApiClientTest {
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
    fun `一般草稿刪除只打獨立路由_舊私人刪除仍打舊路由`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))

        api.deleteDraft("rec_1", """{"mutation":{"clientMutationId":"privdel_1"}}""")
        val draftRequest = server.takeRequest()
        assertEquals("POST", draftRequest.method)
        assertEquals("/v1/recordings/rec_1/draft-deletion", draftRequest.path)
        assertEquals("""{"mutation":{"clientMutationId":"privdel_1"}}""", draftRequest.body.readUtf8())

        api.deletePrivateDraft("rec_1", """{"mutation":{"clientMutationId":"privdel_2"}}""")
        val privateRequest = server.takeRequest()
        assertEquals("POST", privateRequest.method)
        assertEquals("/v1/recordings/rec_1/private-deletion", privateRequest.path)
    }

    @Test
    fun `舊雲端沒有草稿刪除路由_404 轉成 unsupported_action 且不試舊路由`() {
        server.enqueue(MockResponse().setResponseCode(404).setBody("404 Not Found"))

        val error = assertThrows(ApiException::class.java) {
            runBlocking { api.deleteDraft("rec_1", "{}") }
        }

        assertEquals("unsupported_action", error.code)
        assertEquals("/v1/recordings/rec_1/draft-deletion", server.takeRequest().path)
        assertEquals(1, server.requestCount)
    }
}
