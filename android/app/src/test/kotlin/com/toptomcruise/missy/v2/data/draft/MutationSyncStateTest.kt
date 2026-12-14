package com.toptomcruise.missy.v2.data.draft

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FieldOwner
import com.toptomcruise.missy.v2.LetterField
import com.toptomcruise.missy.v2.LetterParagraph
import com.toptomcruise.missy.v2.LetterChannel
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.state.MutationSync
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import com.toptomcruise.missy.v2.data.state.MutationSyncUi
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.fieldOwnership
import com.toptomcruise.missy.v2.letter
import com.toptomcruise.missy.v2.letterParagraph
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * B：每筆修改的同步狀態。被拒絕要留著輸入與 preimage、不自動重送；
 * 等待中與被拒絕的項目不被較舊的回應蓋掉；上游失敗用退避；重開 App 後狀態還在。
 */
class MutationSyncStateTest {
    private lateinit var vault: Vault
    private lateinit var clock: FixedClock
    private lateinit var cloud: ReferenceCloud
    private lateinit var editor: DraftEditor
    private lateinit var sender: MutationSender
    private var counter = 0

    @BeforeEach
    fun setUp() {
        clock = FixedClock()
        vault = testVault(clock)
        cloud = ReferenceCloud(draftId = DRAFT_ID, pendingId = PENDING_ID, letterId = LETTER_ID)
        // 種子草稿的這一題在伺服器上是第 2 版。
        cloud.pendingRevision = 2
        cloud.todoId = TODO_ID
        cloud.todoRevision = 3
        cloud.todoText = "整理 POS 欄位對照表"
        counter = 0
        editor = DraftEditor(vault, cloud, clock, {}, timezone = { "Asia/Taipei" }) { "cm_sync_${counter++}" }
        sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
        )
        vault.saveDraft(draftOf(subject = "原本的主旨", letterRevision = 4, human = false))
    }

    @Test
    fun `400 被拒絕：輸入與 preimage 留著，不自動重送`() = runBlocking {
        cloud.rejectNext = true
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部財務長核准")!!
        val result = sender.flush()

        assertEquals(0, result.sent)
        assertEquals(0, result.pending)
        assertFalse(result.retryWithBackoff)
        val rejected = vault.mutation(id)!!
        assertEquals(MutationStatus.REJECTED, rejected.status)
        assertEquals("bad_request", rejected.lastError)
        assertTrue(rejected.preImageJson.isNotEmpty())
        assertEquals("總部財務長核准", vault.pendingRow(PENDING_ID)!!.local_answer)
        // 版本對回伺服器知道的版本，下一次重送不會又用過舊的 base_revision。
        assertEquals(2, vault.pendingRow(PENDING_ID)!!.revision)

        // 不再自動重送：再 flush 一次也不會打伺服器。
        val before = cloud.attempts.size
        sender.flush()
        assertEquals(before, cloud.attempts.size)
        val sync = MutationSync.of(vault.mutations())
        assertEquals(MutationSyncState.REJECTED, sync.state)
        assertEquals(MutationRejection.INVALID_INPUT, sync.rejection)
    }

    @Test
    fun `被拒絕後按不用再問又復原，拒絕與輸入都回來；過了 4 秒才真的取代`() = runBlocking {
        cloud.rejectNext = true
        val rejected = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部財務長核准")!!
        sender.flush()

        val undone = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
        assertEquals(MutationSyncState.WAITING, MutationSync.of(vault.mutationsForEntity(PENDING_ID)).state)
        assertTrue(editor.undo(undone))
        val back = MutationSync.of(vault.mutationsForEntity(PENDING_ID))
        assertEquals(MutationSyncState.REJECTED, back.state)
        assertEquals(rejected, back.clientMutationId)
        assertEquals("總部財務長核准", vault.pendingRow(PENDING_ID)!!.local_answer)

        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")
        clock.now += UndoWindow.WINDOW_MS
        assertEquals(1, sender.flush().sent)
        assertEquals(0, vault.mutations().size)
    }

    @Test
    fun `稍後的 4 秒內又回覆：照順序送，兩個都生效，不會被誤判成版本衝突`() = runBlocking {
        val snoozed = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)!!
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週一")
        assertEquals(0, sender.flush().sent)
        // 後面已經接了新動作，前一個就不能單獨抽掉。
        assertFalse(editor.undo(snoozed))
        clock.now += UndoWindow.WINDOW_MS
        assertEquals(2, sender.flush().sent)
        assertEquals(MutationSyncState.SYNCED, MutationSync.of(vault.mutationsForEntity(TODO_ID)).state)
    }

    @Test
    fun `版本衝突：留著，標成被拒絕並附衝突類別`() = runBlocking {
        val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部財務長核准")!!
        // 別人先把這一題推進到 5。
        cloud.pendingRevision = 5
        val result = sender.flush()

        assertEquals(0, result.sent)
        assertEquals(MutationStatus.REJECTED, vault.mutation(id)!!.status)
        assertEquals(MutationRejection.CODE_CONFLICT, vault.mutation(id)!!.lastError)
        assertEquals("總部財務長核准", vault.pendingRow(PENDING_ID)!!.local_answer)
        // 回執留著，但版號沒有內容不可以先動；按重試補拉成功後才會變成第 5 版。
        assertEquals(5, vault.receipt(id)!!.revision)
        assertEquals(2, vault.pendingRow(PENDING_ID)!!.revision)
        val sync = MutationSync.of(vault.mutations())
        assertEquals(MutationSyncState.REJECTED, sync.state)
        assertEquals(MutationRejection.VERSION_CONFLICT, sync.rejection)
        assertEquals(id, sync.clientMutationId)
    }

    @Test
    fun `用新內容再送一次：新的 id、最新版本、原本被拒絕的內容`() = runBlocking {
        cloud.rejectNext = true
        val rejectedId = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "被拒絕的內容")!!
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutation(rejectedId)!!.status)

        val retried = editor.retry(rejectedId)!!
        assertTrue(retried != rejectedId)
        assertNull(vault.mutation(rejectedId))
        assertEquals(MutationStatus.PENDING, vault.mutation(retried)!!.status)
        // 佇列不存預測版號：送出時才填目前已確認的版本。
        assertEquals(0, vault.mutation(retried)!!.baseRevision)

        val result = sender.flush()
        assertEquals(1, result.sent)
        assertEquals(2, cloud.attempts.last().baseRevision)
        assertEquals("被拒絕的內容", cloud.facts[PENDING_ID])
        assertEquals(MutationSyncState.SYNCED, MutationSync.of(vault.mutations()).state)
    }

    @Test
    fun `被拒絕後使用者又改一次：新內容取代舊的拒絕，送達最後一次輸入`() = runBlocking {
        cloud.rejectNext = true
        val rejectedId = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第一版內容")!!
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutation(rejectedId)!!.status)

        val newer = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第二版內容")!!
        // 同一個意圖的新編輯取代過期的拒絕，使用者不必再處理那一筆。
        assertNull(vault.mutation(rejectedId))
        assertEquals(0, vault.mutation(newer)!!.baseRevision)

        val result = sender.flush()
        assertEquals(1, result.sent)
        assertEquals(2, cloud.attempts.last().baseRevision)
        assertEquals("第二版內容", cloud.facts[PENDING_ID])
        assertEquals(MutationSyncState.SYNCED, MutationSync.of(vault.mutations()).state)
    }

    @Test
    fun `放棄回到雲端版本，佇列清空`() = runBlocking {
        cloud.rejectNext = true
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我亂改的主旨")!!
        assertEquals("我亂改的主旨", vault.letter(LETTER_ID)!!.subject)
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutation(id)!!.status)

        assertEquals(DRAFT_ID, editor.discard(id))
        assertEquals("原本的主旨", vault.letter(LETTER_ID)!!.subject)
        assertTrue(vault.mutations().isEmpty())
        assertNull(editor.discard(id))
    }

    @Test
    fun `同一題離線改兩次，最後一次的內容送達雲端`() = runBlocking {
        val first = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第一版")!!
        val second = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第二版")!!
        assertEquals(0, vault.mutation(first)!!.baseRevision)
        assertEquals(0, vault.mutation(second)!!.baseRevision)

        assertEquals(2, sender.flush().sent)
        assertEquals(listOf(2L, 3L), cloud.attempts.map { it.baseRevision })
        assertEquals("第二版", cloud.facts[PENDING_ID])
        assertEquals(4, cloud.pendingRevision)
    }

    @Test
    fun `送出順序是輸入順序：id 是亂數、時鐘同一毫秒或被往回校正都一樣`() = runBlocking {
        for (clockStepMs in listOf(0L, -60_000L)) {
            setUp()
            var descending = 9
            editor = DraftEditor(vault, cloud, clock, {}) { "cm_random_${descending--}" }
            editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第一次")
            editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前")
            clock.now += clockStepMs
            editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "第二次")
            editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週一前")

            val replies = vault.mutationsForEntity(TODO_ID)
            assertEquals("下週一前", MutationSync.of(replies).replyText, "畫面拿到最後一次回覆：時鐘差 $clockStepMs")
            clock.now += 120_000
            sender.flush()
            assertEquals("第二次", cloud.facts.values.single(), "雲端留下最後一次輸入：時鐘差 $clockStepMs")
            assertTrue(vault.mutationsForEntity(PENDING_ID).isEmpty(), "不會自己撞版本：時鐘差 $clockStepMs")
        }
    }

    @Test
    fun `回應遺失後重送只有一筆事實`() = runBlocking {
        cloud.loseNextResponse = true
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部財務長核准")!!
        val first = sender.flush()
        assertTrue(first.retryWithBackoff)
        assertEquals(1, first.pending)
        assertEquals(mapOf(PENDING_ID to "總部財務長核准"), cloud.facts)

        val again = sender.flush()
        assertEquals(1, again.sent)
        assertEquals(0, again.pending)
        assertEquals(mapOf(PENDING_ID to "總部財務長核准"), cloud.facts)
        assertEquals(3, cloud.pendingRevision)
    }

    @Test
    fun `上游失敗時 worker 交給 WorkManager 退避，不立刻重排自己`() {
        assertEquals(
            MutationSyncNext.Backoff,
            MutationSyncDecision.next(FlushResult(sent = 0, pending = 1, earliestDueInMs = 0, retryWithBackoff = true)),
        )
        // 只有 4 秒復原窗沒過：照剩餘時間排下一次。
        assertEquals(
            MutationSyncNext.Schedule(3_000),
            MutationSyncDecision.next(FlushResult(sent = 0, pending = 1, earliestDueInMs = 3_000)),
        )
        assertEquals(MutationSyncNext.Done, MutationSyncDecision.next(FlushResult(sent = 1, pending = 0, earliestDueInMs = null)))
    }

    @Test
    fun `信稿照畫面內容存回，段落與待查引用都不變`() {
        val paragraphs = listOf("林經理您好" to "", "預算等總經理確認" to PENDING_ID, "王小明\n業務部" to "")
            .map { (text, pending) -> LetterParagraph.newBuilder().setText(text).setPendingId(pending).build() }
        vault.saveLetter(vault.letter(LETTER_ID)!!.toBuilder().clearParagraphs().addAllParagraphs(paragraphs).build())
        repeat(2) {
            val shown = vault.letter(LETTER_ID)!!.paragraphsList.joinToString("\n\n") { it.text }
            editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_BODY, shown)
            assertEquals(paragraphs, vault.letter(LETTER_ID)!!.paragraphsList)
        }
    }

    @Test
    fun `重新讀取草稿不蓋掉等待中的項目`() = runBlocking {
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "我補的答案")
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)

        // 伺服器回一份舊回應（主旨、待查、待辦都還是原本的）。
        editor.refresh(DRAFT_ID)

        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals("我補的答案", vault.pendingRow(PENDING_ID)!!.local_answer)
        assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, vault.pendingRow(PENDING_ID)!!.status)
        assertEquals(TodoState.TODO_STATE_DISMISSED, vault.todo(TODO_ID)!!.state)
        for (entity in listOf(LETTER_ID, PENDING_ID, TODO_ID)) {
            assertEquals(MutationSyncState.WAITING, MutationSync.of(vault.mutationsForEntity(entity)).state, entity)
        }
    }

    @Test
    fun `被拒絕的項目不被較新的雲端版本蓋掉`() = runBlocking {
        cloud.rejectNext = true
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")!!
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutation(id)!!.status)

        // 雲端已推進到別的版本，而且主旨是別人（人）改的。
        cloud.fallback.draft = draftOf(subject = "別人的新主旨", letterRevision = 12, human = true)
        editor.refresh(DRAFT_ID)

        assertEquals("我改的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals(MutationSyncState.REJECTED, MutationSync.of(vault.mutationsForEntity(LETTER_ID)).state)
    }

    @Test
    fun `重開 App 後被拒絕與等待中的狀態都還在`() {
        val file = Files.createTempDirectory("missy-sync").resolve("missy.db").toFile()
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        val first = Vault(MissyDatabase(driver), clock)
        val firstCloud = ReferenceCloud()
        var localCounter = 0
        val firstEditor = DraftEditor(first, firstCloud, clock, {}) { "cm_restart_${localCounter++}" }
        val firstSender = MutationSender(
            vault = first,
            api = firstCloud,
            clock = clock,
            onReceipt = { mutation, receipt -> firstEditor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> firstEditor.onMutationRejected(mutation, serverRevision) },
        )
        first.saveDraft(draftOf(subject = "原本的主旨", letterRevision = 4, human = false))
        firstCloud.rejectNext = true
        val rejectedId = firstEditor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "重開前的內容")!!
        runBlocking { firstSender.flush() }
        firstEditor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "等待中的主旨")
        driver.close()

        // 重開：同一份 SQLite 檔、新的 Vault 與佇列。
        val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        val reopened = Vault(MissyDatabase(reopenedDriver), clock)
        val rejected = reopened.mutation(rejectedId)!!
        assertEquals(MutationStatus.REJECTED, rejected.status)
        assertEquals("重開前的內容", reopened.pendingRow(PENDING_ID)!!.local_answer)
        assertEquals(MutationSyncState.REJECTED, MutationSync.of(reopened.mutationsForEntity(PENDING_ID)).state)
        assertEquals(MutationSyncState.WAITING, MutationSync.of(reopened.mutationsForEntity(LETTER_ID)).state)
        assertEquals("等待中的主旨", reopened.letter(LETTER_ID)!!.subject)
        // preimage 也還在：放棄時要能回到雲端那一版。
        val waiting = reopened.mutationsForEntity(LETTER_ID).single()
        val preimage = com.toptomcruise.missy.v2.Letter.newBuilder()
            .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(waiting.preImageJson, it) }
            .build()
        assertEquals("原本的主旨", preimage.subject)
        reopenedDriver.close()
    }

    @Test
    fun `同步狀態三態：已同步、等待、被拒絕`() {
        assertEquals(MutationSyncUi(MutationSyncState.SYNCED), MutationSync.of(emptyList()))
        val waiting = mutation(id = "cm_1", status = MutationStatus.PENDING, createdAt = 1)
        assertEquals(MutationSyncState.WAITING, MutationSync.of(listOf(waiting)).state)
        val rejected = mutation(id = "cm_2", status = MutationStatus.REJECTED, createdAt = 2, error = "conflict")
        val sync = MutationSync.of(listOf(waiting, rejected))
        assertEquals(MutationSyncState.REJECTED, sync.state)
        assertEquals("cm_2", sync.clientMutationId)
        assertEquals(MutationRejection.VERSION_CONFLICT, sync.rejection)
    }

    @Test
    fun `回覆原文在等待與被拒絕時都看得到`() = runBlocking {
        // 伺服器明確拒絕：原文要留在畫面，使用者才不用重打。
        cloud.rejectNext = true
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前")
        sender.flush()
        val rejected = MutationSync.of(vault.mutationsForEntity(TODO_ID))
        assertEquals(MutationSyncState.REJECTED, rejected.state)
        assertEquals("這週五前", rejected.replyText)

        // 使用者再回一次；上游 5xx（等待同步），原文同樣看得到。
        clock.now += 1_000
        cloud.failNext = com.toptomcruise.missy.v2.data.net.ApiException("upstream_unavailable", 502, "上游掛了")
        val retriedId = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "下週一前")!!
        assertEquals(0, sender.flush().sent)
        assertEquals(MutationStatus.PENDING, vault.mutation(retriedId)!!.status)
        val waiting = MutationSync.of(vault.mutationsForEntity(TODO_ID))
        assertEquals(MutationSyncState.WAITING, waiting.state)
        assertEquals("下週一前", waiting.replyText)
    }

    @Test
    fun `被拒絕的改期原文，不會被後來的稍後成功清掉`() = runBlocking {
        cloud.rejectNext = true
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前")
        sender.flush()
        assertEquals(MutationSyncState.REJECTED, MutationSync.of(vault.mutationsForEntity(TODO_ID)).state)
        assertEquals("這週五前", MutationSync.of(vault.mutationsForEntity(TODO_ID)).replyText)

        // 稍後是另一個意圖；它成功送達只代表狀態同步，不取代還沒處理的期限回覆。
        clock.now += 1_000
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, clock.now + 60_000)
        clock.now += 5_000
        assertEquals(1, sender.flush().sent)
        assertEquals("這週五前", MutationSync.of(vault.mutationsForEntity(TODO_ID)).replyText)
    }

    @Test
    fun `額度用完是被拒絕的一種可顯示原因`() {
        assertEquals(MutationRejection.QUOTA, MutationRejection.of("quota_exceeded"))
    }

    @Test
    fun `待辦被拒絕後可以先重送再成功`() = runBlocking {
        cloud.rejectNext = true
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)!!
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutation(id)!!.status)
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO_ID)!!.state)

        val retried = editor.retry(id)!!
        assertEquals(MutationStatus.PENDING, vault.mutation(retried)!!.status)
        assertEquals(0, sender.flush().pending)
        assertTrue(vault.mutations().isEmpty())
    }

    @Test
    fun `回覆帶上按下的時間與裝置時區（離線補送也以按下時間算）`() = runBlocking {
        clock.now = 1_700_000_123_000L
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前")!!
        val body = com.toptomcruise.missy.v2.TodoAction.newBuilder()
            .also { com.toptomcruise.missy.v2.data.net.ProtoJson.parseInto(vault.mutation(id)!!.bodyJson, it) }
            .build()
        assertEquals(1_700_000_123_000L, body.repliedAt.toEpochMs())
        assertEquals("Asia/Taipei", body.timezone)
        // 回覆不進 4 秒復原窗：按下去就送，不能 undo 掉。
        assertEquals(clock.now, vault.mutation(id)!!.notBefore)
        assertFalse(editor.undo(id))
    }

    @Test
    fun `回覆成功後補拉草稿，新期限才會出現`() = runBlocking {
        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前")!!
        sender.flush()
        assertNull(vault.mutation(id))
        assertEquals("2026-12-14", vault.todo(TODO_ID)!!.due.dueDate)
        assertEquals(
            com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY,
            vault.todo(TODO_ID)!!.due.source,
        )
        assertEquals(4, vault.todo(TODO_ID)!!.revision)
    }

    @Test
    fun `回覆成功但補拉斷線，重開後同 id 補拉，期限只生效一次`() = runBlocking {
        var failNextFetch = true
        // 回執成功、但補拉失敗（斷線）：那一列留著，重開後同 id 重送會拿回同一張回執再補拉。
        val broken = object : CloudApi by cloud {
            override suspend fun getDraft(draftId: String): Draft {
                if (failNextFetch) {
                    failNextFetch = false
                    throw com.toptomcruise.missy.v2.data.net.ApiException.network(java.io.IOException("斷線"))
                }
                return cloud.getDraft(draftId)
            }
        }
        val editorWithBrokenFetch = DraftEditor(vault, broken, clock, {}, timezone = { "Asia/Taipei" }) { "cm_broken_${counter++}" }
        val senderWithBrokenFetch = MutationSender(
            vault = vault,
            api = broken,
            clock = clock,
            onReceipt = { m, r -> editorWithBrokenFetch.applyReceipt(m, r) },
            onRejected = { m, beside -> editorWithBrokenFetch.onMutationRejected(m, beside) },
            onUnknown = { m -> editorWithBrokenFetch.onUnknown(m) },
        )
        editorWithBrokenFetch.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "這週五前")
        senderWithBrokenFetch.flush()
        assertEquals(1, vault.mutations().count { it.status == MutationStatus.PENDING })
        assertEquals("", vault.todo(TODO_ID)!!.due.dueDate)
        assertEquals(4, cloud.todoRevision)

        // 重開（同一份 SQLite、新的 editor/sender）後，同 id 重送回同一張回執，補拉成功才刪列。
        val recoveredEditor = DraftEditor(vault, cloud, clock, {}, timezone = { "Asia/Taipei" }) { "cm_recovered_${counter++}" }
        val recoveredSender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { m, r -> recoveredEditor.applyReceipt(m, r) },
            onRejected = { m, beside -> recoveredEditor.onMutationRejected(m, beside) },
            onUnknown = { m -> recoveredEditor.onUnknown(m) },
        )
        recoveredSender.flush()
        assertTrue(vault.mutations().isEmpty())
        assertEquals("2026-12-14", vault.todo(TODO_ID)!!.due.dueDate)
        // 同一個 id 重放回同一張回執：期限只往前一次。
        assertEquals(4, cloud.todoRevision)
    }

    @Test
    fun `5xx 只擋同一個實體，其他實體照送；斷網才整批停`() = runBlocking {
        editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "總部財務長核准")
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")
        cloud.failEntity = PENDING_ID
        val first = sender.flush()
        // 待查那一筆 5xx：留著等退避，但信稿那一筆照樣送出去。
        assertEquals(1, first.sent)
        assertEquals(1, first.pending)
        assertTrue(first.retryWithBackoff)
        assertEquals(1, vault.mutationsForEntity(PENDING_ID).count { it.status == MutationStatus.PENDING })
        assertTrue(vault.mutationsForEntity(LETTER_ID).isEmpty())

        // 斷網：整個批次停下來，不一個一個打。
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "第二次改")
        cloud.failEntity = PENDING_ID
        cloud.failOnce = com.toptomcruise.missy.v2.data.net.ApiException.network(java.io.IOException("沒有網路"))
        val before = cloud.attempts.count { it.entityId == PENDING_ID }
        val letterBefore = cloud.attempts.count { it.entityId == LETTER_ID }
        val offline = sender.flush()
        assertEquals(0, offline.sent)
        assertTrue(offline.retryWithBackoff)
        // 只打了那一個實體一次就整批停：信稿那次連送都沒送。
        assertEquals(before + 1, cloud.attempts.count { it.entityId == PENDING_ID })
        assertEquals(letterBefore, cloud.attempts.count { it.entityId == LETTER_ID })
    }

    @Test
    fun `衝突後放棄：preimage 用它自己的版本，下一次編輯會再衝突而不是蓋掉別人`() = runBlocking {
        val id = editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我改的主旨")!!
        // 雲端已被別人（人）改成第 12 版：這次變更被判衝突。
        cloud.fallback.draft = draftOf(subject = "別人的新主旨", letterRevision = 12, human = true)
        cloud.fallback.conflictEveryThing = true
        cloud.fallback.revision = 12
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutation(id)!!.status)

        assertEquals(DRAFT_ID, editor.discard(id))
        // 回到 preimage：主旨是原本的，版本是 preimage 自己的第 4 版（不是伺服器的 12）。
        assertEquals("原本的主旨", vault.letter(LETTER_ID)!!.subject)
        assertEquals(4, vault.letter(LETTER_ID)!!.revision)

        // 放棄後補拉失敗或還沒拉到：下一次編輯用第 4 版為基礎，雲端會判衝突，不會靜默覆蓋別人的字。
        editor.editLetterField(LETTER_ID, LetterField.LETTER_FIELD_SUBJECT, "我又改")
        sender.flush()
        assertEquals(MutationStatus.REJECTED, vault.mutationsForEntity(LETTER_ID).single().status)
        assertEquals(MutationRejection.VERSION_CONFLICT, MutationRejection.of(vault.mutationsForEntity(LETTER_ID).single().lastError))
    }

    private fun mutation(id: String, status: MutationStatus, createdAt: Long, error: String? = null) = PendingMutation(
        clientMutationId = id,
        entityId = PENDING_ID,
        kind = MutationKind.PENDING_ANSWER,
        field = "status",
        baseRevision = 2,
        bodyJson = "{}",
        notBefore = 0,
        status = status,
        attempts = 1,
        lastError = error,
        preImageJson = "{}",
        createdAt = createdAt,
    )

    private fun draftOf(subject: String, letterRevision: Long, human: Boolean): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(DRAFT_ID)
        .setRecordingId("rec_test")
        .setRevision(1)
        .addLetters(
            letter {
                workspaceId = "ws_test"
                letterId = LETTER_ID
                draftId = DRAFT_ID
                channel = LetterChannel.LETTER_CHANNEL_EMAIL
                this.revision = letterRevision
                this.subject = subject
                paragraphs.add(letterParagraph { text = "林經理您好：" })
                if (human) {
                    ownership.add(
                        fieldOwnership {
                            field = LetterField.LETTER_FIELD_SUBJECT
                            owner = FieldOwner.FIELD_OWNER_HUMAN
                            this.revision = letterRevision
                        },
                    )
                }
            },
        )
        .addPending(
            pendingQuestion {
                workspaceId = "ws_test"
                pendingId = PENDING_ID
                draftId = DRAFT_ID
                reason = "沒有提到是誰"
                status = PendingStatus.PENDING_STATUS_OPEN
                revision = 2
                questionKey = "budget_owner"
            },
        )
        .addTodos(
            todoCard {
                workspaceId = "ws_test"
                todoId = TODO_ID
                draftId = DRAFT_ID
                text = "整理 POS 欄位對照表"
                state = TodoState.TODO_STATE_SUGGESTED
                revision = 3
            },
        )
        .build()

    private companion object {
        const val DRAFT_ID = "draft_sync"
        const val LETTER_ID = "letter_sync"
        const val TODO_ID = "todo_sync"
        const val PENDING_ID = "pending_sync"
    }
}
