package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.snoozedUntilOrNull
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 待辦動作的本機語義：已加入的稍後不退狀態、完成是 DONE、兩者都走 4 秒復原。 */
class TodoActionTest {
    private val clock = FixedClock()
    private val vault: Vault = testVault(clock)
    private val editor = DraftEditor(vault, FakeCloudApi(), clock, {})

    @Test
    fun `已加入的待辦按稍後維持 ADDED，時間到或再動作就清掉`() {
        seed(TodoState.TODO_STATE_ADDED)

        val id = editor.todoAction(Id, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)!!
        val snoozed = vault.todo(Id)!!
        assertEquals(TodoState.TODO_STATE_ADDED, snoozed.state, "不可以退回還沒決定")
        assertTrue(snoozed.hasSnoozedUntil())
        assertTrue(vault.mutation(id)!!.notBefore > clock.now, "稍後要留 4 秒復原")

        // 4 秒內復原：整筆不送，喚回時間也還原。
        assertTrue(editor.undo(id))
        assertFalse(vault.todo(Id)!!.hasSnoozedUntil())
        assertEquals(0, vault.mutations().size)

        // 再按一次稍後，時間過了就等於沒設（讀取時清掉），狀態仍是 ADDED。
        editor.todoAction(Id, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
        clock.now += 120_000
        assertNull(vault.todo(Id)!!.snoozedUntilOrNull)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(Id)!!.state)
    }

    @Test
    fun `還沒決定的待辦按稍後照舊轉 SNOOZED`() {
        seed(TodoState.TODO_STATE_SUGGESTED)
        editor.todoAction(Id, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
        assertEquals(TodoState.TODO_STATE_SNOOZED, vault.todo(Id)!!.state)
    }

    @Test
    fun `完成是 DONE，4 秒內復原就整筆不送`() {
        seed(TodoState.TODO_STATE_ADDED)
        val before = vault.todo(Id)!!

        val id = editor.todoAction(Id, TodoActionKind.TODO_ACTION_KIND_COMPLETE)!!
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(Id)!!.state)
        assertEquals(1, vault.mutations().size)
        assertTrue(vault.mutation(id)!!.notBefore - clock.now == UndoWindow.WINDOW_MS)

        assertTrue(editor.undo(id))
        assertEquals(before.state, vault.todo(Id)!!.state)
        assertEquals(before.revision, vault.todo(Id)!!.revision)
        assertEquals(0, vault.mutations().size, "復原等於沒有痕跡")
    }

    private fun seed(initialState: TodoState) {
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId("draft_todo_action")
                .setRecordingId("rec_todo_action")
                .setRevision(1)
                .addTodos(
                    todoCard {
                        workspaceId = "ws_test"
                        todoId = Id
                        draftId = "draft_todo_action"
                        text = "整理欄位對照表"
                        this.state = initialState
                        due = todoDue {
                            this.state = TodoDueState.TODO_DUE_STATE_FIXED
                            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                            dueDate = "2026-12-14"
                        }
                        revision = 1
                    },
                )
                .build(),
        )
    }

    private companion object {
        const val Id = "todo_action"
    }
}
