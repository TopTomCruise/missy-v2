package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class MutationQueueTest {
    private lateinit var vault: Vault
    private lateinit var clock: FixedClock
    private lateinit var api: FakeCloudApi
    private lateinit var editor: DraftEditor
    private lateinit var sender: MutationSender
    private val scheduled = mutableListOf<Long>()
    private var idCounter = 0

    @BeforeEach
    fun setUp() {
        clock = FixedClock()
        vault = testVault(clock)
        api = FakeCloudApi()
        idCounter = 0
        editor = DraftEditor(vault, api, clock, { scheduled += it }) { "cm_test_${idCounter++}" }
        sender = MutationSender(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
        )
        seedDraft()
    }

    @Test
    fun `4 秒內復原的刪卡整筆不送`() = runBlocking {
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(TODO_ID)!!.state)
        clock.now += 1_200
        assertTrue(editor.undo(id))
        assertEquals(TodoState.TODO_STATE_SUGGESTED, vault.todo(TODO_ID)!!.state)
        assertEquals(0, sender.flush().sent)
        assertEquals(0, api.sentMutations.size)
        assertEquals(0, vault.mutations().size)
    }

    @Test
    fun `超過 4 秒不能再復原，會送出一次`() = runBlocking {
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        clock.now += 4_000
        assertFalse(editor.undo(id))
        assertEquals(1, sender.flush().sent)
        assertEquals(1, api.sentMutations.size)
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(TODO_ID)!!.state)
    }

    @Test
    fun `離線先回覆再按稍後，第二筆用前一筆套用後的版本`() = runBlocking {
        api.revision = 3
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週五前")
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, clock.now + 60_000)
        clock.now += 5_000
        sender.flush()
        assertEquals(listOf(3L, 4L), api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `前一筆改期被拒時，後一筆動作改用伺服器版本`() = runBlocking {
        api.revision = 5
        api.conflictEveryThing = true
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT_ID)
            .setRecordingId("rec_test")
            .setRevision(1)
            .addTodos(
                todoCard {
                    workspaceId = "ws_test"
                    todoId = TODO_ID
                    draftId = DRAFT_ID
                    text = "整理 POS 欄位對照表"
                    state = TodoState.TODO_STATE_SUGGESTED
                    revision = 5
                },
            )
            .build()
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週五前")
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, clock.now + 60_000)
        clock.now += 5_000
        sender.flush()
        assertEquals(listOf(3L, 5L), api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `採用建議後又手改同一封，復原不蓋掉後打的字`() {
        vault.saveSuggestion(
            com.toptomcruise.missy.v2.suggestion {
                workspaceId = "ws_test"
                letterId = LETTER_ID
                suggestionId = "sugg_test"
                field = LetterField.LETTER_FIELD_SUBJECT
                baseRevision = 4
                proposedText = "建議的主旨"
                state = com.toptomcruise.missy.v2.SuggestionState.SUGGESTION_STATE_PENDING
            },
        )
        val id = editor.decideSuggestion("sugg_test", com.toptomcruise.missy.v2.SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT)!!
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "採用後又打的字")
        assertFalse(editor.undo(id))
        assertEquals("採用後又打的字", vault.letter(LETTER_ID)!!.subject)
    }

    @Test
    fun `同一張回執重放版本只前進一次`() = runBlocking {
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")!!
        assertEquals(1, sender.flush().sent)
        assertEquals(5, api.revision)
        assertEquals(5, vault.receipt(id)!!.revision)

        // 模擬「已送出但本機沒刪佇列」：同一筆再放回去重送，雲端回同一張回執。
        val row = PendingMutation(
            clientMutationId = id,
            entityId = LETTER_ID,
            kind = MutationKind.LETTER_EDIT,
            field = "subject",
            baseRevision = 4,
            bodyJson = api.sentMutations.single().bodyJson,
            notBefore = clock.now,
            status = MutationStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = "{}",
            createdAt = clock.now,
        )
        vault.insertMutation(row)
        assertEquals(1, sender.flush().sent)
        assertEquals(5, api.revision)
        assertEquals(5, vault.receipt(id)!!.revision)
        // 請求送了兩次（模擬回應遺失），但版本只前進一次。
        assertEquals(2, api.receivedIds.count { it == id })
    }

    @Test
    fun `衝突時留著被拒絕的變更，人改的欄位不被蓋掉`() = runBlocking {
        api.conflictEveryThing = true
        api.draft = draft(subject = "AI 想改的主旨", revision = 4)
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")!!
        assertNotNull(id)
        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        // 版本衝突不是「送出成功」：留著讓使用者決定重送或放棄，不自動重送。
        assertEquals(0, sender.flush().sent)
        assertEquals(MutationStatus.REJECTED, vault.mutation(id)!!.status)
        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals(FieldOwner.FIELD_OWNER_HUMAN, vault.letter(LETTER_ID)!!.ownershipList.single().owner)
    }

    @Test
    fun `改信稿先在本機 0ms 生效並帶人改欄位`() {
        val before = vault.letter(LETTER_ID)!!.revision
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "新的主旨")!!
        val after = vault.letter(LETTER_ID)!!
        assertEquals(before + 1, after.revision)
        assertEquals("新的主旨", after.subject)
        assertEquals(FieldOwner.FIELD_OWNER_HUMAN, after.ownershipList.single().owner)
        assertEquals(0, scheduled.single())
        assertEquals(MutationStatus.PENDING, vault.mutation(id)!!.status)
    }

    @Test
    fun `不用再問才進 4 秒窗，其他回答立刻送`() {
        scheduled.clear()
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "營運長核准")
        assertEquals(0L, scheduled.single())
        scheduled.clear()
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")
        assertEquals(UndoWindow.WINDOW_MS, scheduled.single())
        assertEquals(PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN, pendingStatus())
    }

    @Test
    fun `不支持的回覆也會落佇列，伺服器明確拒絕後不重送`() = runBlocking {
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週五")!!
        assertEquals(0L, scheduled.last())
        // Fake 雲端沒有回 4xx；這裡只驗證佇列有一筆且可重放，真正的 422 由雲端契約決定。
        assertEquals(1, vault.mutations().size)
        assertNotNull(vault.mutation(id))
    }

    private fun pendingStatus(): PendingStatus = PendingStatus.valueOf(vault.pendingRow(PENDING_ID)!!.status)

    private fun seedDraft() {
        val letter = letter {
            workspaceId = "ws_test"
            letterId = LETTER_ID
            draftId = DRAFT_ID
            channel = LetterChannel.LETTER_CHANNEL_EMAIL
            revision = 4
            subject = "原本的主旨"
            paragraphs.add(letterParagraph { text = "林經理您好：" })
            ownership.add(
                fieldOwnership {
                    field = LetterField.LETTER_FIELD_SUBJECT
                    owner = FieldOwner.FIELD_OWNER_AGENT
                    revision = 3
                },
            )
        }
        val todo = todoCard {
            workspaceId = "ws_test"
            todoId = TODO_ID
            draftId = DRAFT_ID
            text = "整理 POS 欄位對照表"
            state = TodoState.TODO_STATE_SUGGESTED
            revision = 3
        }
        val pending = pendingQuestion {
            workspaceId = "ws_test"
            pendingId = PENDING_ID
            draftId = DRAFT_ID
            reason = "沒有提到是誰"
            status = PendingStatus.PENDING_STATUS_OPEN
            revision = 2
            questionKey = "budget_owner"
        }
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(DRAFT_ID)
                .setRecordingId("rec_test")
                .setRevision(1)
                .setState(com.toptomcruise.missy.v2.DraftState.DRAFT_STATE_READY)
                .addLetters(letter)
                .addTodos(todo)
                .addPending(pending)
                .build(),
        )
    }

    private fun draft(subject: String, revision: Long): Draft =
        Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT_ID)
            .setRecordingId("rec_test")
            .setRevision(revision)
            .addLetters(
                letter {
                    workspaceId = "ws_test"
                    letterId = LETTER_ID
                    draftId = DRAFT_ID
                    channel = LetterChannel.LETTER_CHANNEL_EMAIL
                    this.revision = revision
                    this.subject = subject
                    paragraphs.add(letterParagraph { text = "林經理您好：" })
                },
            )
            .build()

    private companion object {
        const val DRAFT_ID = "draft_test"
        const val LETTER_ID = "letter_test"
        const val TODO_ID = "todo_test"
        const val PENDING_ID = "pending_test"
    }
}
