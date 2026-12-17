package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.testVault
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * 票 #164：信稿 AI 改寫同一按只算一次。
 *
 * 雲端說「這個動作還在處理」時，手機不能換一個 id 重送（那會請模型改第二次），
 * 要用**同一個** client_mutation_id 再問；雲端回到同一則建議，本機也只存那一則。
 */
class RewriteProcessingTest {
    private val clock = FixedClock(Instant.parse("2026-12-17T09:00:00Z").toEpochMilli())
    private val vault = testVault(clock)
    private val cloud = ProcessingThenDone()
    private val editor = DraftEditor(vault, cloud, clock, {})

    @Test
    fun `改寫遇到還在處理：用同一個 client_mutation_id 再問一次，只存下那一則建議`() = runBlocking {
        val suggestion = editor.rewrite("letter_1", LetterField.LETTER_FIELD_SUBJECT, 0, "shorter")

        assertEquals("sugg_rewrite", suggestion?.suggestionId)
        assertEquals(2, cloud.sentIds.size, "第一次被回處理中，第二次才拿到建議")
        assertEquals(cloud.sentIds.first(), cloud.sentIds.last(), "重試要用同一個 client_mutation_id")
        assertTrue(cloud.sentIds.first().isNotBlank(), "同一次按下要帶得到 id 才擋得住重複計算")
        assertEquals("sugg_rewrite", vault.suggestion("sugg_rewrite")?.suggestionId, "本機只存那一則")
    }

    /** 第一次回「還在處理」，第二次才真的給建議；記下每次帶出去的 id。 */
    private class ProcessingThenDone : CloudApi by FakeCloudApi() {
        val sentIds = mutableListOf<String>()

        override suspend fun rewrite(
            letterId: String,
            field: String,
            paragraphIndex: Int,
            ask: com.toptomcruise.missy.v2.RewriteAsk,
            askName: String,
            clientMutationId: String,
        ): Suggestion {
            sentIds += clientMutationId
            if (sentIds.size == 1) {
                throw ApiException(ApiException.CODE_IN_PROGRESS, 409, "這個動作還在處理", null, 1)
            }
            return Suggestion.newBuilder().apply {
                workspaceId = "ws_test"
                suggestionId = "sugg_rewrite"
                this.letterId = letterId
                baseRevision = 1
                proposedText = "短一點的主旨"
            }.build()
        }
    }
}
