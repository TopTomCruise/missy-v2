package com.toptomcruise.missy.v2.data

import com.toptomcruise.missy.v2.data.draft.LegacyWrite
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.discard
import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.data.answerPending
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.PendingAnswer
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.ConfirmableStatement
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRoute
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.LegacyWriteStatus
import com.toptomcruise.missy.v2.data.draft.Mutations
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiClient
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.DeviceIdProvider
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.net.TokenProvider
import com.toptomcruise.missy.v2.data.state.MutationSync
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.ProcessOutcome
import com.toptomcruise.missy.v2.data.upload.SegmentUploader
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import com.toptomcruise.missy.v2.transcriptSegment
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID

/**
 * D：跨端整合測試（真的是 ApiClient ＋ Vault ＋ LegacyWriteDrain，對本機 Worker 跑 HTTP）。
 *
 * 預設略過。先啟動本機 Worker（假的 STT／LLM、自編測試密鑰、跑 8797）：
 *
 * ```
 * cd cloud && npm run dev:integration
 * ```
 *
 * 再帶位址跑這一個測試：
 *
 * ```
 * android\gradlew.bat -p android :app:testDebugUnitTest --tests "*LocalCloudIntegrationTest*" -Dmissy.localCloudUrl=http://localhost:8797
 * ```
 *
 * （也可以設環境變數 MISSY_LOCAL_CLOUD_URL；8787 是本機開發用，不要指過去。）
 *
 * 每個測試名開頭的 `it-...` 是穩定 id：scripts/check-integration-report.mjs 只認 id 判讀
 * （後面的顯示名稱可以改）。新增必要情境就給一個新 id，並加進那份清單（票 #148）。
 */
class LocalCloudIntegrationTest {
    @BeforeEach
    fun requireLocalWorker() {
        assumeTrue(!BASE_URL.isNullOrBlank()) {
            "跨端整合測試預設略過：先 cd cloud && npm run dev:integration，再帶 -Dmissy.localCloudUrl=http://localhost:8797"
        }
    }

