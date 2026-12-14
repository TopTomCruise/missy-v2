package com.toptomcruise.missy.v2.data.db

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.DraftState
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * 待辦／信稿／待查的畫面順序＝雲端草稿給的順序。
 * 個別更新（稍後→復原、改信稿、補答）只改內容，不能把該列搬到清單尾端；重開也一樣。
 * 十張以上時不能用 id 字串排序（todo_10 會排在 todo_2 前面）。
 */
class DraftChildOrderTest {
    @Test
    fun draftChildrenKeepCloudOrderAcrossUpdatesAndReopen() {
        val db = testDatabase()
        val vault = Vault(db, FixedClock())
        val draft = draftWithTwelveItems()
        vault.saveDraft(draft)

        assertEquals(todoIds(), vault.todos(DRAFT_ID).map { it.todoId }, "初次寫入要照雲端順序")
        assertEquals(letterIds(), vault.letters(DRAFT_ID).map { it.letterId }, "初次寫入要照雲端順序")
        assertEquals(pendingIds(), vault.pending(DRAFT_ID).map { it.pendingId }, "初次寫入要照雲端順序")

        // 左滑「稍後」再按「復原」：兩次都只改第二張，不該把它搬到最後。
        val second = vault.todo("todo_2")!!
        vault.saveTodo(second.toBuilder().setState(TodoState.TODO_STATE_SNOOZED).setRevision(second.revision + 1).build())
        vault.saveTodo(second.toBuilder().setState(TodoState.TODO_STATE_SUGGESTED).setRevision(second.revision + 2).build())
        assertEquals(todoIds(), vault.todos(DRAFT_ID).map { it.todoId }, "待辦改狀態後要留在原位")

        val letter = vault.letter("letter_2")!!
        vault.saveLetter(letter.toBuilder().setRevision(letter.revision + 1).build())
        assertEquals(letterIds(), vault.letters(DRAFT_ID).map { it.letterId }, "信稿改欄位後要留在原位")

        vault.updatePending(
            vault.pendingCard("pending_2")!!
                .withStatus(PendingStatus.PENDING_STATUS_ANSWERED)
                .withRevision(3)
                .withAnswer("總部營運長核准"),
        )
        assertEquals(pendingIds(), vault.pending(DRAFT_ID).map { it.pendingId }, "待查補答後要留在原位")

        // 重開草稿（新的 Vault 對同一個資料庫）順序仍要一致。
        val reopened = Vault(db, FixedClock())
        assertEquals(todoIds(), reopened.todos(DRAFT_ID).map { it.todoId }, "重開後待辦順序要一致")
        assertEquals(letterIds(), reopened.letters(DRAFT_ID).map { it.letterId }, "重開後信稿順序要一致")
        assertEquals(pendingIds(), reopened.pending(DRAFT_ID).map { it.pendingId }, "重開後待查順序要一致")

        // 雲端重送整份草稿（先刪再寫）也要照新清單順序，不受舊 rowid 影響。
        vault.saveDraft(draft)
        assertEquals(todoIds(), vault.todos(DRAFT_ID).map { it.todoId }, "重寫後待辦順序要一致")
    }

    private fun draftWithTwelveItems(): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(DRAFT_ID)
        .setRecordingId("rec_test")
        .setRevision(1)
        .setState(DraftState.DRAFT_STATE_READY)
        .addAllLetters(
            (1..12).map { index ->
                letter {
                    workspaceId = "ws_test"
                    letterId = "letter_$index"
                    draftId = DRAFT_ID
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    revision = 1
                    subject = "第 $index 封"
                    paragraphs.add(letterParagraph { text = "第 $index 段" })
                }
            },
        )
        .addAllTodos(
            (1..12).map { index ->
                todoCard {
                    workspaceId = "ws_test"
                    todoId = "todo_$index"
                    draftId = DRAFT_ID
                    text = "第 $index 張"
                    state = TodoState.TODO_STATE_SUGGESTED
                    revision = 1
                }
            },
        )
        .addAllPending(
            (1..12).map { index ->
                pendingQuestion {
                    workspaceId = "ws_test"
                    pendingId = "pending_$index"
                    draftId = DRAFT_ID
                    questionKey = "q$index"
                    reason = "第 $index 題沒有提到"
                    status = PendingStatus.PENDING_STATUS_OPEN
                    revision = 1
                }
            },
        )
        .build()

    private fun todoIds() = (1..12).map { "todo_$it" }

    private fun letterIds() = (1..12).map { "letter_$it" }

    private fun pendingIds() = (1..12).map { "pending_$it" }

    private companion object {
        const val DRAFT_ID = "draft_order"
    }
}
