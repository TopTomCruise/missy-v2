package com.toptomcruise.missy.v2.data.net

import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** 票 #307 第 3 點（#304）：已記住的詞真的寫進送往雲端的草稿請求本文。 */
class DraftRequestApiClientTest {
    @Test
    fun `建立草稿的請求本文帶 rememberedTerms`() = runBlocking {
        val server = MockWebServer().apply { start() }
        try {
            server.enqueue(MockResponse().setResponseCode(201).setBody("""{"draftId":"draft_1"}"""))
            ApiClient(
                baseUrl = server.url("/").toString().trimEnd('/'),
                tokens = { "session-token" },
                deviceId = { "device_test" },
            ).createDraft("rec_1", "", emptyList(), 0L, "Asia/Taipei", 1_000L, 1, emptyList(), listOf("晴禾選品"))
            val terms = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("rememberedTerms")
            assertEquals(listOf("晴禾選品"), (0 until terms.length()).map { terms.getString(it) })
        } finally {
            server.shutdown()
        }
    }
}
