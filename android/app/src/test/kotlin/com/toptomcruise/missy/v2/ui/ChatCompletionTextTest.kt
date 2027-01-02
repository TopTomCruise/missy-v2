package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.ChatTurnResponse
import com.toptomcruise.missy.v2.data.chat.ChatState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 票 #499：完成文案由手機依實際執行結果產生，不從模型文字猜。 */
class ChatCompletionTextTest {
    @Test
    fun `pure write turn with blank doneReply keeps card completion text`() {
        val plan = ChatTurnResponse.newBuilder()
            .setReply("")
            .setDoneReply("")
            .setNotes("")
            .build()

        val result = concludeReply(plan = plan, allWritten = true, silent = false)

        assertEquals("", result.text)
        assertFalse(result.clearCardPrefix)
        assertEquals("加好了。", completionTextForState(ChatState.TODO_CREATED))
        assertEquals("加好了。", completionTextForState(ChatState.CREATED))
        assertEquals("改好了。", completionTextForState(ChatState.RENAMED))
        assertEquals("記好了。", completionTextForState(ChatState.COMPANY_INFO_SAVED))
        assertEquals("歸好了。", completionTextForState(ChatState.DRAFT_ASSIGNED))
    }

    @Test
    fun `queried write turn shows factual reply and does not clear card completion prefix`() {
        val plan = ChatTurnResponse.newBuilder()
            .setReply("山嵐茶行的報價逾期最久。")
            .setDoneReply("")
            .setNotes("")
            .build()

        val result = concludeReply(plan = plan, allWritten = true, silent = false)

        assertEquals("山嵐茶行的報價逾期最久。", result.text)
        assertFalse(result.clearCardPrefix)
    }

    @Test
    fun `partial or failed writes never show completion reply and return only notes`() {
        val plan = ChatTurnResponse.newBuilder()
            .setReply("山嵐茶行的報價逾期最久。")
            .setDoneReply("記好了。")
            .setNotes("「下個月」我不確定是哪一天，期限先沒填。")
            .build()

        val result = concludeReply(plan = plan, allWritten = false, silent = false)

        assertEquals("「下個月」我不確定是哪一天，期限先沒填。", result.text)
        assertFalse(result.clearCardPrefix)
        assertEquals("", completionTextForState(ChatState.CREATE_FAILED))
        assertEquals("完成了 1\u00A0件，有 1\u00A0件沒做成。", completionSummary(listOf(ChatState.TODO_CREATED, ChatState.CREATE_FAILED)))
        assertEquals("", completionSummary(listOf(ChatState.CREATE_FAILED)))
    }

    @Test
    fun `all succeeded writes produce phone summary without trusting model prose`() {
        assertEquals("加好了。", completionSummary(listOf(ChatState.CREATED, ChatState.TODO_CREATED)))
        assertEquals("改好了。", completionSummary(listOf(ChatState.RENAMED)))
        assertEquals("都處理好了。", completionSummary(listOf(ChatState.CREATED, ChatState.RENAMED)))
    }

    @Test
    fun `program doneReply still clears card prefix when all writes succeed and not silent`() {
        val plan = ChatTurnResponse.newBuilder()
            .setDoneReply("記好了，之後問產品或寫信都會用到。")
            .build()

        val ok = concludeReply(plan = plan, allWritten = true, silent = false)
        assertEquals("記好了，之後問產品或寫信都會用到。", ok.text)
        assertTrue(ok.clearCardPrefix)

        val silent = concludeReply(plan = plan, allWritten = true, silent = true)
        assertEquals("", silent.text)
        assertFalse(silent.clearCardPrefix)
    }
}
