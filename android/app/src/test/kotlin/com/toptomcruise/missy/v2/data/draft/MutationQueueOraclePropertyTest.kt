package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.todoCard
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals

/**
 * Oracle 屬性測試：待決佇列的隨機操作序列（排隊／復原／推進時鐘／送出／重放）
 * 在 SQLite 實作與純記憶體參考模型上必須逐步一致。參考模型刻意寫得笨，
 * 只保留「什麼時候可以送、復原後還在不在、版本何時前進」三件事。
 */
class MutationQueueOraclePropertyTest {
    @Property(tries = 40)
    fun `隨機操作序列與參考模型一致`(
        @ForAll @Size(min = 0, max = 30) ops: List<@IntRange(min = 0, max = 4) Int>,
    ) {
        val clock = FixedClock()
        val vault: Vault = testVault(clock)
        val api = FakeCloudApi().apply { revision = 3 }
        var counter = 0
        val editor = DraftEditor(vault, api, clock, {}) { "cm_${counter++}" }
        val sender = MutationSender(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
        )
        val todo = todoCard {
            workspaceId = "ws_test"
            todoId = TODO_ID
            draftId = DRAFT_ID
            text = "整理 POS 欄位對照表"
            state = TodoState.TODO_STATE_SUGGESTED
            revision = 3
        }
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(DRAFT_ID)
                .setRecordingId("rec_test")
                .setRevision(1)
                .addTodos(todo)
                .build(),
        )
        val reference = Reference()

        for (op in ops) {
            when (op) {
                0 -> if (reference.queued == null) {
                    val id = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REMOVE)!!
                    reference.enqueue(id, clock.now)
                }
                1 -> {
                    val id = reference.queued
                    val actual = if (id == null) false else editor.undo(id)
                    assertEquals(reference.undo(clock.now), actual, "undo 結果不一致")
                }
                2 -> clock.now += nextAdvance(clock.now)
                3 -> {
                    val sent = runBlocking { sender.flush().sent }
                    assertEquals(reference.flush(clock.now), sent, "送出筆數不一致")
                }
                4 -> if (reference.lastApplied != null && reference.queued == null) {
                    val id = reference.lastApplied!!
                    val revisionBefore = reference.revision
                    val receiptCountBefore = reference.receiptCount
                    vault.insertMutation(
                        PendingMutation(
                            clientMutationId = id,
                            entityId = TODO_ID,
                            kind = MutationKind.TODO_ACTION,
                            field = "state",
                            baseRevision = reference.revision,
                            bodyJson = "{}",
                            notBefore = clock.now,
                            status = MutationStatus.PENDING,
                            attempts = 0,
                            lastError = null,
                            preImageJson = ProtoJson.write(todo),
                            createdAt = clock.now,
                        ),
                    )
                    val sent = runBlocking { sender.flush().sent }
                    assertEquals(1, sent, "重放應該重送一次")
                    assertEquals(revisionBefore, reference.revision)
                    assertEquals(receiptCountBefore, reference.receiptCount)
                }
                else -> error("隨機操作超出範圍，這一步不會測到任何東西：$op")
            }
            assertQueue(vault, reference)
            assertEquals(reference.state, vault.todo(TODO_ID)!!.state, "todo 狀態不一致，ops=$ops")
            assertEquals(reference.revision, vault.todo(TODO_ID)!!.revision, "todo 版本不一致，ops=$ops")
            if (reference.queued == null) {
                assertEquals(0, vault.mutations().size, "佇列應為空，ops=$ops")
            }
        }
    }

    private fun assertQueue(vault: Vault, reference: Reference) {
        val rows = vault.mutations()
        if (reference.queued == null) {
            assertEquals(emptyList<String>(), rows.map { it.clientMutationId })
        } else {
            assertEquals(1, rows.size)
            assertEquals(reference.queued, rows.single().clientMutationId)
            assertEquals(reference.notBefore, rows.single().notBefore)
            assertEquals(MutationStatus.PENDING, rows.single().status)
        }
    }

    /** 讓時鐘跨過 4 秒窗與不過窗兩種情形都出現，但不依賴亂數。 */
    private fun nextAdvance(now: Long): Long = if (now % 3 == 0L) 1_000 else if (now % 3 == 1L) 3_500 else 5_000

    private class Reference {
        var revision = 3L
        var state = TodoState.TODO_STATE_SUGGESTED
        var queued: String? = null
        var notBefore = 0L
        private var stateBeforeQueued = state
        var receiptCount = 0
        var lastApplied: String? = null

        fun enqueue(id: String, now: Long) {
            queued = id
            notBefore = now + UndoWindow.WINDOW_MS
            stateBeforeQueued = state
            state = TodoState.TODO_STATE_DISMISSED
            // 樂觀版本先前進，下一次編輯才有正確的 base_revision。
            revision += 1
        }

        fun undo(now: Long): Boolean {
            val id = queued ?: return false
            if (now >= notBefore) return false
            queued = null
            // 復原只取消最後這一次，不會連更早已送出的移除一起取消。
            state = stateBeforeQueued
            revision -= 1
            return true
        }

        fun flush(now: Long): Int {
            val id = queued ?: return 0
            if (notBefore > now) return 0
            queued = null
            receiptCount += 1
            lastApplied = id
            state = TodoState.TODO_STATE_DISMISSED
            return 1
        }
    }

    private companion object {
        const val DRAFT_ID = "draft_oracle"
        const val TODO_ID = "todo_oracle"
    }
}
