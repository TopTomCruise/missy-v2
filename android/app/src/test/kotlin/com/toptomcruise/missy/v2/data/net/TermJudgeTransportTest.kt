package com.toptomcruise.missy.v2.data.net

import com.google.protobuf.ByteString
import com.toptomcruise.missy.v2.ChatFile
import com.toptomcruise.missy.v2.ChatFilePage
import com.toptomcruise.missy.v2.ChatTurnRequest
import com.toptomcruise.missy.v2.JudgeTermsRequest
import com.toptomcruise.missy.v2.TermEditKind
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test

class TermJudgeTransportTest {
    private fun judge(server: MockWebServer) {
        val api = ApiClient(server.url("/").toString(), { "fake" }, { "dev_test" })
        val edit = JudgeTermsRequest.newBuilder().setKind(TermEditKind.TERM_EDIT_KIND_BRAND_NAME)
            .setBefore("山霧").setAfter("杉霧").setTranscript("虛構逐字稿").build()
        runBlocking { runCatching { api.judgeTerms(edit) } }
        assertEquals("/v1/terms/judge", server.takeRequest().path)
    }

    @Test fun 判斷轉址不送出逐字稿() {
        MockWebServer().use { first ->
            MockWebServer().use { other ->
                other.enqueue(MockResponse().setBody("{}"))
                first.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/elsewhere")))
                judge(first)
                val leaked = if (other.requestCount == 0) false else "虛構逐字稿" in other.takeRequest().body.readUtf8()
                assertEquals("另一個來源收到逐字稿", false, leaked)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun 對話帶圖片遇轉址不送到另一站() {
        MockWebServer().use { first ->
            MockWebServer().use { other ->
                other.enqueue(MockResponse().setBody("{}"))
                first.enqueue(MockResponse().setResponseCode(307).setHeader("Location", other.url("/elsewhere")))
                val api = ApiClient(first.url("/").toString(), { "fake" }, { "dev_test" })
                val page = ChatFilePage.newBuilder().setJpeg(ByteString.copyFromUtf8("synthetic-page")).setCheckCode("485216")
                val request = ChatTurnRequest.newBuilder().setFile(ChatFile.newBuilder().setName("虛構報價.jpg").addPages(page)).build()
                runBlocking { runCatching { api.chatTurn(request) } }
                assertEquals("/v1/chat/turns", first.takeRequest().path)
                assertEquals("另一個來源收到整份圖片", 0, other.requestCount)
            }
        }
    }

    @Test fun 判斷失敗只送一次() {
        MockWebServer().use { first ->
            first.enqueue(MockResponse().setResponseCode(503).setHeader("Retry-After", "0"))
            first.enqueue(MockResponse().setBody("{}"))
            judge(first)
            assertEquals(1, first.requestCount)
        }
    }
}
