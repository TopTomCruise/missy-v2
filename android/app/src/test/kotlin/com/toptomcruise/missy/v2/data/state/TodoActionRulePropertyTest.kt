package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationKind
import com.toptomcruise.missy.v2.data.draft.MutationStatus
import com.toptomcruise.missy.v2.data.draft.OnlineTodoPhase
import com.toptomcruise.missy.v2.data.draft.PendingMutation
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

/**
 * 通則：畫面上「亮著」的加入／完成／稍後／移除／改期限回覆，按下去一定要能成立；
 * 不能成立時畫面就不能亮。隨機產生卡片狀態、佇列舊列、記憶體連網動作與網路，
 * 逐一對照 [DraftEditor.todoActionAvailability] 與 [DraftEditor.startOnlineTodoAction]。
 *
 * 這條守的是 PR #93 兩次退修的同一根因：畫面自己算一套亮不亮，資料層收不收用另一套。
 * 固定 seed，紅燈可重現。
 */
class TodoActionRulePropertyTest {
    private val usa = ZoneId.of("America/Los_Angeles")
    private val clock = FixedClock(Instant.parse("2026-12-14T16:00:00Z").toEpochMilli())
    private val vault: Vault = testVault(clock, usa)
    private val cloud = RuleCloud()
    private val editor = DraftEditor(vault, cloud, clock, schedule = {})
    private var seq = 0

    private val draftId = "draft_rule"
    private val snoozeUntilMs = Instant.parse("2026-12-21T17:00:00Z").toEpochMilli()

