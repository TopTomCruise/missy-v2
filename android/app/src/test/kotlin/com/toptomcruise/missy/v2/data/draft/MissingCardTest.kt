package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.editLetterField
import com.toptomcruise.missy.v2.data.discard
import com.toptomcruise.missy.v2.data.answerPending
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.net.ApiException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 雲端快照漏給一張卡：這份草稿還有連網送出中的修改（停住的也算）時，卡與記號都要留著，
 * 否則使用者的字、重試與放棄的入口一起消失，連「這一列屬於哪份草稿」都反查不到。
 *
 * 這一份走連網的規則（票 #110／#113）：按下不先寫本機，被打的字在動作裡；
 * 補拉只是換內容，不是使用者的放棄。信稿另外照 #110 的已刪除規則：
 * 補拉確認雲端真的沒有這封信，就把沒有入口的失敗動作收掉，本機打的字留著。
 */
class MissingCardTest {
    private val draftId = "draft_missing"
    private val pendingId = "q_missing"
    private val letterId = "l_missing"
    private val todoId = "t_missing"
    private val clock = FixedClock()
    private val vault = testVault(clock)
    private val api = FakeCloudApi()
    private val editor = DraftEditor(vault, api, clock, {})

    private fun snapshot(): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(draftId)
        .setRecordingId("rec_missing")
        .setRevision(1)
        .addPending(
            pendingQuestion {
                workspaceId = "ws_test"
                this.draftId = this@MissingCardTest.draftId
                this.pendingId = this@MissingCardTest.pendingId
                revision = 1
                status = PendingStatus.PENDING_STATUS_OPEN
                confirmable = false
            },
        )
        .addLetters(
            letter {
                workspaceId = "ws_test"
                this.draftId = this@MissingCardTest.draftId
                this.letterId = this@MissingCardTest.letterId
                revision = 1
                subject = "base"
            },
        )
        .addTodos(
            todoCard {
                workspaceId = "ws_test"
                this.draftId = this@MissingCardTest.draftId
                todoId = this@MissingCardTest.todoId
                text = "整理欄位"
                state = TodoState.TODO_STATE_SUGGESTED
                this.revision = 1
            },
        )
        .build()

    private fun seed() {
        vault.saveDraft(snapshot())
        api.draft = snapshot()
    }

    /** 斷線：這一筆停在原地等重試，不是要回去對雲端（needsRefresh＝false）。 */
    private fun disconnects() {
        api.nextSendFailure = ApiException.network(java.io.IOException("斷線"))
    }

    /** 4 秒復原窗過了，該送的都送一次：測試裡送出的時機由這裡決定。 */
    private suspend fun sends() {
        clock.now += UndoWindow.WINDOW_MS
        editor.flushOnlineTodoActions()
        editor.flushOnlineDecisions()
        editor.flushOnlineLetterActions()
    }

