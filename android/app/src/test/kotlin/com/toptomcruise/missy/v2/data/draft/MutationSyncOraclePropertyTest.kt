package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.domain.TodoSnooze
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.state.MutationSync
import com.toptomcruise.missy.v2.data.state.MutationSyncState
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import java.nio.file.Files

/**
 * E：同步狀態的 Oracle。用隨機操作序列（編輯、送出成功、回應遺失、拒絕、衝突、重新讀取、重開）
 * 打在真的 Vault ＋ DraftEditor ＋ MutationSender 上，對照一份純記憶體的雲端參考模型，每一步驗：
 *
 * 1. 使用者最後一次輸入永遠找得到：已同步（雲端事實就是那一句）、等待中或已被拒絕（本機還留著）。
 * 2. 一題最多一筆事實（雲端用 pending_id 去重），回應遺失重送也不會長出第二筆。
 * 3. 沒有空白事實。
 * 4. 待辦回覆（D5Q）也一樣：等待／被拒絕時回覆原文在 MutationSyncUi.replyText，同步後本機期限等於雲端。
 * 5. 稍後到期就回到待辦（讀取時用同一顆時鐘判定）。
 */
class MutationSyncOraclePropertyTest {
    @Property(tries = 150)
    fun `隨機同步序列不會弄丟使用者的字，也不會重複或空白成事實`(
        @ForAll @Size(min = 1, max = 24) ops: List<@IntRange(min = 0, max = 13) Int>,
    ) {
        val directory = TestDatabaseDirs.newDir("oracle-")
        val databaseFile = java.io.File(directory, "vault.db")
        val clock = FixedClock()
        val cloud = ReferenceCloud(draftId = DRAFT_ID, pendingId = PENDING_ID, letterId = LETTER_ID)
        cloud.pendingRevision = 2
        cloud.todoId = TODO_ID
        cloud.todoRevision = 3

        var driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
        MissyDatabase.Schema.create(driver).value
        var vault = Vault(MissyDatabase(driver), clock)
        var counter = 0
        var editor = DraftEditor(vault, cloud, clock, {}) { "cm_oracle_sync_${counter++}" }
        var sender = MutationSender(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
        )
        fun rebind() {
            editor = DraftEditor(vault, cloud, clock, {}) { "cm_oracle_sync_${counter++}" }
            sender = MutationSender(
                vault = vault,
                api = cloud,
                clock = clock,
                onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
                onRejected = { mutation, serverRevision -> editor.onMutationRejected(mutation, serverRevision) },
            )
        }
        vault.saveDraft(seedDraft(cloud))

        fun todoHasPendingStateAction(): Boolean =
            vault.todo(TODO_ID)?.state == TodoState.TODO_STATE_SNOOZED &&
                vault.legacyWritesForEntity(TODO_ID).lastOrNull()?.let {
                    it.kind == MutationRoute.TODO_ACTION && it.field == "state" && it.status == LegacyWriteStatus.PENDING
                } == true

        var lastInput: String? = null
        var lastReply: String? = null
        var lastReplyId: String? = null
        var lastSnoozeUntil: Long? = null
        var externalCounter = 0
        for ((step, op) in ops.withIndex()) {
            when (op) {
                0 -> {
                    val text = "第 $step 次輸入"
                    assertNotNull(editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_TEXT, text))
                    lastInput = text
                }
                1 -> runBlocking { sender.flush() }
                2 -> {
                    // 下一次送出伺服器會套用，但回應在網路途中遺失；重送同一個 id 只能有一筆。
                    cloud.loseNextResponse = true
                    runBlocking { sender.flush() }
                }
                3 -> {
                    cloud.rejectNext = true
                    runBlocking { sender.flush() }
                }
                4 -> {
                    // 只有這一題還有沒送出的變更時才可能撞版本（別的裝置先補了同一題）。
                    if (vault.legacyWritesForEntity(PENDING_ID).any { it.status == LegacyWriteStatus.PENDING }) {
                        externalCounter += 1
                        // 我的答案已經送達（或只是回應遺失），別的裝置才又改：後改的那一句才是事實，重新讀取就要看到它。
                        // 看最後一筆等待中的意圖；前面被 4xx 拒絕的舊意圖不影響「這一筆已送達」。
                        val delivered = vault.legacyWritesForEntity(PENDING_ID)
                            .lastOrNull { it.status == LegacyWriteStatus.PENDING }
                            ?.let { cloud.receipts[it.clientMutationId]?.status == ReceiptStatus.RECEIPT_STATUS_APPLIED } == true
                        cloud.advanceExternally("別的裝置補的 $externalCounter")
                        runBlocking {
                            sender.flush()
                            if (delivered) editor.refresh(DRAFT_ID)
                        }
                        if (delivered) lastInput = "別的裝置補的 $externalCounter"
                    }
                }
                5 -> runBlocking { editor.refresh(DRAFT_ID) }
                6 -> {
                    // App 重開：同一份 SQLite 檔，新的驅動與新的編輯器／送出端。
                    driver.close()
                    driver = JdbcSqliteDriver("jdbc:sqlite:${databaseFile.absolutePath}")
                    vault = Vault(MissyDatabase(driver), clock)
                    rebind()
                }
                7 -> {
                    // D5Q：說得出日期 → 雲端改期限、回執後補拉。
                    val text = "第 $step 次回覆"
                    lastReplyId = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = text)
                    assertNotNull(lastReplyId)
                    lastReply = text
                }
                8 -> {
                    // 看不出期限：伺服器 400、期限不變；使用者的字留在本機等他自己改。
                    cloud.replyDueDate = null
                    val text = "再看看 $step"
                    lastReplyId = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = text)
                    assertNotNull(lastReplyId)
                    lastReply = text
                }
                9 -> {
                    lastSnoozeUntil = clock.now + 60_000
                    if (todoHasPendingStateAction()) {
                        // 連點守門在資料層：同狀態待送時不排第二筆。
                        assertNull(editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = lastSnoozeUntil))
                    } else {
                        assertNotNull(editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = lastSnoozeUntil))
                    }
                }
                10 -> {
                    // 時間往前走：稍後到期就回到待辦（不用 worker、不用鬧鐘）。
                    clock.now = (lastSnoozeUntil ?: clock.now) + 1
                }
                11 -> {
                    // 使用者放棄一筆被拒絕的變更：整個同步實體所有還沒送的修改一起收掉，
                    // 包含之後才打的字；那些都不再算「最後一次輸入」。
                    val rejected = vault.legacyWrites().firstOrNull { it.status == LegacyWriteStatus.REJECTED }
                    if (rejected != null) {
                        val entity = vault.syncEntityId(rejected)
                        assertNotNull(editor.discard(rejected.clientMutationId))
                        if (entity == PENDING_ID) lastInput = null
                        if (entity == TODO_ID) lastReply = null
                    }
                }
                12 -> {
                    // 按「不用再問」又在 4 秒內復原：原本補的字要原樣回來。
                    val id = editor.answerPending(PENDING_ID, PendingAnswerKind.PENDING_ANSWER_KIND_NEVER_ASK_AGAIN, "")!!
                    assertTrue(editor.undo(id))
                }
                13 -> {
                    // 回覆送達後才復原「稍後」：只取消稍後，不能把期限一起倒回去。
                    if (todoHasPendingStateAction()) {
                        assertNull(editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000))
                    } else {
                        val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)!!
                        runBlocking { sender.flush() }
                        assertTrue(editor.undo(id))
                    }
                }
                else -> error("隨機操作超出範圍，這一步不會測到任何東西：$op")
            }
            cloud.replyDueDate = "2026-12-14"
            assertInvariants(vault, cloud, lastInput, lastReply, lastReplyId, lastSnoozeUntil, clock.now, ops, step)
        }
        driver.close()
        directory.deleteRecursively()
    }

    private fun assertInvariants(
        vault: Vault,
        cloud: ReferenceCloud,
        lastInput: String?,
        lastReply: String?,
        lastReplyId: String?,
        snoozeUntil: Long?,
        now: Long,
        ops: List<Int>,
        step: Int,
    ) {
        val context = "ops=$ops step=$step"
        // 一題一筆事實，而且不可能是空白（空白在手機端就擋掉，伺服器也會 400）。
        assertTrue(cloud.facts.size <= 1, "一題最多一筆事實：$context")
        assertTrue(cloud.facts.values.none { it.isBlank() }, "不能有空白事實：$context")

        // 稍後到期就回來：清單與首頁張數同一個判斷。
        val todo = vault.todo(TODO_ID)
        if (todo != null) {
            val visible = TodoSnooze.visible(listOf(todo), now)
            val undecided = visible.count { it.state != TodoState.TODO_STATE_ADDED }
            assertEquals(undecided, TodoSnooze.openCount(listOf(todo), now), "首頁張數等於草稿頁還沒決定的張數：$context")
            if (todo.state == TodoState.TODO_STATE_SNOOZED && snoozeUntil != null && snoozeUntil <= now) {
                assertEquals(listOf(TODO_ID), visible.map { it.todoId }, "到期的稍後要回到待辦：$context")
                assertEquals(TodoState.TODO_STATE_SUGGESTED, visible.single().state, "到期的稍後回到還沒決定：$context")
            }
        }

        // 回覆：還沒送達（等待或被拒絕）時原文一定看得到，後面又按了別的動作也一樣；送達後本機期限等於雲端。
        if (lastReply != null) {
            val undelivered = vault.legacyWrite(lastReplyId!!)?.status in setOf(LegacyWriteStatus.PENDING, LegacyWriteStatus.REJECTED)
            if (undelivered) {
                assertEquals(lastReply, MutationSync.of(vault.legacyWritesForEntity(TODO_ID)).replyText, "還沒送達的回覆原文不能消失：$context")
            } else if (cloud.todoDueDate.isNotEmpty()) {
                assertEquals(cloud.todoDueDate, vault.todo(TODO_ID)?.due?.dueDate, "送達後本機期限要等於雲端：$context")
            }
        }

        val input = lastInput ?: return
        val sync = MutationSync.of(vault.legacyWritesForEntity(PENDING_ID))
        // 不管同步到哪一步、重新讀取幾次，畫面上都是他打的那一句，不能變成「你確認這句沒問題」。
        assertEquals(input, vault.pendingRow(PENDING_ID)!!.local_answer, "畫面上的答案不是使用者打的那一句：$context")
        when (sync.state) {
            // 已同步：雲端事實就是使用者最後輸入的那一句。
            MutationSyncState.SYNCED -> assertEquals(input, cloud.facts[PENDING_ID], "已同步代表雲端事實就是那一句：$context")
            // 等待或已被拒絕：使用者的字還在本機，畫面拿得到（被拒絕時另附原因類別）。
            MutationSyncState.WAITING,
            MutationSyncState.REJECTED,
            -> {
                if (sync.state == MutationSyncState.REJECTED) assertNotNull(sync.rejection, "被拒絕要附可顯示的原因類別：$context")
            }
        }
    }

    private fun seedDraft(cloud: ReferenceCloud) = cloud.serverDraft()

    private companion object {
        const val DRAFT_ID = "draft_oracle_sync"
        const val PENDING_ID = "pending_oracle_sync"
        const val TODO_ID = "todo_oracle_sync"
        const val LETTER_ID = "letter_oracle_sync"
    }
}