    @Test
    fun `it-confirm-fact · 確認一句後雲端事實等於那一句，重開 Vault 仍在`() {
        val session = newSession()
        try {
            val budget = session.pendingByKey("budget_owner")
            val statement = ConfirmableStatement.of(session.draft, budget.pendingId)
            assertNotNull(statement, "假 LLM 的預算題有具來源依據的摘要重點")
            // 另外兩題沒有可確認的陳述：畫面不該自己推。
            assertNull(ConfirmableStatement.of(session.draft, session.pendingByKey("quant_target").pendingId))
            assertNull(ConfirmableStatement.of(session.draft, session.pendingByKey("decision_process").pendingId))

            val id = session.editor.confirmPending(budget.pendingId)
            assertNotNull(id)
            // 送出去的內容就是資料層給畫面的那一句（這一筆還在等復原）。
            assertEquals(statement, session.editor.onlinePendingAnswer(id!!)!!.text)
            session.clock.now += UndoWindow.WINDOW_MS
            val result = runBlocking { session.editor.flushOnlineDecisions() }
            assertEquals(listOf(id), result.applied)
            assertTrue(session.vault.legacyWrites().isEmpty(), "連網送出不吃離線佇列")

            // 回執之後補拉（MissyRepository.flushOnlineDecisions 的收尾）：卡片跟著雲端那一版。
            result.refreshDraftIds.forEach(session.editor::markRefreshNeeded)
            runBlocking { session.editor.refreshPendingDrafts() }

            val expected = statement!!
            assertEquals(listOf(budget.pendingId to expected), session.serverFacts())
            assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, session.serverPending(budget.pendingId).status)

            // 重建 Vault 連線（App 重開）：本機答案與狀態都還在。
            val (reopened, driver) = session.reopen()
            try {
                // 確認無誤沒有打的字，本機答案留空；狀態與雲端事實才是事實的來源。
                assertEquals("", reopened.pendingRow(budget.pendingId)!!.local_answer)
                assertEquals(PendingStatus.PENDING_STATUS_ANSWERED.name, reopened.pendingRow(budget.pendingId)!!.status)
            } finally {
                driver.close()
            }
            assertEquals(listOf(budget.pendingId to expected), session.serverFacts())
        } finally {
            session.close()
        }
    }
    @Test
    fun `it-blank-rejected · 空白被擋：本機不收空白文字，伺服器也拒絕空白事實`() {
        val session = newSession()
        try {
            val budget = session.pendingByKey("budget_owner")
            // 空白文字本機就不收：連一筆動作都不排，卡片留在開放。
            assertNull(session.editor.answerPending(budget.pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, "   "))
            assertNull(session.editor.onlinePendingAnswerFor(budget.pendingId))
            assertTrue(session.vault.legacyWrites().isEmpty())
            assertEquals(PendingStatus.PENDING_STATUS_OPEN.name, session.vault.pendingRow(budget.pendingId)!!.status)

            // 繞過手機直接打伺服器：空白 CONFIRM 是 400，也不會留下事實。
            val blank = Mutations.pendingAnswer(
                Mutations.ref(session.workspace, "cm_it_blank_${session.suffix}", budget.pendingId, budget.revision),
                budget.pendingId,
                PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM,
                "",
            )
            val refused = runCatching {
                runBlocking { session.api.sendMutation(session.pendingMutation(budget.pendingId, blank, budget.revision)) }
            }.exceptionOrNull()
            assertTrue(refused is ApiException, "伺服器要明確拒絕空白事實")
            refused as ApiException
            assertEquals(400, refused.status)
            assertEquals("bad_request", refused.code)
            assertTrue(session.serverFacts().isEmpty())
        } finally {
            session.close()
        }
    }
    @Test
    fun `it-resend-dedupe · 同一筆回應遺失後重送只有一筆事實`() {
        // 第一個請求其實已經在伺服器套用，只是回應在回來的路上掉了：手機只看到失聯、動作停在等重試。
        var dropsLeft = 1
        val session = newSession { real ->
            object : CloudApi by real {
                override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                    val receipt = real.sendMutation(mutation)
                    if (dropsLeft > 0) {
                        dropsLeft -= 1
                        throw ApiException.network(IOException("回應在回來的路上遺失"))
                    }
                    return receipt
                }
            }
        }
        try {
            val target = session.pendingByKey("decision_process")
            val text = "由資訊部副總簽核"
            val id = session.editor.answerPending(target.pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, text)!!
            session.clock.now += UndoWindow.WINDOW_MS

            // 手機沒拿到回執：動作停在等重試（不是假裝沒發生），打的字還在。
            val lost = runBlocking { session.editor.flushOnlineDecisions() }
            assertTrue(lost.applied.isEmpty())
            val stopped = session.editor.onlinePendingAnswer(id)!!
            assertEquals(OnlineActionPhase.FAILED, stopped.phase)
            assertEquals(text, stopped.answer, "打的字還在，可以再送一次")
            // 伺服器其實已經套用了。
            assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, session.serverPending(target.pendingId).status)

            // 重送同一個 client_mutation_id：伺服器回同一張回執，版本不再前進，事實只有一筆。
            assertTrue(runBlocking { session.editor.retryOnlinePendingAnswer(id) }, "同一個 id 重送拿回那一張回執")
            assertNull(session.editor.onlinePendingAnswer(id))
            assertTrue(session.vault.legacyWrites().isEmpty(), "連網送出不吃離線佇列")
            assertEquals(listOf(target.pendingId to text), session.serverFacts().filter { it.first == target.pendingId })
            assertEquals(target.revision + 1, session.serverPending(target.pendingId).revision)
        } finally {
            session.close()
        }
    }
    @Test
    fun `it-conflict-retry · 衝突後輸入還在，重送用最新版本送達`() {
        val session = newSession()
        try {
            val target = session.pendingByKey("decision_process")
            val mine = "我補的內容"
            val id = session.editor.answerPending(target.pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, mine)!!

            // 另一支手機先用同一版本補了這題。
            val theirs = Mutations.pendingAnswer(
                Mutations.ref(session.workspace, "cm_it_other_${session.suffix}", target.pendingId, target.revision),
                target.pendingId,
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                "別人先補的",
            )
            val other = runBlocking {
                session.api.sendMutation(session.pendingMutation(target.pendingId, theirs, target.revision))
            }
            assertEquals(ReceiptStatus.RECEIPT_STATUS_APPLIED, other.status)

            // 手機送出 → 版本衝突：動作停住不自動重送，使用者打的字還在這一筆上。
            session.clock.now += UndoWindow.WINDOW_MS
            val lost = runBlocking { session.editor.flushOnlineDecisions() }
            assertTrue(lost.applied.isEmpty())
            val stopped = session.editor.onlinePendingAnswer(id)!!
            assertEquals(OnlineActionPhase.FAILED, stopped.phase)
            assertEquals(MutationRejection.VERSION_CONFLICT, stopped.rejection)
            assertEquals(mine, stopped.answer, "使用者打的字要留著才有東西可以再送")

            // 衝突要回去對一次雲端：本機卡片換成雲端那一版，版號跟著前進。
            lost.refreshDraftIds.forEach(session.editor::markRefreshNeeded)
            assertTrue(runBlocking { session.editor.refreshPendingDrafts() })
            assertEquals(target.revision + 1, session.vault.pendingRow(target.pendingId)!!.revision)

            // App 重開後：動作只在記憶體，重開就沒有那一筆；卡片是補拉回來的雲端版本。
            val (reopened, driver) = session.reopen()
            try {
                assertEquals(target.revision + 1, reopened.pendingRow(target.pendingId)!!.revision)
            } finally {
                driver.close()
            }

            // 用新內容再送一次：先放棄被衝突擋住的那一筆，再以補拉後的最新版號重送（新的 id）。
            assertTrue(session.editor.discardOnlinePendingAnswer(id) != null, "放棄被衝突擋住的那一筆")
            val again = session.editor.answerPending(target.pendingId, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, mine)!!
            assertTrue(again != id, "衝突那一筆不能沿用同一個 id：雲端只會回同一張拒絕回執")
            session.clock.now += UndoWindow.WINDOW_MS
            val sent = runBlocking { session.editor.flushOnlineDecisions() }
            assertEquals(listOf(again), sent.applied)
            assertEquals(listOf(target.pendingId to mine), session.serverFacts().filter { it.first == target.pendingId })
            assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, session.serverPending(target.pendingId).status)
        } finally {
            session.close()
        }
    }
    @Test
    fun `it-todo-reply-due · 待辦回覆：模型讀懂後改期限，回執後補拉，新期限出現`() {
        val session = newSession()
        try {
            val todo = session.draft.todosList.first()
            val baseState = todo.state
            val id = session.editor.todoAction(
                todo.todoId,
                TodoActionKind.TODO_ACTION_KIND_REPLY,
                replyText = "這週五前",
            )!!
            // 手機沒有自己算期限：送出前本機期限還是原本那一份。
            assertEquals(todo.due.dueDate, session.vault.todo(todo.todoId)!!.due.dueDate)
            assertTrue(session.vault.legacyWrites().isEmpty(), "連網送出不吃離線佇列")

            session.clock.now += UndoWindow.WINDOW_MS
            val result = runBlocking { session.editor.flushOnlineTodoActions() }
            assertEquals(listOf(id), result.applied.map { it.clientMutationId })
            assertNull(session.vault.legacyWrite(id))

            // 回執成功後補拉：新期限、來源是「照你的回覆改」；待辦文字與 state 不動。
            result.refreshDraftIds.forEach(session.editor::markRefreshNeeded)
            assertTrue(
                runBlocking { session.editor.refreshIfMarkedAndIdle(session.draft.draftId) },
                "送出後要真的補拉一次",
            )
            val local = session.vault.todo(todo.todoId)!!
            assertEquals("2026-01-09", local.due.dueDate)
            assertEquals(com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY, local.due.source)
            assertEquals(baseState, local.state)
            assertEquals(todo.text, local.text)

            // 雲端也是同一份。
            val server = session.serverDraft().todosList.first { it.todoId == todo.todoId }
            assertEquals("2026-01-09", server.due.dueDate)
            assertEquals(com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY, server.due.source)

            // 重開 App 之後期限還在（補拉已寫進本機草稿）。
            val (reopened, driver) = session.reopen()
            try {
                assertEquals("2026-01-09", reopened.todo(todo.todoId)!!.due.dueDate)
            } finally {
                driver.close()
            }
        } finally {
            session.close()
        }
    }
    @Test
    fun `it-todo-reply-invalid · 看不出期限時伺服器回 4xx、期限不變、輸入留著可以放棄`() {
        val session = newSession()
        try {
            val todo = session.draft.todosList.first()
            val id = session.editor.todoAction(
                todo.todoId,
                TodoActionKind.TODO_ACTION_KIND_REPLY,
                replyText = "再看看",
            )!!
            session.clock.now += UndoWindow.WINDOW_MS
            val result = runBlocking { session.editor.flushOnlineTodoActions() }
            // 被拒絕不是暫時失敗，不要退避重送。
            assertTrue(result.applied.isEmpty())
            val rejected = result.rejected.single()
            assertEquals(id, rejected.clientMutationId)
            assertEquals(MutationRejection.INVALID_INPUT, rejected.rejection)
            assertEquals(OnlineTodoPhase.FAILED, rejected.phase)

            // 被拒也要補拉一次：期限、版號、待辦狀態都還是原樣。
            result.refreshDraftIds.forEach(session.editor::markRefreshNeeded)
            runBlocking { session.editor.refreshIfMarkedAndIdle(session.draft.draftId) }

            // 伺服器什麼都沒改。
            val server = session.serverDraft().todosList.first { it.todoId == todo.todoId }
            assertEquals(todo.due.dueDate, server.due.dueDate)
            assertEquals(todo.revision, server.revision)
            assertTrue(session.vault.legacyWrites().isEmpty(), "被拒的連網動作不進佇列")

            // 使用者打的字還在（畫面才有東西可改），也留著放棄這一條路。
            assertEquals("再看看", session.editor.onlineTodoAction(todo.todoId)!!.replyText)
            assertNotNull(session.editor.discardOnlineTodoAction(id))
            assertNull(session.editor.onlineTodoAction(todo.todoId))
            assertTrue(session.vault.legacyWrites().isEmpty())
            assertEquals(TodoState.TODO_STATE_SUGGESTED, session.vault.todo(todo.todoId)!!.state)

            // 重開 Vault 也沒留下半筆、期限還是原本那一天。
            val (reopened, driver) = session.reopen()
            try {
                assertEquals(todo.due.dueDate, reopened.todo(todo.todoId)!!.due.dueDate)
                assertTrue(reopened.legacyWrites().isEmpty())
            } finally {
                driver.close()
            }
        } finally {
            session.close()
        }
    }
    @Test
    fun `it-todo-online-due · 連網改期限：4 秒內復原不送、逾時只送一次，回執補拉後三處日期一致`() {
        // 本機 Worker 真的收到幾筆送出（外部系統收到什麼就是行為，不是看內部佇列）。
        val attempts = mutableListOf<PendingMutation>()
        val session = newSession { real ->
            object : CloudApi by real {
                override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                    attempts += mutation
                    return real.sendMutation(mutation)
                }
            }
        }
        try {
            val todo = session.draft.todosList.first()
            val original = "2026-12-14"
            assertEquals(original, todo.due.dueDate, "前置：本機 Worker 的假 LLM 草稿期限")

            // 按下送出：期限不動、本機不寫、Worker 還沒收到（4 秒復原窗內還來得及）。
            val undone = session.editor.startOnlineTodoAction(
                todoId = todo.todoId,
                kind = TodoActionKind.TODO_ACTION_KIND_REPLY,
                replyText = "這週五前",
                onlineNow = true,
            )!!
            assertEquals(original, session.vault.todo(todo.todoId)!!.due.dueDate)
            assertTrue(session.vault.legacyWrites().isEmpty(), "連網送出不吃離線佇列")
            assertEquals(0, attempts.size, "復原窗內不可以先送")

            // 4 秒內按復原：整件事沒發生過，Worker 一筆都收不到。
            session.clock.now += UndoWindow.WINDOW_MS - 1
            assertTrue(session.editor.undoOnlineTodoAction(undone))
            assertNull(runBlocking { session.editor.flushOnlineTodoActions() }.earliestDueInMs)
            assertEquals(0, attempts.size, "復原過的動作不可以送出去")
            assertEquals(original, session.vault.todo(todo.todoId)!!.due.dueDate)

            // 再按一次，這次讓復原窗真的過完。
            val pressedAt = session.clock.now
            val id = session.editor.startOnlineTodoAction(
                todoId = todo.todoId,
                kind = TodoActionKind.TODO_ACTION_KIND_REPLY,
                replyText = "這週五前",
                onlineNow = true,
            )!!
            session.clock.now += UndoWindow.WINDOW_MS - 1
            val early = runBlocking { session.editor.flushOnlineTodoActions() }
            assertEquals(0, attempts.size, "差 1 毫秒還沒到期，不准送")
            assertEquals(1L, early.earliestDueInMs, "還差 1 毫秒")

            session.clock.now += 1
            val sent = runBlocking { session.editor.flushOnlineTodoActions() }
            assertEquals(listOf(id), sent.applied.map { it.clientMutationId })
            assertNull(sent.earliestDueInMs, "沒有還在等復原的")
            assertEquals(1, attempts.size, "逾時只送一次")

            // 送出去的就是使用者打的那一句；時間是按下那一刻，不是晚 4 秒送出那一刻（相對期限才不會算錯）。
            val body = com.toptomcruise.missy.v2.TodoAction.newBuilder()
                .also { ProtoJson.parseInto(attempts.single().bodyJson, it) }
                .build()
            assertEquals("這週五前", body.replyText)
            assertEquals("due", attempts.single().field, "回執對帳認的是 due 欄位")
            assertEquals(Math.floorDiv(pressedAt, 1000), body.repliedAt.seconds, "帶按下那一刻")
            assertEquals("Asia/Taipei", body.timezone, "相對期限照裝置時區算")

            // 回執補拉（MissyRepository.flushOnlineTodoActions 的收尾）：本機、Worker、重開的 Vault 同一個日期。
            sent.refreshDraftIds.forEach(session.editor::markRefreshNeeded)
            assertTrue(
                runBlocking { session.editor.refreshIfMarkedAndIdle(session.draft.draftId) },
                "送出後要真的補拉一次",
            )
            val local = session.vault.todo(todo.todoId)!!
            val server = session.serverTodo(todo.todoId)
            assertEquals("2026-01-09", local.due.dueDate, "手機本機換上雲端讀懂的新期限")
            assertEquals(local.due.dueDate, server.due.dueDate, "本機與 Worker 同一個日期")
            assertEquals(
                com.toptomcruise.missy.v2.TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY,
                local.due.source,
            )
            assertEquals(todo.text, local.text, "回覆只改期限")
            assertEquals(todo.state, local.state, "回覆不動待辦狀態")
            assertEquals(server.revision, local.revision, "版號也一起換")

            val (reopened, driver) = session.reopen()
            try {
                assertEquals("2026-01-09", reopened.todo(todo.todoId)!!.due.dueDate, "重開 Vault 也是同一天")
            } finally {
                driver.close()
            }

            // 再 flush 一次：沒有第二筆送出，也沒有東西留在佇列。
            assertNull(runBlocking { session.editor.flushOnlineTodoActions() }.earliestDueInMs)
            assertEquals(1, attempts.size, "逾時只送一次")
            assertTrue(session.vault.legacyWrites().isEmpty())
        } finally {
            session.close()
        }
    }

    @Test
    fun `it-todo-online-invalid · 連網改期限看不懂時期限不變、原文留著可以放棄`() {
        val attempts = mutableListOf<PendingMutation>()
        val session = newSession { real ->
            object : CloudApi by real {
                override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                    attempts += mutation
                    return real.sendMutation(mutation)
                }
            }
        }
        try {
            val todo = session.draft.todosList.first()
            val original = "2026-12-14"
            assertEquals(original, todo.due.dueDate, "前置：本機 Worker 的假 LLM 草稿期限")

            val id = session.editor.startOnlineTodoAction(
                todoId = todo.todoId,
                kind = TodoActionKind.TODO_ACTION_KIND_REPLY,
                replyText = "再看看",
                onlineNow = true,
            )!!
            session.clock.now += UndoWindow.WINDOW_MS
            val sent = runBlocking { session.editor.flushOnlineTodoActions() }

            // Worker 真的收到一筆，並以 4xx 拒絕：什麼都沒套用。
            assertEquals(1, attempts.size)
            assertTrue(sent.applied.isEmpty())
            val stopped = sent.rejected.single()
            assertEquals(id, stopped.clientMutationId)
            assertEquals(MutationRejection.INVALID_INPUT, stopped.rejection)
            assertEquals(OnlineTodoPhase.FAILED, stopped.phase)

            // 回執補拉（被拒也要補一次）：期限、版號、待辦狀態都還是原樣。
            sent.refreshDraftIds.forEach(session.editor::markRefreshNeeded)
            runBlocking { session.editor.refreshIfMarkedAndIdle(session.draft.draftId) }
            val local = session.vault.todo(todo.todoId)!!
            val server = session.serverTodo(todo.todoId)
            assertEquals(original, local.due.dueDate, "期限不變")
            assertEquals(original, server.due.dueDate, "Worker 也沒改期限")
            assertEquals(todo.revision, server.revision, "Worker 版號沒前進")
            assertEquals(todo.state, local.state, "待辦狀態不動")
            assertTrue(session.vault.legacyWrites().isEmpty(), "被拒的連網動作不進佇列")

            // 使用者打的字還在（畫面才有東西可以改字重送），也留著放棄這一條路。
            assertEquals("再看看", session.editor.onlineTodoAction(todo.todoId)!!.replyText)
            assertNotNull(session.editor.discardOnlineTodoAction(id))
            assertNull(session.editor.onlineTodoAction(todo.todoId))
            assertTrue(session.vault.legacyWrites().isEmpty())

            // 重開 Vault 也沒留下半筆、期限還是原本那一天。
            val (reopened, driver) = session.reopen()
            try {
                assertEquals(original, reopened.todo(todo.todoId)!!.due.dueDate)
                assertTrue(reopened.legacyWrites().isEmpty())
            } finally {
                driver.close()
            }
        } finally {
            session.close()
        }
    }

    /**
     * 升級前留在舊佇列的那一筆：雲端已經先被另一台改過，舊列送出去得到版本衝突。
     * 使用者按重試要真的送得達——雲端把拒絕回執綁在原 id 上，同一個 id 再送只會拿回同一張衝突。
     */
    @Test
    fun `it-legacy-conflict · 帶舊列升級：雲端先改過，衝突後按重試換新 id 才送得達`() {
        val session = newSession()
        try {
            val question = session.pendingByKey("decision_process")
            val id = "cm_legacy_conflict_${session.suffix}"
            val mine = "我改的那一句"
            val theirs = "另一台先補的"
            val body = ProtoJson.write(
                Mutations.pendingAnswer(
                    Mutations.ref(session.workspace, id, question.pendingId, question.revision),
                    question.pendingId,
                    PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                    mine,
                ),
            )
            val preImage = session.vault.pendingCard(question.pendingId)!!.preImageJson()

            // 升級前的形狀：佇列表還叫 mutation，裡面真的有一列使用者的字。
            session.driver.resetLegacyWriteToMutationTable()
            session.driver.execute(
                null,
                "INSERT INTO mutation VALUES (?,?, 'PENDING_ANSWER','',0,?,0,'PENDING',0,NULL,?,0)",
                4,
            ) {
                bindString(0, id)
                bindString(1, question.pendingId)
                bindString(2, body)
                bindString(3, preImage)
            }
            session.driver.dropDealStageColumns()
            session.driver.execute(null, "PRAGMA user_version = 3", 0)
            MissyDatabase.Schema.migrate(session.driver, 3, MissyDatabase.Schema.version).value
            assertEquals(body, session.vault.legacyWrite(id)!!.bodyJson, "升級後舊列與使用者的字都還在")

            // 另一台先送了同一個 base 的答案：雲端版本前進一版。
            val prior = Mutations.pendingAnswer(
                Mutations.ref(session.workspace, "cm_prior_${session.suffix}", question.pendingId, question.revision),
                question.pendingId,
                PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                theirs,
            )
            runBlocking { session.api.sendMutation(session.pendingMutation(question.pendingId, prior, question.revision)) }
            assertEquals(theirs, session.serverFacts().single { it.first == question.pendingId }.second)

            // 舊列送出去 → 衝突：停住，使用者的字與拒絕原因都還在（重開也一樣）。
            assertEquals(0, runBlocking { session.sender.drain() }.sent)
            val (reopened, driver) = session.reopen()
            try {
                assertEquals(MutationRejection.CODE_CONFLICT, reopened.legacyWrite(id)!!.lastError)
                assertEquals(body, reopened.legacyWrite(id)!!.bodyJson)
            } finally {
                driver.close()
            }

            // 使用者按重試：先補拉雲端那一版，再以新的 id 與新的 base 重送。這次真的送達。
            val retry = runBlocking { session.editor.retryWithBase(id) }!!
            assertTrue(
                retry.clientMutationId != id,
                "明確衝突後重試要換新 id：雲端把拒絕回執綁在原 id 上，同一個 id 只會再撞一次",
            )
            assertEquals(1, runBlocking { session.sender.drain() }.sent)
            assertNull(session.vault.legacyWrite(id), "送達就收掉舊的那一列")
            assertEquals(mine, session.serverFacts().single { it.first == question.pendingId }.second)
            assertEquals(question.revision + 2, session.serverPending(question.pendingId).revision, "另一台一版、重試一版")
            assertEquals(PendingStatus.PENDING_STATUS_ANSWERED, session.serverPending(question.pendingId).status)
        } finally {
            session.close()
        }
    }

    /**
     * 升級前留在舊佇列的那一筆送出後，回應在回程遺失：雲端其實已經套用。
     * 重開要看得到使用者的原字，重送沿用同一個 client_mutation_id（雲端只生效一次），成功才清列。
     */
    @Test
    fun `it-legacy-lost · 帶舊列升級：套用後回應遺失，重開讀原字，同一個 id 重送只生效一次`() {
        var dropsLeft = 1
        val sentIds = mutableListOf<String>()
        val session = newSession { real ->
            object : CloudApi by real {
                override suspend fun sendMutation(mutation: PendingMutation): Receipt {
                    sentIds += mutation.clientMutationId
                    val receipt = real.sendMutation(mutation)
                    if (dropsLeft > 0) {
                        dropsLeft -= 1
                        throw ApiException.network(IOException("回應在回來的路上遺失"))
                    }
                    return receipt
                }
            }
        }
        try {
            val question = session.pendingByKey("decision_process")
            val id = "cm_legacy_lost_${session.suffix}"
            val text = "帶舊列升級的字"
            val body = ProtoJson.write(
                Mutations.pendingAnswer(
                    Mutations.ref(session.workspace, id, question.pendingId, question.revision),
                    question.pendingId,
                    PendingAnswerKind.PENDING_ANSWER_KIND_TEXT,
                    text,
                ),
            )
            val preImage = session.vault.pendingCard(question.pendingId)!!.preImageJson()
            session.driver.resetLegacyWriteToMutationTable()
            session.driver.execute(
                null,
                "INSERT INTO mutation VALUES (?,?, 'PENDING_ANSWER','',0,?,0,'PENDING',0,NULL,?,0)",
                4,
            ) {
                bindString(0, id)
                bindString(1, question.pendingId)
                bindString(2, body)
                bindString(3, preImage)
            }
            session.driver.dropDealStageColumns()
            session.driver.execute(null, "PRAGMA user_version = 3", 0)
            MissyDatabase.Schema.migrate(session.driver, 3, MissyDatabase.Schema.version).value
            assertEquals(body, session.vault.legacyWrite(id)!!.bodyJson)

            // 送出：雲端真的改了，只是回應沒回來。
            val lost = runBlocking { session.sender.drain() }
            assertEquals(0, lost.sent)
            assertTrue(lost.retryWithBackoff, "回應遺失要退避重送，不是當成沒發生")
            assertEquals(text, session.serverFacts().single { it.first == question.pendingId }.second, "雲端其實已經收下")

            // 重開（新的 Vault 連線）：舊列還在、原字還在、狀態仍是等重送。
            val (reopened, driver) = session.reopen()
            try {
                val row = reopened.legacyWrite(id)!!
                assertEquals(LegacyWriteStatus.PENDING, row.status)
                assertEquals(body, row.bodyJson)
            } finally {
                driver.close()
            }

            // 同一個 client_mutation_id 再送一次：雲端回同一張回執，版本只前進一版，成功才清列。
            assertEquals(1, runBlocking { session.sender.drain() }.sent)
            assertEquals(listOf(id, id), sentIds, "結果不明的那一筆必須沿用原 id，換 id 會生效兩次")
            assertNull(session.vault.legacyWrite(id))
            assertEquals(question.revision + 1, session.serverPending(question.pendingId).revision)
            assertEquals(listOf(question.pendingId to text), session.serverFacts().filter { it.first == question.pendingId })
        } finally {
            session.close()
        }
    }

    /**
     * 票 #181：助手交接進來的分段走的就是既有那條上傳與草稿路，不需要任何新端點。
     * 假 STT 固定輸出、假 LLM 產生草稿；這裡驗的是「交接的音檔真的進得了這條路」。
     */
    @Test
    fun `it-call-handoff · 交接進來的分段照常上傳，草稿也產得出來`() {
        val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
        val workspace = "ws_dev_it_$suffix"
        val device = "device_it_$suffix"
        var token: String? = null
        val api = ApiClient(BASE_URL!!, TokenProvider { token }, DeviceIdProvider { device })
        token = runBlocking { api.devSession(workspace) }
        val clock = FixedClock(1_766_000_000_000L)
        val directory = TestDatabaseDirs.newDir("it-handoff-")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(directory, "vault.db").absolutePath}")
        MissyDatabase.Schema.create(driver).value
        try {
            val vault = Vault(MissyDatabase(driver), clock)
            val store = com.toptomcruise.missy.v2.data.handoff.CallHandoffStore(
                vault = vault,
                filesDir = File(directory, "files"),
                clock = clock,
                workspaceId = workspace,
                deviceId = device,
                consentVersion = 1,
                ownership = com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.Ownership(),
            )
            val stored = store.accept(
                com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.handoff(),
                com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.open(
                    com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.wavBytes(
                        com.toptomcruise.missy.v2.data.handoff.HandoffFixtures.LONG_CALL_BYTES,
                    ),
                ),
            )
            assertTrue(stored is com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored, "交接要先收下：$stored")
            val recordingId = (stored as com.toptomcruise.missy.v2.data.handoff.CallHandoffResult.Stored).recordingId
            assertEquals(
                listOf(ProcessingCoordinator.PHASE_LOCAL, ProcessingCoordinator.PHASE_LOCAL),
                vault.segments(recordingId).map { it.state },
                "兩段都排進上傳",
            )

            val coordinator = ProcessingCoordinator(
                vault = vault,
                api = api,
                uploader = SegmentUploader(api) { emptyList() },
                clock = clock,
                timezone = { "Asia/Taipei" },
            )
            // 票 #486：上傳回 202 後手機先收工；雲端 alarm 非同步轉錄＋整理，手機再拉回。
            var outcome: ProcessOutcome = ProcessOutcome.NothingToDo
            for (attempt in 0 until 25) {
                outcome = runBlocking { coordinator.process(recordingId) }
                if (outcome is ProcessOutcome.Ready) break
                Thread.sleep(1_000)
            }
            assertTrue(outcome is ProcessOutcome.Ready, "交接進來的音檔要能產出草稿：$outcome")
            val draft = (outcome as ProcessOutcome.Ready).draft
            assertEquals(recordingId, draft.recordingId, "草稿是這一場的")
            assertTrue(vault.transcriptLines(recordingId).isNotEmpty(), "逐字稿真的從上傳回來")
            assertEquals(draft.draftId, runBlocking { api.getDraft(draft.draftId) }.draftId, "雲端真的有一份")
        } finally {
            driver.close()
            directory.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- 測試大廳

    private class Session(
        val workspace: String,
        val suffix: String,
        val api: ApiClient,
        val vault: Vault,
        val editor: DraftEditor,
        val sender: LegacyWriteDrain,
        val draft: Draft,
        val clock: FixedClock,
        val driver: JdbcSqliteDriver,
        private val databaseFile: File,
    ) {
        fun pendingByKey(key: String) = draft.pendingList.first { it.questionKey == key }

        fun serverDraft(): Draft = runBlocking { api.getDraft(draft.draftId) }

        fun serverTodo(todoId: String) = serverDraft().todosList.first { it.todoId == todoId }

        fun serverFacts(): List<Pair<String, String>> = serverDraft().brandFactsList.map { it.pendingId to it.text }

        fun serverPending(pendingId: String) = serverDraft().pendingList.first { it.pendingId == pendingId }

        /** 繞過手機直接打伺服器：內容就是使用者打的那一筆，版號照當下。 */
        fun pendingMutation(entityId: String, body: PendingAnswer, baseRevision: Long) = PendingMutation(
            clientMutationId = body.mutation.clientMutationId,
            entityId = entityId,
            route = MutationRoute.PENDING_ANSWER,
            bodyJson = ProtoJson.write(body),
            baseRevision = baseRevision,
        )

        /** 模擬 App 重開：同一份 SQLite 檔、新的驅動與 Vault；用完由呼叫端關閉驅動。 */
        fun reopen(): Pair<Vault, JdbcSqliteDriver> {
            val reopenedDriver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
            return Vault(MissyDatabase(reopenedDriver), FixedClock()) to reopenedDriver
        }

        fun close() {
            driver.close()
            databaseFile.parentFile?.deleteRecursively()
        }
    }

    /**
     * 包一層假的送出端：模擬「伺服器套用了，但回應在回來的路上掉了」，或數 Worker 真的收到幾筆。
     * 包到的 API 同時給 [DraftEditor]（連網送出）與 [LegacyWriteDrain]（升級前的舊佇列），兩條路都看得到。
     */
    private fun newSession(wrapApi: (CloudApi) -> CloudApi = { it }): Session {
        val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
        val workspace = "ws_dev_it_$suffix"
        val device = "device_it_$suffix"
        var token: String? = null
        val api = ApiClient(BASE_URL!!, TokenProvider { token }, DeviceIdProvider { device })
        token = runBlocking { api.devSession(workspace) }
        val online = wrapApi(api)

        val clock = FixedClock()
        val directory = TestDatabaseDirs.newDir("it-")
        val databaseFile = File(directory, "vault.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        val vault = Vault(MissyDatabase(driver), clock)
        var counter = 0
        // 時區寫死不跟 CI 機器跑：回覆的相對期限照裝置時區算（D5Q）。
        val editor = DraftEditor(vault, online, clock, {}, timezone = { "Asia/Taipei" }) {
            "cm_it_${suffix}_${counter++}"
        }
        val sender = LegacyWriteDrain(
            vault = vault,
            api = online,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
        )
        val draft = runBlocking {
            api.createDraft(
                recordingId = "rec_it_$suffix",
                brandId = "brand_it_$suffix",
                transcript = listOf(
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = 0
                        endMs = 125_000
                        text = "你們的欄位跟我們門市不太一樣"
                    },
                    transcriptSegment {
                        speakerLabel = "講者 1"
                        startMs = 258_000
                        endMs = 266_000
                        text = "總部這邊就能簽"
                    },
                ),
                startedAtMs = 1_765_000_000_000,
                timezone = "Asia/Taipei",
                durationMs = 600_000,
                segmentCount = 2,
                missingRanges = emptyList(),
                rememberedTerms = emptyList(),
            )
        }
        vault.saveDraft(draft)
        return Session(workspace, suffix, api, vault, editor, sender, draft, clock, driver, databaseFile)
    }

    private companion object {
        /** 本機 Worker（假的 STT／LLM）：`cd cloud && npm run dev:integration`。 */
        val BASE_URL: String? = System.getenv("MISSY_LOCAL_CLOUD_URL")
            ?: System.getProperty("missy.localCloudUrl")
    }
}
