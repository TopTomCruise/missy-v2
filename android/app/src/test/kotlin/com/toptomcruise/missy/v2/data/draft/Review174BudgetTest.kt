package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.Suggestion
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.testVault
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

/**
 * PR #174 退修（一併修 1）：等待時間以「實際等掉的」為準，不是看牆上的時鐘。
 *
 * 雲端本來回 `retryAfterMs` ＝ 記號到期剩餘時間（實測近 5 分鐘）。第一筆往往幾秒就做完，
 * 手機卻被告知等 5 分鐘；改寫的等待預算只有 30 秒，使用者按一下可能要坐在那裡等。
 *
 * 這一條用虛擬時鐘（`runTest`）驗真正的等待總量：不管雲端怎麼回，
 * 兩次送出之間等掉的時間加起來都不能超過預算，超過就停下來當失敗（畫面說「改寫沒有成功，原文沒有動」）。
 */
class Review174BudgetTest {
    // 時鐘不會動（停在這一刻）：預算只能靠「真的等掉的時間」算，不能靠牆上的時間。
    private val clock = FixedClock(Instant.parse("2026-12-17T09:00:00Z").toEpochMilli())
    private val vault = testVault(clock)

    @Test
    fun `雲端回近五分鐘的等待時間也不會超過改寫等待預算`() = runTest {
        val cloud = AlwaysProcessing(retryAfterMs = 299_964L)
        val editor = DraftEditor(vault, cloud, clock, {})

        var caught: ApiException? = null
        try {
            editor.rewrite("letter_1", LetterField.LETTER_FIELD_SUBJECT, 0, "shorter")
        } catch (error: ApiException) {
            caught = error
        }

        assertNotNull(caught, "等不到結果要當失敗，不能無限等下去")
        assertTrue(caught!!.isProcessing, "停下來的原因是「還在處理」，不是被拒絕")
        assertTrue(
            testScheduler.currentTime <= REWRITE_PROCESSING_MAX_WAIT_MS,
            "等掉了 ${testScheduler.currentTime} ms，超過預算 ${REWRITE_PROCESSING_MAX_WAIT_MS} ms",
        )
        assertEquals(1, cloud.sentIds.distinct().size, "同一次按下從頭到尾只用一個 client_mutation_id")
        assertTrue(cloud.sentIds.size >= 2, "至少問過一次才知道要不要再問")
    }

    /** 永遠回「還在處理」，等待時間由測試指定。 */
    private class AlwaysProcessing(private val retryAfterMs: Long) : CloudApi by FakeCloudApi() {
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
            throw ApiException(ApiException.CODE_IN_PROGRESS, 409, "這個動作還在處理", null, retryAfterMs)
        }
    }
}
