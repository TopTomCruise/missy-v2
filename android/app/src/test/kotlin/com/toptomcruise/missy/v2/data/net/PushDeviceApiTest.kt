package com.toptomcruise.missy.v2.data.net

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

/** 票 #487：推播權杖登記／註銷走契約端點，請求本文是 proto JSON。 */
class PushDeviceApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: ApiClient

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = ApiClient(
            baseUrl = server.url("/").toString(),
            tokens = { "session_token" },
            deviceId = { "device_test" },
        )
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `PUT 登記權杖帶 token 與登入，DELETE 註銷同一台裝置`() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"device":{"workspaceId":"ws_test","deviceId":"device_test"}}""",
            ),
        )
        server.enqueue(MockResponse().setResponseCode(204))

        val response = api.registerPushDevice("fcm_token_0123456789")
        assertEquals("ws_test", response.device.workspaceId)
        assertEquals("device_test", response.device.deviceId)
        val register = server.takeRequest()
        assertEquals("PUT", register.method)
        assertEquals("/v1/push/devices", register.path)
        assertEquals("Bearer session_token", register.getHeader("authorization"))
        val body = register.body.readUtf8()
        assertTrue(body.contains("\"token\":\"fcm_token_0123456789\""), "要送契約的 token 欄位：$body")
        assertTrue(!body.contains("workspace") && !body.contains("deviceId"), "租戶與裝置由登入推導，不由本文自稱：$body")

        api.unregisterPushDevice()
        val revoke = server.takeRequest()
        assertEquals("DELETE", revoke.method)
        assertEquals("/v1/push/devices", revoke.path)
        assertEquals("Bearer session_token", revoke.getHeader("authorization"))
    }

    @Test
    fun `憑證註銷不需要 session，帶能力憑證送 POST revoke`() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        api.revokePushDeviceByCredential("prv_ws_test.${"a".repeat(64)}")
        val revoke = server.takeRequest()
        assertEquals("POST", revoke.method)
        assertEquals("/v1/push/devices/revoke", revoke.path)
        assertEquals(null, revoke.getHeader("authorization"))
        val body = revoke.body.readUtf8()
        assertTrue(body.contains("\"revokeToken\":\"prv_ws_test.${"a".repeat(64)}\""), body)
    }
}