    init {
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_rule")
                .setDraftId(draftId)
                .setRecordingId("rec_rule")
                .setRevision(1)
                .build(),
        )
    }

    @Property(tries = 80, seed = "20261216")
    fun `畫面亮著與 start 收下必須是同一個答案`(
        @ForAll @IntRange(min = 0, max = 4) stateCode: Int,
        @ForAll @IntRange(min = 0, max = 4) queueCode: Int,
        @ForAll @IntRange(min = 0, max = 4) memoryCode: Int,
        @ForAll @IntRange(min = 0, max = 4) setupKindCode: Int,
        @ForAll online: Boolean,
    ) {
        val id = "todo_rule_${seq++}"
        val state = stateOf(stateCode)
        vault.saveTodo(todo(id, state, stateCode))
        val rows = queueRows(id, queueCode)
        rows.forEach(vault::insertMutation)
        cloud.reset()

        // 先把記憶體動作帶到指定階段；沒有可做的動作就當作沒有記憶體動作。
        val setupKind = kinds[setupKindCode]
        val started = if (memoryCode == 0) null else start(id, setupKind, online)
        when {
            started != null && memoryCode == 2 -> failAction(started, id, online)
            started != null && memoryCode == 3 -> succeedAction(id, online)
            started != null && memoryCode == 4 -> sendingAction(id, online) {
                assertSameAnswer(id, online)
            }
            else -> assertSameAnswer(id, online)
        }
        if (started != null && memoryCode == 1) {
            assertTrue(editor.undoOnlineTodoAction(started), "等復原的那一筆要能收回")
        }
    }

    /** 資料層的唯一答案；每一個動作都用同一個函式對照 start。 */
    private fun assertSameAnswer(todoId: String, online: Boolean) {
        val availability = availability(todoId, online)
        for (kind in kinds) {
            val expected = availability.allows(kind)
            val started = start(todoId, kind, online)
            assertEquals(
                expected,
                started != null,
                "亮著=$expected 但 start=${started != null}（todo=$todoId kind=$kind online=$online）",
            )
            if (started != null) {
                assertTrue(editor.undoOnlineTodoAction(started), "剛亮起的動作要能立刻收回：$kind")
            }
        }
    }

    private fun availability(todoId: String, online: Boolean): TodoActionAvailability =
        editor.todoActionAvailability(todoId, online, stopped(todoId))

    private fun start(todoId: String, kind: TodoActionKind, online: Boolean): String? =
        editor.startOnlineTodoAction(
            todoId = todoId,
            kind = kind,
            snoozeUntilMs = snoozeUntilMs,
            replyText = "下週三",
            removalReason = null,
            onlineNow = online,
            stopped = stopped(todoId),
        )

    private fun stopped(todoId: String): Boolean =
        MutationSync.of(vault.mutationsForSyncEntity(todoId)).stopped

    private fun failAction(clientMutationId: String, todoId: String, online: Boolean) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = true
        runBlocking { editor.flushOnlineTodoActions() }
        cloud.fail = false
        assertEquals(OnlineTodoPhase.FAILED, editor.onlineTodoAction(todoId)?.phase)
        assertSameAnswer(todoId, online)
    }

    private fun succeedAction(todoId: String, online: Boolean) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = false
        runBlocking { editor.flushOnlineTodoActions() }
        assertSameAnswer(todoId, online)
    }

    private fun sendingAction(todoId: String, online: Boolean, check: () -> Unit) {
        clock.now += UndoWindow.WINDOW_MS
        cloud.fail = false
        val gate = CompletableDeferred<Unit>()
        cloud.gate = gate
        cloud.entered = CompletableDeferred()
        val job = CoroutineScope(Dispatchers.Default).async { editor.flushOnlineTodoActions() }
        runBlocking { cloud.entered!!.await() }
        assertEquals(OnlineTodoPhase.SENDING, editor.onlineTodoAction(todoId)?.phase)
        check()
        gate.complete(Unit)
        runBlocking { job.await() }
    }

    private fun stateOf(code: Int): TodoState = when (code) {
        0 -> TodoState.TODO_STATE_SUGGESTED
        1 -> TodoState.TODO_STATE_ADDED
        2 -> TodoState.TODO_STATE_DONE
        3 -> TodoState.TODO_STATE_DISMISSED
        4 -> TodoState.TODO_STATE_SNOOZED
        else -> TodoState.TODO_STATE_SUGGESTED
    }

    private fun todo(todoId: String, todoState: TodoState, stateCode: Int): TodoCard = todoCard {
        workspaceId = "ws_rule"
        this.todoId = todoId
        this.draftId = draftId
        text = "規則測試 $todoId"
        this.state = todoState
        revision = 1
        if (todoState == TodoState.TODO_STATE_SNOOZED && stateCode == 4) {
            snoozedUntil = com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis(snoozeUntilMs)
        }
        due = todoDue {
            state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate = "2026-12-21"
        }
    }

    private fun queueRows(todoId: String, code: Int): List<PendingMutation> {
        if (code == 0) return emptyList()
        val (status, error, body) = when (code) {
            1 -> Triple(MutationStatus.PENDING, null, replyBody())
            2 -> Triple(MutationStatus.REJECTED, "bad_request", replyBody())
            3 -> Triple(MutationStatus.REJECTED, "conflict", replyBody())
            else -> Triple(MutationStatus.REJECTED, "bad_request", stateBody())
        }
        return listOf(
            PendingMutation(
                clientMutationId = "cm_${todoId}_$code",
                entityId = todoId,
                kind = MutationKind.TODO_ACTION,
                field = "state",
                baseRevision = 1,
                bodyJson = body,
                notBefore = 0,
                status = status,
                attempts = 1,
                lastError = error,
                preImageJson = "{}",
                createdAt = clock.nowMs() + code,
            ),
        )
    }

    private fun replyBody(): String = ProtoJson.write(
        TodoAction.newBuilder()
            .setKind(TodoActionKind.TODO_ACTION_KIND_REPLY)
            .setReplyText("盡快")
            .build(),
    )

    private fun stateBody(): String = ProtoJson.write(
        TodoAction.newBuilder()
            .setKind(TodoActionKind.TODO_ACTION_KIND_COMPLETE)
            .build(),
    )

    private class RuleCloud : CloudApi by com.toptomcruise.missy.v2.data.FakeCloudApi() {
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        var entered: CompletableDeferred<Unit>? = null
        private val revisions = mutableMapOf<String, Long>()

        fun reset() {
            fail = false
            gate = null
            entered = null
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            entered?.complete(Unit)
            gate?.await()
            if (fail) throw ApiException.network(IOException("offline"))
            val next = (revisions[mutation.entityId] ?: mutation.baseRevision) + 1
            revisions[mutation.entityId] = next
            return Receipt.newBuilder().apply {
                workspaceId = mutation.entityId
                this.mutation = com.toptomcruise.missy.v2.mutationRef {
                    workspaceId = mutation.entityId
                    clientMutationId = mutation.clientMutationId
                    entityId = mutation.entityId
                    baseRevision = mutation.baseRevision
                }
                status = ReceiptStatus.RECEIPT_STATUS_APPLIED
                revision = next
            }.build()
        }
    }

    private companion object {
        /** 票 #108：加入與改期限回覆也接上同一套連網送出，同一個「亮著 ⇔ 會收下」要成立。 */
        val kinds = listOf(
            TodoActionKind.TODO_ACTION_KIND_ADD,
            TodoActionKind.TODO_ACTION_KIND_COMPLETE,
            TodoActionKind.TODO_ACTION_KIND_SNOOZE,
            TodoActionKind.TODO_ACTION_KIND_REMOVE,
            TodoActionKind.TODO_ACTION_KIND_REPLY,
        )
    }
}
