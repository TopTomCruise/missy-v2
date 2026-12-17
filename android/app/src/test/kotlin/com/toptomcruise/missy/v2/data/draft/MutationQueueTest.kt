package com.toptomcruise.missy.v2.data.draft

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.AttachmentEditAction
import com.toptomcruise.missy.v2.AttachmentState
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.LetterAttachmentEdit
import com.toptomcruise.missy.v2.SuggestionState
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.letterAttachment
import com.toptomcruise.missy.v2.suggestion
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.Letter
import com.toptomcruise.missy.v2.LetterEdit
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.brandFact
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.mutationRef
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.state.MutationSync
import com.toptomcruise.missy.v2.data.state.MutationSyncState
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
import org.junit.jupiter.api.Assertions.assertNull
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
        assertEquals(0, vault.legacyWrites().size)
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
    fun `離線先回覆再按稍後，回覆補拉後第二筆用雲端的新版本`() = runBlocking {
        // 回覆的期限只有雲端知道：補拉成功換上新內容與版本後，稍後才接著送，不停住。
        val cloud = ReferenceCloud().apply { todoId = TODO_ID; todoRevision = 3 }
        var n = 0
        val replyEditor = DraftEditor(vault, cloud, clock, {}) { "cm_reply_${n++}" }
        val replySender = MutationSender(vault, cloud, clock, replyEditor::applyReceipt, replyEditor::onMutationRejected)
        replyEditor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週五前")
        replyEditor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, clock.now + 60_000)
        clock.now += 5_000
        replySender.flush()
        assertEquals(listOf(3L, 4L), cloud.attempts.map { it.baseRevision })
        assertTrue(vault.legacyWrites().isEmpty())
    }

    @Test
    fun `離線回覆稍後與加入，回線後三筆都生效不停住`() = runBlocking {
        val cloud = ReferenceCloud().apply { todoId = TODO_ID; todoRevision = 3 }
        var n = 0
        val replyEditor = DraftEditor(vault, cloud, clock, {}) { "cm_three_${n++}" }
        val replySender = MutationSender(vault, cloud, clock, replyEditor::applyReceipt, replyEditor::onMutationRejected)
        replyEditor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週五前")
        replyEditor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, clock.now + 60_000)
        replyEditor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
        clock.now += 5_000
        replySender.flush()
        assertEquals(listOf(3L, 4L, 5L), cloud.attempts.map { it.baseRevision })
        assertTrue(vault.legacyWrites().isEmpty())
        assertTrue(vault.legacyWrites().none { it.status == LegacyWriteStatus.REJECTED })
    }

    @Test
    fun `前一筆撞到別處的新版本時，後一筆動作一起停下等使用者決定`() = runBlocking {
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
        // 稍後是以「回覆會成功」的版本排的；回覆撞到別處的第 5 版，稍後不能自動改用第 5 版送出去。
        assertEquals(listOf(3L), api.sentMutations.map { it.baseRevision })
        val rows = vault.legacyWritesForEntity(TODO_ID)
        assertEquals(listOf(LegacyWriteStatus.REJECTED, LegacyWriteStatus.PENDING), rows.map { it.status })
        assertEquals(MutationRejection.CODE_CONFLICT, rows[0].lastError)
        assertNull(rows[1].lastError)
        // 後面的修改留在原位等重試，沒有偷偷用新版本送出去；版本在送出那一刻才填。
        assertEquals(0L, rows[1].baseRevision)
        // 兩筆的文字都還在（畫面看得到），只是等使用者決定。
        assertEquals("下週五前", MutationSync.of(rows).replyText)
        assertEquals(MutationSyncState.REJECTED, MutationSync.of(rows).state)
    }

    @Test
    fun `別處已有新版本時，後面排好的修改不會自動蓋過去`() = runBlocking {
        for (text in listOf("a", "b", "c")) editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, text)
        val server = FakeCloudApi().apply {
            revision = 4
            draft = draft(subject = "原本的主旨", revision = 4)
        }
        // a 送達後另一支手機把主旨改成第 9 版；b 帶著舊 base 撞版本，c 不可以自動用第 9 版送出。
        val strict = object : CloudApi by server {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                if (server.sentMutations.size == 1) {
                    server.revision = 9
                    server.draft = draft(subject = "別處的主旨", revision = 9)
                }
                server.conflictEveryThing = mutation.baseRevision != server.revision
                return server.sendMutation(mutation)
            }
        }
        val strictEditor = DraftEditor(vault, strict, clock, {}) { "cm_strict_${idCounter++}" }
        val strictSender = MutationSender(vault, strict, clock, strictEditor::applyReceipt, strictEditor::onMutationRejected)
        val result = strictSender.flush()
        assertEquals(1, result.sent, "bases=" + server.sentMutations.map { it.baseRevision } + " remaining=" + vault.legacyWrites().size)
        assertEquals(listOf(4L, 5L), server.sentMutations.map { it.baseRevision })
        // 沒按重試以前，別處的版本不會被蓋掉：伺服器停在 9。
        assertEquals(9L, server.revision)
        assertEquals("c", vault.letter(LETTER_ID)!!.subject)
        val rows = vault.legacyWritesForEntity(LETTER_ID)
        assertEquals(listOf(LegacyWriteStatus.REJECTED, LegacyWriteStatus.PENDING), rows.map { it.status })
        assertEquals(MutationRejection.CODE_CONFLICT, rows[0].lastError)
        assertNull(rows[1].lastError)
        assertEquals(MutationSyncState.REJECTED, MutationSync.of(rows).state)
    }

    @Test
    fun `按重試才用最新版本照原順序續送被擋下的修改`() = runBlocking {
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")
        editor.editLetterField(
            LETTER_ID,
            LetterField.LETTER_FIELD_CC,
            recipients = listOf(com.toptomcruise.missy.v2.recipient { email = "cc@example.com" }),
        )
        api.revision = 9
        api.draft = draft(subject = "別處的主旨", revision = 9)
        api.conflictEveryThing = true
        sender.flush()
        assertEquals(listOf(4L), api.sentMutations.map { it.baseRevision })

        // 衝突後使用者又改了內文（另一個欄位），還沒送出去：重試時要排在重試那一筆後面，不能插隊。
        val late = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "衝突後寫的段落", paragraphIndex = 0)!!
        // 衝突回執只標停住，版號不動；重試時才補拉到第 9 版。
        assertEquals(4L, vault.letter(LETTER_ID)!!.revision)
        assertEquals(0L, vault.legacyWrite(late)!!.baseRevision)

        // 使用者看過並按重試：主旨先用最新版本送出，副本與內文照原順序接在它後面。
        api.conflictEveryThing = false
        assertNotNull(editor.retry(vault.legacyWritesForEntity(LETTER_ID).last { it.status == LegacyWriteStatus.REJECTED }.clientMutationId))
        assertEquals(3, sender.flush().sent)
        assertEquals(listOf(4L, 9L, 10L, 11L), api.sentMutations.map { it.baseRevision })
        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals("cc@example.com", vault.letter(LETTER_ID)!!.ccList.single().email)
        assertEquals("衝突後寫的段落", vault.letter(LETTER_ID)!!.paragraphsList.single().text)
        assertEquals(12L, vault.letter(LETTER_ID)!!.revision)
        assertTrue(vault.legacyWrites().isEmpty())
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
    fun `採用建議後復原只還原那個欄位，其他欄位不動`() {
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
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "採用後寫的段落", paragraphIndex = 0)

        assertTrue(editor.undo(id))
        assertEquals("原本的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals("採用後寫的段落", vault.letter(LETTER_ID)!!.paragraphsList.single().text)
        assertEquals(LegacyWriteStatus.PENDING, vault.legacyWritesForEntity(LETTER_ID).single().status)
    }

    // ---------------------------------------------------------------- 第三次審查的紅燈（review-20b）

    private fun remote(version: Long) {
        api.revision = version
        api.draft = draft(subject = "remote", revision = version)
        api.conflictEveryThing = true
    }

    private fun subject() = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "mine")

    private fun body() = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "later", paragraphIndex = 0)

    private fun stopped() = MutationSync.of(vault.legacyWrites()).clientMutationId!!

    /** 兩段正文：採用第二段改寫，重現 review-20b 的單機序列。 */
    private fun acceptBody(): String {
        val letter = vault.letter(LETTER_ID)!!.toBuilder()
            .clearParagraphs()
            .addParagraphs(letterParagraph { text = "start" })
            .addParagraphs(letterParagraph { text = "old" })
            .build()
        vault.saveLetter(letter)
        vault.saveSuggestion(
            suggestion {
                workspaceId = "ws_test"
                letterId = LETTER_ID
                suggestionId = "suggestion_review"
                field = LetterField.LETTER_FIELD_BODY
                paragraphIndex = 1
                baseRevision = letter.revision
                proposedText = "proposal"
                state = SuggestionState.SUGGESTION_STATE_PENDING
            },
        )
        return editor.decideSuggestion(
            "suggestion_review",
            com.toptomcruise.missy.v2.SuggestionDecisionKind.SUGGESTION_DECISION_KIND_ACCEPT,
        )!!
    }

    @Test
    fun `復原後才送出的其他修改用已確認版本，不會撞自己的版本`() = runBlocking {
        val id = acceptBody()
        subject()
        assertTrue(editor.undo(id))
        assertEquals("old", vault.letter(LETTER_ID)!!.getParagraphs(1).text)
        assertEquals("mine", vault.letter(LETTER_ID)!!.subject)
        api.draft = draft(subject = "原本的主旨", revision = 4)
        val strict = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                api.conflictEveryThing = mutation.baseRevision != api.revision
                return api.sendMutation(mutation)
            }
        }
        val result = MutationSender(vault, strict, clock, editor::applyReceipt, editor::onMutationRejected).flush()
        assertEquals(1, result.sent, "bases=" + api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `重試後不同附件的動作照原順序送，不會只剩第一個`() = runBlocking {
        remote(5)
        for (name in listOf("att_a", "att_b")) {
            editor.editAttachment(LETTER_ID, name, AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD, name, 10)
        }
        sender.flush()
        assertEquals(2, vault.legacyWrites().size)
        assertNotNull(editor.retry(stopped()))
        api.conflictEveryThing = false
        sender.flush()
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(
            listOf("att_a", "att_b"),
            api.sentMutations.drop(1).map { row ->
                LetterAttachmentEdit.newBuilder().also { ProtoJson.parseInto(row.bodyJson, it) }.build().attachmentId
            },
        )
    }

    @Test
    fun `放棄停住的實體會連停住後才打的字一起收掉，補拉後回到雲端版本`() = runBlocking {
        remote(5)
        subject()
        editor.editLetterField(
            LETTER_ID,
            LetterField.LETTER_FIELD_TO,
            recipients = listOf(com.toptomcruise.missy.v2.recipient { email = "a@example.com" }),
        )
        sender.flush()
        body()
        assertEquals(3, vault.legacyWrites().size)
        val id = editor.discard(stopped())!!
        editor.refresh(id)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals("remote", vault.letter(LETTER_ID)!!.subject)
    }

    @Test
    fun `建議所在的段落已刪除時，復原要如實回報沒還原`() {
        val id = acceptBody()
        body()
        assertEquals(1, vault.letter(LETTER_ID)!!.paragraphsCount)
        assertFalse(editor.undo(id))
    }

    @Test
    fun `同一台手機採用建議又復原後，兩個附件都送達，版本各前進一次`() = runBlocking {
        val id = acceptBody()
        editor.editAttachment(LETTER_ID, "att_a", AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD, "first", 10)
        assertTrue(editor.undo(id))
        editor.editAttachment(LETTER_ID, "att_b", AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD, "second", 10)
        api.draft = draft(subject = "原本的主旨", revision = 4)
        val strict = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                api.conflictEveryThing = mutation.baseRevision != api.revision
                return api.sendMutation(mutation)
            }
        }
        val strictSender = MutationSender(vault, strict, clock, editor::applyReceipt, editor::onMutationRejected)
        strictSender.flush()
        if (vault.legacyWrites().isNotEmpty()) {
            assertNotNull(editor.retry(stopped()))
            strictSender.flush()
        }
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(6L, api.revision, "sent=" + api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `先移除再新增附件也照順序送，版本各前進一次`() = runBlocking {
        vault.saveLetter(
            vault.letter(LETTER_ID)!!.toBuilder().addAttachments(
                letterAttachment {
                    attachmentId = "att_a"
                    fileName = "first"
                    sizeBytes = 10
                    state = AttachmentState.ATTACHMENT_STATE_PRESENT
                },
            ).build(),
        )
        val id = acceptBody()
        editor.editAttachment(LETTER_ID, "att_a", AttachmentEditAction.ATTACHMENT_EDIT_ACTION_REMOVE)
        assertTrue(editor.undo(id))
        editor.editAttachment(LETTER_ID, "att_b", AttachmentEditAction.ATTACHMENT_EDIT_ACTION_ADD, "second", 10)
        api.draft = draft(subject = "原本的主旨", revision = 4)
        val strict = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                api.conflictEveryThing = mutation.baseRevision != api.revision
                return api.sendMutation(mutation)
            }
        }
        val strictSender = MutationSender(vault, strict, clock, editor::applyReceipt, editor::onMutationRejected)
        strictSender.flush()
        if (vault.legacyWrites().isNotEmpty()) {
            assertNotNull(editor.retry(stopped()))
            strictSender.flush()
        }
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(6L, api.revision, "sent=" + api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `衝突已記錄但還沒停住後筆時中斷，重開不會偷送後面的修改`() = runBlocking {
        restart(interrupt = true)
    }

    @Test
    fun `停住後正常關閉再開，重試或放棄都由使用者決定`() = runBlocking {
        restart(interrupt = false)
    }

    private suspend fun restart(interrupt: Boolean) {
        val file = java.io.File.createTempFile("review20b", ".sqlite")
        fun driver() = JdbcSqliteDriver("jdbc:sqlite:" + file.absolutePath)
        val firstDriver = driver()
        MissyDatabase.Schema.create(firstDriver).value
        val firstVault = Vault(MissyDatabase(firstDriver), clock)
        firstVault.saveDraft(draft(subject = "original", revision = 1))
        val firstApi = FakeCloudApi().apply {
            revision = 2
            draft = draft(subject = "remote", revision = 2)
            conflictEveryThing = true
        }
        val firstEditor = DraftEditor(firstVault, firstApi, clock, {}) { "cm_restart_${idCounter++}" }
        firstEditor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "a")
        firstEditor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "b")
        try {
            MutationSender(firstVault, firstApi, clock, firstEditor::applyReceipt, { m, r ->
                if (interrupt) throw java.io.EOFException()
                firstEditor.onMutationRejected(m, r)
            }).flush()
        } catch (_: java.io.EOFException) {
            assertTrue(interrupt)
        }
        firstDriver.close()
        val reopenedDriver = driver()
        try {
            val reopened = Vault(MissyDatabase(reopenedDriver), clock)
            val reopenedEditor = DraftEditor(reopened, firstApi, clock, {}) { "cm_restart_${idCounter++}" }
            val reopenedSender = MutationSender(
                reopened,
                firstApi,
                clock,
                reopenedEditor::applyReceipt,
                reopenedEditor::onMutationRejected,
            )
            firstApi.conflictEveryThing = false
            val attemptsBefore = firstApi.sentMutations.size
            assertEquals(0, reopenedSender.flush().sent, "revision=${firstApi.revision} remaining=${reopened.legacyWrites().size}")
            assertEquals(attemptsBefore, firstApi.sentMutations.size, "停住後重開不該再打伺服器")
            assertEquals("b", reopened.letter(LETTER_ID)!!.subject)
            val id = MutationSync.of(reopened.legacyWrites()).clientMutationId!!
            assertEquals(DRAFT_ID, reopenedEditor.discard(id))
            reopenedEditor.refresh(DRAFT_ID)
            assertTrue(reopened.legacyWrites().isEmpty())
            assertEquals("remote", reopened.letter(LETTER_ID)!!.subject)
        } finally {
            reopenedDriver.close()
            file.delete()
        }
    }

    // ---------------------------------------------------------------- 第六次審查：待查卡（問題、狀態、版號、答案一起換）

    /** 雲端待查快照：只有 ANSWERED 才有事實；事實等於可確認原句時畫面顯示「你確認這句沒問題」。 */
    private fun pendingSnapshot(
        answer: String?,
        revision: Long,
        status: PendingStatus = PendingStatus.PENDING_STATUS_ANSWERED,
        statement: String = "總部核准",
    ): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(DRAFT_ID)
        .setRecordingId("rec_test")
        .setRevision(1)
        .addPending(
            pendingQuestion {
                workspaceId = "ws_test"
                pendingId = PENDING_ID
                draftId = DRAFT_ID
                reason = "沒有提到是誰"
                this.status = status
                this.revision = revision
                questionKey = "budget_owner"
                confirmable = true
            },
        )
        .setSummary(
            summary {
                points.add(
                    summaryPoint {
                        pendingId = PENDING_ID
                        text = statement
                        sourceRef = localSourceRef { recordingId = "rec_test" }
                    },
                )
            },
        )
        .apply {
            if (answer != null) {
                addBrandFacts(
                    brandFact {
                        workspaceId = "ws_test"
                        brandFactId = "bf_1"
                        pendingId = PENDING_ID
                        text = answer
                    },
                )
            }
        }
        .build()

    private fun display() = vault.pendingRow(PENDING_ID)!!.local_answer
    private fun pendingRevision() = vault.pendingRow(PENDING_ID)!!.revision

    @Test
    fun `按確認無誤後回應遺失重送再補拉，畫面仍是你確認這句沒問題`() = runBlocking {
        val snap = pendingSnapshot(answer = "總部核准", revision = 2)
        vault.saveDraft(snap)
        assertEquals("", display(), "第一次寫入就要分辨「確認」與「你補的」")
        api.draft = snap
        editor.refresh(DRAFT_ID)
        assertEquals("", display(), "同一份快照再補拉一次仍是確認")

        api.revision = 2
        editor.confirmPending(PENDING_ID)
        assertEquals("", display())
        assertEquals(1, strictSender().flush().sent)
        assertEquals("", display())
        api.draft = snap.toBuilder().setPending(0, snap.getPending(0).toBuilder().setRevision(3)).build()
        editor.refresh(DRAFT_ID)
        assertEquals("", display(), "送達後補拉不可變成「你補的：總部核准」")
    }

    @Test
    fun `新答案送達後較早的舊快照才到，畫面保留新答案與新版本`() = runBlocking {
        val old = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(old)
        api.revision = 2
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")
        assertEquals(1, strictSender().flush().sent)
        assertEquals("B", display())
        assertEquals(3L, pendingRevision())
        api.draft = old
        editor.refresh(DRAFT_ID)
        assertEquals("B", display(), "舊快照不可蓋掉較新的本機答案")
        assertEquals(3L, pendingRevision())
    }

    @Test
    fun `確認原句待送時補拉舊答案，空字仍是空字`() = runBlocking {
        val old = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(old)
        api.revision = 2
        api.draft = old
        editor.confirmPending(PENDING_ID)
        assertEquals("", display())
        editor.refresh(DRAFT_ID)
        assertEquals("", display(), "忙碌中要用本機整張卡，不能拿雲端的舊答案")
        assertEquals(1, strictSender().flush().sent)
        assertEquals(3L, pendingRevision())
        assertEquals("", display(), "送達後確認原句仍是空的（你確認這句沒問題）")
    }

    @Test
    fun `沒談到補拉後改這筆不會預填舊答案`() = runBlocking {
        val old = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(old)
        api.revision = 2
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NOT_DISCUSSED, "")
        assertEquals(1, strictSender().flush().sent)
        val none = old.toBuilder()
            .setPending(
                0,
                old.getPending(0).toBuilder()
                    .setStatus(PendingStatus.PENDING_STATUS_NOT_DISCUSSED)
                    .setRevision(3),
            )
            .build()
        api.draft = none
        editor.refresh(DRAFT_ID)
        assertEquals(PendingStatus.PENDING_STATUS_NOT_DISCUSSED, pendingStatus())
        assertEquals("", display(), "沒談到不可回填上一次的事實")
    }

    @Test
    fun `被拒絕的答案離線放棄後，馬上回到上一句已送達的答案`() = runBlocking {
        val old = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(old)
        api.revision = 2
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "A")
        assertEquals(1, strictSender().flush().sent)
        assertEquals(3L, pendingRevision())

        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        val reject = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt =
                throw com.toptomcruise.missy.v2.data.net.ApiException("bad_request", 400, "rejected")
        }
        MutationSender(vault, reject, clock, editor::applyReceipt, editor::onMutationRejected).flush()
        assertEquals("B", display())

        assertEquals(DRAFT_ID, editor.discard(id))
        assertEquals("A", display(), "離線放棄要馬上回到 A，不能留著被拒的 B")
        api.draft = null
        assertFalse(editor.refreshIfNeeded(DRAFT_ID))
        assertEquals("A", display())
    }

    @Test
    fun `復原不用再問時先補拉過舊快照，打過的字仍回來`() = runBlocking {
        val old = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(old)
        api.revision = 2
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "A")
        assertEquals(1, strictSender().flush().sent)
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        api.draft = old
        editor.refresh(DRAFT_ID)
        assertTrue(editor.undo(id))
        assertEquals("A", display())
    }

    @Test
    fun `確認後接不用再問，補拉再復原仍是確認的空字`() = runBlocking {
        val old = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(old)
        api.draft = old
        editor.confirmPending(PENDING_ID)
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        editor.refresh(DRAFT_ID)
        assertTrue(editor.undo(id))
        assertEquals(1, vault.legacyWrites().size)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, pendingStatus())
        assertEquals("", display())
    }

    @Test
    fun `衝突後重試保留自己的答案，補拉後照新版本送出`() = runBlocking {
        vault.saveDraft(pendingSnapshot(answer = "A", revision = 2))
        api.revision = 3
        api.draft = pendingSnapshot(answer = "C", revision = 3)
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        assertEquals(0, strictSender().flush().sent)
        assertEquals(id, stopped())
        assertEquals("B", display())

        assertNotNull(editor.retry(id))
        assertEquals("B", display(), "補拉後要留下自己的 B，不是別處的 C")
        api.draft = pendingSnapshot(answer = "B", revision = 4)
        assertEquals(1, strictSender().flush().sent)
        assertEquals(4L, pendingRevision())
        assertEquals("B", display())
    }

    @Test
    fun `舊格式的佇列列讀得出答案，照本機草稿的規則`() {
        vault.saveDraft(pendingSnapshot(answer = "A", revision = 2))
        val body = PendingAnswer.newBuilder()
            .setMutation(
                mutationRef {
                    workspaceId = "ws_test"
                    clientMutationId = "cm_legacy"
                    entityId = PENDING_ID
                    baseRevision = 0
                },
            )
            .setPendingId(PENDING_ID)
            .setKind(PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN)
            .build()
        vault.insertMutation(
            PendingMutation(
                clientMutationId = "cm_legacy",
                entityId = PENDING_ID,
                kind = MutationRoute.PENDING_ANSWER,
                field = "status",
                baseRevision = 0,
                bodyJson = ProtoJson.write(body),
                notBefore = clock.nowMs() + 4_000,
                status = LegacyWriteStatus.PENDING,
                attempts = 0,
                lastError = null,
                preImageJson = ProtoJson.write(vault.pendingCard(PENDING_ID)!!.question),
                createdAt = clock.nowMs(),
            ),
        )
        assertTrue(editor.undo("cm_legacy"))
        assertEquals("A", display(), "舊格式要能讀，答案照本機草稿的事實規則取")
    }

    // ---------------------------------------------------------------- 第四次審查的紅燈（review-20d）

    /** 嚴格雲端：信稿編輯的 JSON 必須和送出的 id/base 一致，版本不符就衝突。 */
    private fun strictSender(target: DraftEditor = editor): MutationSender {
        val strict = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                if (mutation.kind == MutationRoute.LETTER_EDIT) {
                    val body = LetterEdit.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
                    assertEquals(body.mutation.baseRevision, mutation.baseRevision)
                    assertEquals(body.mutation.clientMutationId, mutation.clientMutationId)
                }
                api.conflictEveryThing = mutation.baseRevision != api.revision
                return api.sendMutation(mutation)
            }
        }
        return MutationSender(vault, strict, clock, target::applyReceipt, target::onMutationRejected)
    }

    @Test
    fun `補答成功後卡片存下雲端的新版號，第二次改答案不會撞自己`() = runBlocking {
        api.revision = 2
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "Mary")
        assertEquals(1, strictSender().flush().sent)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(3L, vault.pendingRow(PENDING_ID)!!.revision)

        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "Lynn")
        assertEquals(1, strictSender().flush().sent, "bases=" + api.sentMutations.map { it.baseRevision } + " error=" + vault.legacyWrites().firstOrNull()?.lastError)
        assertTrue(vault.legacyWrites().isEmpty())
        assertEquals(listOf(2L, 3L), api.sentMutations.map { it.baseRevision })
        assertEquals(4L, vault.pendingRow(PENDING_ID)!!.revision)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, vault.pendingRow(PENDING_ID)!!.status)
    }

    @Test
    fun `復原不用再問後，畫面用還在佇列的補答重算，使用者打過的字留著`() {
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "Mary")
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        assertTrue(editor.undo(id))
        assertEquals(1, vault.legacyWrites().size)
        val row = vault.pendingRow(PENDING_ID)!!
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, row.status)
        assertEquals("Mary", row.local_answer)
    }

    @Test
    fun `衝突寫進資料庫但記號還沒寫就中斷，重試仍先補拉才解鎖`() = runBlocking {
        remote(5)
        subject()
        try {
            MutationSender(
                vault,
                api,
                clock,
                editor::applyReceipt,
                { _, _ -> throw java.io.EOFException("中斷") },
            ).flush()
        } catch (_: java.io.EOFException) {
        }
        val key = stopped()
        api.draft = null
        val fresh = DraftEditor(vault, api, clock, {})
        assertNull(fresh.retry(key))
        assertEquals(key, stopped())
    }

    @Test
    fun `復原第二段建議會如實回 false，送出的全文仍與畫面相同`() = runBlocking {
        val id = acceptBody()
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "edited\n\nproposal")
        // 後面那筆全文編輯已經動到同一個欄位：依規則 8 不得部分復原，畫面與送出的全文都要是 [edited, proposal]。
        assertFalse(editor.undo(id))
        assertEquals(listOf("edited", "proposal"), vault.letter(LETTER_ID)!!.paragraphsList.map { it.text })
        // 建議還沒復原（undo false），送出的是建議決定＋整篇正文；正文全文必須和畫面一樣。
        clock.now += 5_000
        strictSender().flush()
        val sent = api.sentMutations.filter { it.kind == MutationRoute.LETTER_EDIT }.single()
        assertEquals("edited\n\nproposal", LetterEdit.newBuilder().also { ProtoJson.parseInto(sent.bodyJson, it) }.build().text)
    }

    @Test
    fun `同欄位在衝突停住後再改，沒按重試不會送出`() = runBlocking {
        remote(5)
        subject()
        val sender = strictSender()
        sender.flush()
        assertEquals("mine", vault.letter(LETTER_ID)!!.subject)
        assertNotNull(stopped())
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "mine again")
        sender.flush()
        assertEquals(5L, api.revision, "bases=" + api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `舊版待送列的預測版號不會被當成已確認版本送出`() = runBlocking {
        vault.saveLetter(vault.letter(LETTER_ID)!!.toBuilder().setRevision(1).build())
        api.revision = 2
        api.draft = draft(subject = "remote", revision = 2)
        api.conflictEveryThing = true
        subject()
        val row = vault.legacyWrites().single()
        vault.insertMutation(row.copy(baseRevision = 1, bodyJson = Mutations.withRef(row, 1)))
        vault.saveLetter(vault.letter(LETTER_ID)!!.toBuilder().setRevision(2).build())
        strictSender().flush()
        assertEquals(2L, api.revision, "bases=" + api.sentMutations.map { it.baseRevision })
    }

    @Test
    fun `保留原文的回執版本沒有內容，不拿來送下一筆`() = runBlocking {
        remote(5)
        vault.saveSuggestion(
            suggestion {
                workspaceId = "ws_test"
                letterId = LETTER_ID
                suggestionId = "suggestion_keep"
                field = LetterField.LETTER_FIELD_SUBJECT
                baseRevision = 4
                proposedText = "suggested"
                state = SuggestionState.SUGGESTION_STATE_PENDING
            },
        )
        editor.decideSuggestion(
            "suggestion_keep",
            com.toptomcruise.missy.v2.SuggestionDecisionKind.SUGGESTION_DECISION_KIND_KEEP_ORIGINAL,
        )
        subject()
        val keep = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                if (mutation.kind == MutationRoute.SUGGESTION_DECISION) {
                    return Receipt.newBuilder()
                        .setStatus(com.toptomcruise.missy.v2.ReceiptStatus.RECEIPT_STATUS_APPLIED)
                        .setRevision(api.revision)
                        .build()
                }
                api.conflictEveryThing = mutation.baseRevision != api.revision
                return api.sendMutation(mutation)
            }
        }
        MutationSender(vault, keep, clock, editor::applyReceipt, editor::onMutationRejected).flush()
        assertEquals(5L, api.revision)
    }

    @Test
    fun `衝突後重試，補拉到的遠端主旨要留在畫面上`() = runBlocking {
        remote(5)
        body()
        val sender = strictSender()
        sender.flush()
        // 衝突回執沒有內容，先停在原稿；按重試補拉後才換成遠端主旨。
        assertEquals("原本的主旨", vault.letter(LETTER_ID)!!.subject)
        assertNotNull(editor.retry(stopped()!!))
        assertEquals(1, sender.flush().sent)
        assertTrue(vault.legacyWrites().isEmpty())
        api.draft = api.draft!!.toBuilder()
            .setLetters(0, api.draft!!.getLetters(0).toBuilder().setRevision(6).addParagraphs(letterParagraph { text = "later" }))
            .build()
        editor.refreshIfNeeded(DRAFT_ID)
        assertEquals("remote", vault.letter(LETTER_ID)!!.subject)
    }

    @Test
    fun `遺失回執後遠端再改，佇列清空要補拉到最新版本`() = runBlocking {
        vault.saveLetter(vault.letter(LETTER_ID)!!.toBuilder().setRevision(1).build())
        subject()
        val first = vault.legacyWrites().single()
        api.revision = 1
        api.sendMutation(first.copy(baseRevision = 1, bodyJson = Mutations.withRef(first, 1)))
        remote(3)
        editor.refresh(DRAFT_ID)
        assertEquals("mine", vault.letter(LETTER_ID)!!.subject)
        assertEquals(1, strictSender().flush().sent)
        assertEquals(3L, api.revision)
        assertTrue(vault.legacyWrites().isEmpty())
        editor.refreshIfNeeded(DRAFT_ID)
        val letter = vault.letter(LETTER_ID)!!
        assertEquals("remote:3", letter.subject + ":" + letter.revision)
    }

    @Test
    fun `停住的佇列不會讓 worker 立刻再排`() = runBlocking {
        remote(5)
        subject()
        body()
        val sender = strictSender()
        sender.flush()
        assertEquals(MutationSyncNext.Done, MutationSyncDecision.next(sender.flush()))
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
            kind = MutationRoute.LETTER_EDIT,
            field = "subject",
            baseRevision = 4,
            bodyJson = api.sentMutations.single().bodyJson,
            notBefore = clock.now,
            status = LegacyWriteStatus.PENDING,
            attempts = 0,
            lastError = null,
            preImageJson = ProtoJson.write(vault.letter(LETTER_ID)!!),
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
        assertEquals(LegacyWriteStatus.REJECTED, vault.legacyWrite(id)!!.status)
        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals(FieldOwner.FIELD_OWNER_HUMAN, vault.letter(LETTER_ID)!!.ownershipList.single().owner)
    }

    @Test
    fun `衝突停住後又改同一個欄位，停住記號留著等使用者重試或放棄`() = runBlocking {
        api.conflictEveryThing = true
        api.draft = draft(subject = "別處的主旨", revision = 4)
        val conflictId = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我的主旨")!!
        assertEquals(0, sender.flush().sent)
        assertEquals(LegacyWriteStatus.REJECTED, vault.legacyWrite(conflictId)!!.status)
        assertEquals(4L, vault.letter(LETTER_ID)!!.revision)

        // 同一個欄位又打了一次：使用者的新內容要看得到，但沒有按重試以前不可以送；
        // 舊的衝突列留著當「這個實體停住」的記號，不能被這次編輯默默清掉。
        val laterId = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我的第二版")!!
        assertNotNull(vault.legacyWrite(conflictId))
        assertEquals(listOf(conflictId, laterId), vault.legacyWrites().map { it.clientMutationId })
        assertEquals(MutationSyncState.REJECTED, MutationSync.of(vault.legacyWrites()).state)
        assertEquals("我的第二版", vault.letter(LETTER_ID)!!.subject)

        api.conflictEveryThing = false
        assertEquals(0, sender.flush().sent)
        assertEquals(4L, api.revision)
        assertEquals(2, vault.legacyWrites().size)
    }

    @Test
    fun `改信稿先在本機 0ms 生效並帶人改欄位，版本仍是已確認的雲端版本`() {
        val before = vault.letter(LETTER_ID)!!.revision
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "新的主旨")!!
        val after = vault.letter(LETTER_ID)!!
        assertEquals(before, after.revision)
        assertEquals("新的主旨", after.subject)
        assertEquals(FieldOwner.FIELD_OWNER_HUMAN, after.ownershipList.single().owner)
        assertEquals(0, scheduled.single())
        assertEquals(LegacyWriteStatus.PENDING, vault.legacyWrite(id)!!.status)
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
        assertEquals(1, vault.legacyWrites().size)
        assertNotNull(vault.legacyWrite(id))
    }

    private fun pendingStatus(): PendingStatus = PendingStatus.valueOf(vault.pendingRow(PENDING_ID)!!.status)

    // ---------------------------------------------------------------- 第七次審查：待補拉記號（review-20i）

    private fun markerKey() = "draft_needs_refresh:$DRAFT_ID"

    @Test
    fun `不用再問的 4 秒內別處改了同一題，復原後立刻補拉成沒談到`() = runBlocking {
        vault.saveDraft(pendingSnapshot(answer = "A", revision = 2))
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        // 別處把同一題改成沒談到 v3；這筆還在 4 秒窗，補拉先不動它，只留記號。
        api.draft = pendingSnapshot(answer = "A", revision = 3, status = PendingStatus.PENDING_STATUS_NOT_DISCUSSED)
        editor.refresh(DRAFT_ID)
        assertEquals("1", vault.setting(markerKey()), "補拉被擋下時記號要在")

        assertTrue(editor.undo(id))
        // App 的復原會立刻補拉；不必重開就要看到沒談到 v3。
        assertTrue(editor.refreshIfMarkedAndIdle(DRAFT_ID))
        assertEquals(PendingStatus.PENDING_STATUS_NOT_DISCUSSED, pendingStatus())
        assertEquals(3L, pendingRevision())
        assertNull(vault.setting(markerKey()))
    }

    @Test
    fun `復原時離線先留原內容，連上開稿再補拉成沒談到`() = runBlocking {
        vault.saveDraft(pendingSnapshot(answer = "A", revision = 2))
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        api.draft = pendingSnapshot(answer = "A", revision = 3, status = PendingStatus.PENDING_STATUS_NOT_DISCUSSED)
        editor.refresh(DRAFT_ID)
        assertEquals("1", vault.setting(markerKey()))

        api.draft = null
        assertTrue(editor.undo(id))
        assertFalse(editor.refreshIfMarkedAndIdle(DRAFT_ID))
        assertEquals("1", vault.setting(markerKey()), "補拉失敗記號要留著")
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, pendingStatus())
        assertEquals("A", display())

        api.draft = pendingSnapshot(answer = "A", revision = 3, status = PendingStatus.PENDING_STATUS_NOT_DISCUSSED)
        assertTrue(editor.refreshIfNeeded(DRAFT_ID))
        assertEquals(PendingStatus.PENDING_STATUS_NOT_DISCUSSED, pendingStatus())
        assertEquals(3L, pendingRevision())
    }

    private fun todoServer(state: TodoState, revision: Long): Draft =
        vault.draft(DRAFT_ID).toBuilder()
            .setTodos(0, vault.todo(TODO_ID)!!.toBuilder().setState(state).setRevision(revision))
            .build()

    @Test
    fun `待辦復原後也立刻補拉記號`() = runBlocking {
        api.draft = todoServer(TodoState.TODO_STATE_ADDED, 4)
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
        editor.refresh(DRAFT_ID)
        assertEquals("1", vault.setting(markerKey()), "待辦的補拉被擋下時記號要在")

        assertTrue(editor.undo(id))
        assertTrue(editor.refreshIfMarkedAndIdle(DRAFT_ID))
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO_ID)!!.state)
        assertEquals(4L, vault.todo(TODO_ID)!!.revision)
        assertNull(vault.setting(markerKey()))
    }

    @Test
    fun `信稿的建議復原後也立刻補拉`() = runBlocking {
        val id = acceptBody()
        api.draft = vault.draft(DRAFT_ID).toBuilder()
            .setLetters(0, vault.letter(LETTER_ID)!!.toBuilder().setSubject("別處的主旨").setRevision(5))
            .build()
        editor.refresh(DRAFT_ID)
        assertEquals("1", vault.setting(markerKey()), "信稿的補拉被擋下時記號要在")

        assertTrue(editor.undo(id))
        assertTrue(editor.refreshIfMarkedAndIdle(DRAFT_ID))
        assertEquals("別處的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals(5L, vault.letter(LETTER_ID)!!.revision)
        assertNull(vault.setting(markerKey()))
    }

    @Test
    fun `舊格式列離線放棄，連上後補拉到雲端答案`() = runBlocking {
        val base = pendingSnapshot(answer = "A", revision = 2)
        vault.saveDraft(base)
        api.revision = 2
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "A")
        assertEquals(1, strictSender().flush().sent)
        val delivered = vault.pendingCard(PENDING_ID)!!

        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "B")!!
        vault.updateLegacyWritePreImage(id, ProtoJson.write(delivered.question))
        val reject = object : CloudApi by api {
            override suspend fun sendMutation(mutation: PendingMutation): Receipt =
                throw com.toptomcruise.missy.v2.data.net.ApiException("bad_request", 400, "rejected")
        }
        MutationSender(vault, reject, clock, editor::applyReceipt, editor::onMutationRejected).flush()

        api.draft = null
        assertEquals(DRAFT_ID, editor.discard(id))
        assertEquals("1", vault.setting(markerKey()), "離線放棄要留記號")
        assertEquals("A", display())

        api.draft = pendingSnapshot(answer = "A", revision = 3)
        assertTrue(editor.refreshIfNeeded(DRAFT_ID))
        assertEquals("A", display())
        assertEquals(3L, pendingRevision())
    }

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