    @Test
    fun `停住的待查連續兩次缺卡，第三次恢復後重試送得出去`(): Unit = runBlocking {
        seed()
        disconnects()
        val id = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        sends()
        assertEquals(OnlineActionPhase.FAILED, editor.onlinePendingAnswerFor(pendingId)!!.phase)
        editor.markRefreshNeeded(draftId)

        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId))
        assertNotNull(vault.pendingCard(pendingId), "第一次缺卡，卡片不能消失")
        assertEquals("B", editor.onlinePendingAnswerFor(pendingId)!!.answer, "第一次缺卡，打的字不能消失")
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId), "第二次缺卡，恢復用的記號還在")
        assertNotNull(vault.pendingCard(pendingId))
        assertEquals(OnlineActionPhase.FAILED, editor.onlinePendingAnswerFor(pendingId)?.phase, "第二次缺卡，重試入口還在")

        api.draft = snapshot()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(vault.pendingCard(pendingId))
        // 回執到了、後面的補拉斷線：本機卡片停在雲端回執那一版（不是永遠停在 OPEN）。
        api.getDraftFailure = true
        assertTrue(editor.retryOnlinePendingAnswer(id), "第三次恢復後，原本停住的那一筆要能重試")
        assertNull(editor.onlinePendingAnswerFor(pendingId))
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, vault.pendingCard(pendingId)!!.question.status)
        assertEquals("B", vault.pendingCard(pendingId)!!.answer)
    }

    @Test
    fun `停住的待辦連續兩次缺卡，第三次恢復後重試送得出去`(): Unit = runBlocking {
        seed()
        disconnects()
        val id = editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        sends()
        assertEquals(OnlineActionPhase.FAILED, editor.onlineTodoAction(todoId)!!.phase)
        // 連網送出：按下不先寫本機，卡片停在已確認內容，畫面靠動作疊上去。
        assertEquals(TodoState.TODO_STATE_SUGGESTED, vault.todo(todoId)!!.state)
        editor.markRefreshNeeded(draftId)

        api.draft = snapshot().toBuilder().clearTodos().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(vault.todo(todoId), "第一次缺卡，卡片不能消失")
        assertTrue(editor.needsRefresh(draftId))
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId), "第二次缺卡，恢復用的記號還在")
        assertNotNull(vault.todo(todoId))
        assertEquals(OnlineActionPhase.FAILED, editor.onlineTodoAction(todoId)?.phase, "第二次缺卡，重試入口還在")

        api.draft = snapshot()
        assertTrue(editor.refreshIfNeeded(draftId))
        // 回執到了、後面的補拉斷線：這一筆照雲端回執收尾。
        api.getDraftFailure = true
        assertTrue(editor.retryOnlineTodoAction(id), "第三次恢復後，原本停住的那一筆要能重試")
        assertNull(editor.onlineTodoAction(todoId))
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)
    }

    @Test
    fun `停住的信稿兩次缺卡，補拉確認雲端沒有這封信，收掉重試入口但打的字還在`(): Unit = runBlocking {
        seed()
        disconnects()
        // 使用者在輸入框打的字（本機稿）與按下送出是兩件事：打的字留在設定裡，動作只帶出去。
        editor.setLetterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT, "剛剛改的")
        val id = editor.editLetterField(letterId, LetterField.LETTER_FIELD_SUBJECT, "剛剛改的")!!
        sends()
        assertEquals(OnlineActionPhase.FAILED, editor.onlineLetterAction(letterId)!!.phase)
        assertEquals("剛剛改的", editor.onlineLetterAction(letterId)!!.text)
        assertEquals("剛剛改的", editor.letterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT))
        editor.markRefreshNeeded(draftId)

        api.draft = snapshot().toBuilder().clearLetters().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(vault.letter(letterId), "第一次缺卡，卡片不能消失")
        assertEquals("剛剛改的", editor.letterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT))
        // 雲端已經確認沒有這封信：沒有入口的失敗動作收掉（票 #110 的規則），重試按了也只會撞 404。
        assertNull(editor.onlineLetterAction(letterId), "確認已刪除就沒有重試的入口")
        assertEquals("剛剛改的", editor.letterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT), "本機打的字要留給使用者")

        // 下一次補拉照雲端讓這封信消失；打的字仍然不跟著丟掉。
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertNull(vault.letter(letterId))
        assertEquals("剛剛改的", editor.letterDraftText(letterId, LetterField.LETTER_FIELD_SUBJECT))
    }

    @Test
    fun `缺卡期間按再送一次，維持停住，字還在`(): Unit = runBlocking {
        seed()
        disconnects()
        val id = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        sends()
        editor.markRefreshNeeded(draftId)
        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfNeeded(draftId))

        // 卡還缺著就再送一次：斷線，仍然是「等重試」，打的字沒有被補拉洗掉。
        disconnects()
        assertFalse(editor.retryOnlinePendingAnswer(id))
        assertEquals(OnlineActionPhase.FAILED, editor.onlinePendingAnswerFor(pendingId)!!.phase)
        assertEquals("B", editor.onlinePendingAnswerFor(pendingId)!!.answer)
        assertNotNull(vault.pendingCard(pendingId))
        // 斷線的重試不換補拉：這一筆由同一個 client_mutation_id 的重試自己收尾（票 #164 的同一條）。
        assertFalse(editor.needsRefresh(draftId))
    }

    @Test
    fun `缺卡期間放棄，動作清掉，下一次補拉照雲端讓卡消失`(): Unit = runBlocking {
        seed()
        disconnects()
        val id = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        sends()
        editor.markRefreshNeeded(draftId)
        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(vault.pendingCard(pendingId))

        // 畫面按叉：放棄這一筆停住的回答（線上入口，不是升級前舊列的 discard）。
        assertEquals(draftId, editor.discardOnlinePendingAnswer(id)!!.draftId)
        assertNull(editor.onlinePendingAnswerFor(pendingId))
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertNull(vault.pendingCard(pendingId))
        assertFalse(editor.needsRefresh(draftId))
    }

    @Test
    fun `缺的卡沒有任何待送修改，照雲端移除`(): Unit = runBlocking {
        seed()
        editor.markRefreshNeeded(draftId)
        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfMarkedAndIdle(draftId))
        assertNull(vault.pendingCard(pendingId))
        assertFalse(editor.needsRefresh(draftId))
        assertNotNull(vault.letter(letterId))
        assertNotNull(vault.todo(todoId))
    }
}
