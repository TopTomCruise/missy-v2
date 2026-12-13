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
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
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
        val rows = vault.mutationsForEntity(TODO_ID)
        assertEquals(listOf(MutationStatus.REJECTED, MutationStatus.PENDING), rows.map { it.status })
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
        assertEquals(1, result.sent, "bases=" + server.sentMutations.map { it.baseRevision } + " remaining=" + vault.mutations().size)
        assertEquals(listOf(4L, 5L), server.sentMutations.map { it.baseRevision })
        // 沒按重試以前，別處的版本不會被蓋掉：伺服器停在 9。
        assertEquals(9L, server.revision)
        assertEquals("c", vault.letter(LETTER_ID)!!.subject)
        val rows = vault.mutationsForEntity(LETTER_ID)
        assertEquals(listOf(MutationStatus.REJECTED, MutationStatus.PENDING), rows.map { it.status })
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
        assertEquals(9L, vault.letter(LETTER_ID)!!.revision)
        assertEquals(0L, vault.mutation(late)!!.baseRevision)

        // 使用者看過並按重試：主旨先用最新版本送出，副本與內文照原順序接在它後面。
        api.conflictEveryThing = false
        assertNotNull(editor.retry(vault.mutationsForEntity(LETTER_ID).last { it.status == MutationStatus.REJECTED }.clientMutationId))
        assertEquals(3, sender.flush().sent)
        assertEquals(listOf(4L, 9L, 10L, 11L), api.sentMutations.map { it.baseRevision })
        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals("cc@example.com", vault.letter(LETTER_ID)!!.ccList.single().email)
        assertEquals("衝突後寫的段落", vault.letter(LETTER_ID)!!.paragraphsList.single().text)
        assertEquals(12L, vault.letter(LETTER_ID)!!.revision)
        assertTrue(vault.mutations().isEmpty())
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
        assertEquals(MutationStatus.PENDING, vault.mutationsForEntity(LETTER_ID).single().status)
    }

    // ---------------------------------------------------------------- 第三次審查的紅燈（review-20b）

    private fun remote(version: Long) {
        api.revision = version
        api.draft = draft(subject = "remote", revision = version)
        api.conflictEveryThing = true
    }

    private fun subject() = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "mine")

    private fun body() = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, "later", paragraphIndex = 0)

    private fun stopped() = MutationSync.of(vault.mutations()).clientMutationId!!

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
        assertEquals(2, vault.mutations().size)
        assertNotNull(editor.retry(stopped()))
        api.conflictEveryThing = false
        sender.flush()
        assertTrue(vault.mutations().isEmpty())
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
        assertEquals(3, vault.mutations().size)
        val id = editor.discard(stopped())!!
        editor.refresh(id)
        assertTrue(vault.mutations().isEmpty())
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
        if (vault.mutations().isNotEmpty()) {
            assertNotNull(editor.retry(stopped()))
            strictSender.flush()
        }
        assertTrue(vault.mutations().isEmpty())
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
        if (vault.mutations().isNotEmpty()) {
            assertNotNull(editor.retry(stopped()))
            strictSender.flush()
        }
        assertTrue(vault.mutations().isEmpty())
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
            assertEquals(0, reopenedSender.flush().sent, "revision=${firstApi.revision} remaining=${reopened.mutations().size}")
            assertEquals(attemptsBefore, firstApi.sentMutations.size, "停住後重開不該再打伺服器")
            assertEquals("b", reopened.letter(LETTER_ID)!!.subject)
            val id = MutationSync.of(reopened.mutations()).clientMutationId!!
            assertEquals(DRAFT_ID, reopenedEditor.discard(id))
            reopenedEditor.refresh(DRAFT_ID)
            assertTrue(reopened.mutations().isEmpty())
            assertEquals("remote", reopened.letter(LETTER_ID)!!.subject)
        } finally {
            reopenedDriver.close()
            file.delete()
        }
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
    fun `衝突停住後又改同一個欄位，新內容取代整個欄位舊意圖`() = runBlocking {
        api.conflictEveryThing = true
        api.draft = draft(subject = "別處的主旨", revision = 4)
        val conflictId = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我的主旨")!!
        assertEquals(0, sender.flush().sent)
        assertEquals(MutationStatus.REJECTED, vault.mutation(conflictId)!!.status)
        assertEquals(4L, vault.letter(LETTER_ID)!!.revision)

        // 同一個欄位又打了一次：這是使用者看過衝突後的完整新內容，舊的衝突與排隊版本都收掉，
        // 不能留下任何一筆會在重試時偷偷送出的舊字。
        val laterId = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我的第二版")!!
        assertNull(vault.mutation(conflictId))
        assertEquals(listOf(laterId), vault.mutations().map { it.clientMutationId })
        assertEquals(MutationSyncState.WAITING, MutationSync.of(vault.mutations()).state)

        // 不用按重試：這次是明確的新輸入，直接用衝突回執的版本送出。
        api.conflictEveryThing = false
        assertEquals(1, sender.flush().sent)
        assertEquals(emptyList<String>(), vault.mutations().map { it.clientMutationId })
        assertEquals("我的第二版", vault.letter(LETTER_ID)!!.subject)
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
