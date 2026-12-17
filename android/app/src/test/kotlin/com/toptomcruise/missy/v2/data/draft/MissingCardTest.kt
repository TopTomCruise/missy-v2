package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.draft.LegacyWrite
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
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 雲端快照漏給一張卡：這份草稿還有修改（等待中或停住）時，卡與記號都要留著，
 * 否則下一次補拉連「這一列屬於哪份草稿」都反查不到，重試與放棄也找不到它。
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

    @Test
    fun `停住的待查連續兩次缺卡，第三次恢復後重試送得出去`(): Unit = runBlocking {
        seed()
        val key = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        vault.rejectLegacyWrite(key, MutationRejection.CODE_CONFLICT)
        editor.markRefreshNeeded(draftId)

        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId))
        assertEquals("B", vault.pendingCard(pendingId)!!.answer, "第一次缺卡，字不能消失")
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId), "第二次缺卡，恢復用的記號還在")
        assertEquals("B", vault.pendingCard(pendingId)!!.answer)

        api.draft = snapshot()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(vault.pendingCard(pendingId))
        val retried = editor.retry(key)
        assertNotNull(retried, "第三次恢復後，原本的停住列要能重試")
        assertEquals(LegacyWriteStatus.PENDING, vault.legacyWrite(retried!!)!!.status)
        assertEquals("B", vault.pendingCard(pendingId)!!.answer)
    }

    @Test
    fun `停住的待辦連續兩次缺卡，第三次恢復後重試送得出去`(): Unit = runBlocking {
        seed()
        val key = editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        vault.rejectLegacyWrite(key, MutationRejection.CODE_CONFLICT)
        editor.markRefreshNeeded(draftId)

        api.draft = snapshot().toBuilder().clearTodos().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(todoId)!!.state)
        assertTrue(editor.needsRefresh(draftId))
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId))
        assertNotNull(vault.todo(todoId))

        api.draft = snapshot()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(editor.retry(key))
        assertNotNull(vault.todo(todoId))
    }

    @Test
    fun `停住的信稿兩次缺卡，第三次恢復後重試送得出去`(): Unit = runBlocking {
        seed()
        val key = editor.editLetterField(letterId, LetterField.LETTER_FIELD_SUBJECT, "剛剛改的")!!
        vault.rejectLegacyWrite(key, MutationRejection.CODE_CONFLICT)
        editor.markRefreshNeeded(draftId)

        api.draft = snapshot().toBuilder().clearLetters().build()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertEquals("剛剛改的", vault.letter(letterId)!!.subject)
        assertTrue(editor.needsRefresh(draftId))
        assertTrue(editor.refreshIfNeeded(draftId))
        assertTrue(editor.needsRefresh(draftId))
        assertNotNull(vault.letter(letterId))

        api.draft = snapshot()
        assertTrue(editor.refreshIfNeeded(draftId))
        assertNotNull(editor.retry(key))
        assertNotNull(vault.letter(letterId))
    }

    @Test
    fun `缺卡期間按再送一次，維持停住，字還在`(): Unit = runBlocking {
        seed()
        val key = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        vault.rejectLegacyWrite(key, MutationRejection.CODE_CONFLICT)
        editor.markRefreshNeeded(draftId)
        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfNeeded(draftId))

        assertNull(editor.retry(key))
        assertEquals(LegacyWriteStatus.REJECTED, vault.legacyWrite(key)!!.status)
        assertEquals("B", vault.pendingCard(pendingId)!!.answer)
        assertTrue(editor.needsRefresh(draftId))
    }

    @Test
    fun `缺卡期間放棄，佇列清掉，下一次補拉照雲端讓卡消失`(): Unit = runBlocking {
        seed()
        val key = editor.answerPending(pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        vault.rejectLegacyWrite(key, MutationRejection.CODE_CONFLICT)
        editor.markRefreshNeeded(draftId)
        api.draft = snapshot().toBuilder().clearPending().build()
        assertTrue(editor.refreshIfNeeded(draftId))

        assertEquals(draftId, editor.discard(key))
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
