package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationSender
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 隨機序列對照獨立參考模型：真 Vault＋假時鐘＋假通知器＋假鬧鐘。
 * 每一步交錯加入、改期、完成、復原、移除、稍後、重送、關機開機、鬧鐘重複觸發、改時區；
 * 不變式：每個（待辦, 期限日）最多響一次、該響的一定響、不該響的不響。
 *
 * 參考模型不呼叫 [DueReminder]：它自己記「第一次在排程器眼前活著」的時刻，
 * 再用 07:30 規則推當次應響的集合。
 */
class DueReminderOraclePropertyTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val utc = ZoneId.of("UTC")
    private val base = ZonedDateTime.of(2026, 12, 14, 7, 29, 0, 0, taipei).toInstant().toEpochMilli()

    @Property(tries = 100)
    fun `隨機序列與參考模型一致`(
        @ForAll @Size(min = 0, max = 60) ops: List<@IntRange(min = 0, max = 13) Int>,
    ) {
        val clock = FixedClock(base)
        var zone = taipei
        // Vault 與排程器用同一個可變時區：寫入資格（加入／改期）與之後的重算才不會各算一天。
        val vault: Vault = Vault(com.toptomcruise.missy.v2.data.testDatabase(), clock) { zone }
        var allowed = true
        val notifier = RecordingNotifier()
        val alarms = RecordingAlarms()
        val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { allowed })
        val api = FakeCloudApi().apply { revision = 1 }
        var counter = 0
        val editor = DraftEditor(vault, api, clock, {}) { "cm_${counter++}" }
        val sender = MutationSender(vault, api, clock, onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) })
        seed(vault, clock)
        val reference = Reference()

        // 開 App：先把已加入的那件排進 PENDING，之後的鬧鐘才可能響。
        runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "startup")
        var executed = 0
        var mutationOps = 0
        var runs = 1
        for ((index, op) in ops.withIndex()) {
            val todoId = if (index % 2 == 0) TODO_A else TODO_B
            when (op) {
                0 -> {
                    editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_ADD)
                }
                1 -> {
                    editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
                }
                2 -> {
                    editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
                }
                3 -> {
                    editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 2 * 60 * 60 * 1000)
                }
                4 -> {
                    rescheduleDate(vault, todoId, today(clock, zone).plusDays(offset(index, clock)))
                }
                5 -> {
                    rescheduleAt(vault, todoId, today(clock, zone), hour = if (index % 2 == 0) 6 else 23)
                }
                6 -> clock.now += (index * 37 % 360 + 10) * 60_000L
                7 -> {
                    runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "$todoId@$index/${ops.joinToString(",")}")
                    runs++
                }
                8 -> {
                    // 鬧鐘重複觸發：同一時刻跑兩次，第二次不該再響。
                    runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "$todoId@$index/${ops.joinToString(",")}")
                    runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "$todoId@$index#2/${ops.joinToString(",")}")
                    runs += 2
                }
                9 -> {
                    undoNewest(vault, editor)
                }
                10 -> {
                    runBlocking { sender.flush() }
                }
                11 -> {
                    zone = if (zone == taipei) utc else taipei
                }
                12 -> allowed = !allowed
                13 -> {
                    // 關機一段時間再開機：中間沒有排程器觀察，醒來只補當天的。
                    clock.now += (index * 53 % 30 + 6) * 60L * 60 * 1000
                    runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "$todoId@$index/${ops.joinToString(",")}")
                    runs++
                }
            }
            if (op in 0..5) mutationOps++
            executed++
            assertNoDuplicateDeliveries(notifier)
        }

        // 收尾再算一次：還有 PENDING 且時間已到的，現在就該響。
        runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "final")

        assertEquals(reference.delivered.toSet(), notifier.deliveries.toSet(), "累計該響的集合不一致，ops=$ops")
        assertEquals(notifier.deliveries.size, notifier.deliveries.toSet().size, "同一個（待辦, 日期）響了兩次，ops=$ops")
        val expectedRuns = ops.count { it == 7 || it == 13 } + 2 * ops.count { it == 8 }
        assertEquals(expectedRuns + 1, runs, "排程器執行次數不符，ops=$ops")
        assertTrue(executed == ops.size, "每一步都要實際執行，ops=$ops")
        // 回報實際走過的步數；整串隨機步驟不能大部分空轉。
        println(
            "期限提醒序列 steps=$executed mutationOps=$mutationOps coordinatorRuns=$runs " +
                "delivered=${notifier.deliveries.size} keys=${notifier.deliveries.toSet().size}",
        )
    }

    @Property(tries = 30)
    fun `同步結果不讓提醒誤響：衝突、拒絕、補拉失敗、遠端完成、離線多動作`(
        @ForAll @IntRange(min = 0, max = 5) scenario: Int,
        @ForAll @IntRange(min = 0, max = 30) minutesAfter: Int,
    ) {
        val due = LocalDate.of(2026, 12, 14)
        val clock = FixedClock(ZonedDateTime.of(due.minusDays(1), LocalTime.of(6, 30), taipei).toInstant().toEpochMilli())
        val vault = Vault(com.toptomcruise.missy.v2.data.testDatabase(), clock) { taipei }
        val api = FakeCloudApi().apply { revision = 1 }
        var counter = 0
        val editor = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" }) { "cm_sync_${counter++}" }
        val sender = MutationSender(
            vault,
            api,
            clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val notifier = RecordingNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, RecordingAlarms(), clock, { taipei }, { true })
        val confirmed = card(TODO_A, TodoState.TODO_STATE_ADDED, due.toString())
        vault.saveDraft(
            Draft.newBuilder().setWorkspaceId("ws_test").setDraftId(DRAFT).setRecordingId("rec_test")
                .setRevision(1).addTodos(confirmed).build(),
        )
        coordinator.run()

        fun remote(state: TodoState, date: String = due.toString(), revision: Long = 2) {
            api.draft = Draft.newBuilder().setWorkspaceId("ws_test").setDraftId(DRAFT).setRecordingId("rec_test")
                .setRevision(1)
                .addTodos(confirmed.toBuilder().setState(state).setRevision(revision)
                    .setDue(todoDue { this.state = TodoDueState.TODO_DUE_STATE_FIXED; source = TodoDueSource.TODO_DUE_SOURCE_AGENT; dueDate = date }))
                .build()
        }

        var expectFire = false
        when (scenario) {
            0 -> {
                // 本機先按稍後（ADDED 維持 ADDED），另一支手機先完成：衝突後畫面留著本機的稍後給人重試，提醒看 DONE。
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                api.conflictEveryThing = true
                api.revision = 2
                remote(TodoState.TODO_STATE_DONE)
                clock.now += 5_000
                runBlocking { sender.flush() }
                api.conflictEveryThing = false
                assertEquals(TodoState.TODO_STATE_DONE, vault.reminderTodo(TODO_A)!!.state)
            }
            1 -> {
                // 遠端先完成，本機沒有等待中的操作。
                remote(TodoState.TODO_STATE_DONE)
                runBlocking { editor.refresh(DRAFT) }
                assertEquals(TodoState.TODO_STATE_DONE, vault.todo(TODO_A)!!.state)
            }
            2 -> {
                // 回覆回執成功但補拉失敗：舊日期不能響；補拉自己重試後，新日期才排。
                api.draft = null
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "2026-12-19")
                runBlocking { sender.flush() }
                assertTrue(TODO_A in vault.unconfirmedDueTodos())
            }
            3 -> {
                // 離線連按：稍後（ADDED 維持 ADDED）再完成，最後是 DONE，不響。
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
                clock.now += 5_000
                assertEquals(2, runBlocking { sender.flush() }.sent)
            }
            4 -> {
                // 離線連按：稍後（ADDED 維持 ADDED）再按加入，最後仍是 ADDED，要響。
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_ADD)
                clock.now += 5_000
                assertEquals(2, runBlocking { sender.flush() }.sent)
                expectFire = true
            }
            5 -> {
                // 被拒絕的改期不影響舊期限：稍後成功送達後，舊日期照樣響。
                remote(TodoState.TODO_STATE_ADDED, revision = 1)
                api.conflictEveryThing = true
                api.revision = 2
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "看不出日期")
                runBlocking { sender.flush() }
                api.conflictEveryThing = false
                clock.now += 5_000
                editor.todoAction(TODO_A, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                runBlocking { sender.flush() }
                expectFire = true
            }
        }

        clock.now = ZonedDateTime.of(due, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L
        coordinator.run()
        assertEquals(
            if (expectFire) listOf(TODO_A to due.toString()) else emptyList(),
            notifier.deliveries,
        )

        if (scenario == 2) {
            // 補拉自己重試成功：新期限 12/19 才進排程，並在當天 07:30 響一次。
            remote(TodoState.TODO_STATE_ADDED, "2026-12-19", revision = 2)
            assertTrue(runBlocking { editor.refreshPendingDrafts() })
            assertTrue(vault.unconfirmedDueTodos().isEmpty())
            clock.now = ZonedDateTime.of(LocalDate.of(2026, 12, 19), LocalTime.of(7, 30), taipei).toInstant().toEpochMilli()
            coordinator.run()
            assertEquals(listOf(TODO_A to "2026-12-19"), notifier.deliveries)
        }
        assertNoDuplicateDeliveries(notifier)
    }

    private fun seed(vault: Vault, clock: FixedClock) {
        val today = today(clock, taipei)
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(DRAFT)
                .setRecordingId("rec_test")
                .setRevision(1)
                .addTodos(card(TODO_A, initialState = TodoState.TODO_STATE_ADDED, dueDate = today.toString()))
                .addTodos(card(TODO_B, initialState = TodoState.TODO_STATE_SUGGESTED, dueDate = today.toString()))
                .build(),
        )
    }

    private fun card(id: String, initialState: TodoState = TodoState.TODO_STATE_SUGGESTED, dueDate: String? = null, dueAt: Long? = null) = todoCard {
        workspaceId = "ws_test"
        todoId = id
        draftId = DRAFT
        text = "待辦 $id"
        this.state = initialState
        reminderTitle = "短主題 $id"
        due = todoDue {
            this.state = if (dueDate == null && dueAt == null) TodoDueState.TODO_DUE_STATE_PENDING else TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate?.let { this.dueDate = it }
            dueAt?.let { this.dueAt = timestampFromEpochMillis(it) }
        }
        revision = 1
    }

    private fun rescheduleDate(vault: Vault, todoId: String, date: LocalDate) {
        val todo = vault.todo(todoId) ?: return
        vault.saveTodo(
            todo.toBuilder().setDue(
                todoDue {
                    state = TodoDueState.TODO_DUE_STATE_FIXED
                    source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                    dueDate = date.toString()
                },
            ).build(),
        )
    }

    private fun rescheduleAt(vault: Vault, todoId: String, date: LocalDate, hour: Int) {
        val todo = vault.todo(todoId) ?: return
        val at = ZonedDateTime.of(date, LocalTime.of(hour, 0), taipei).toInstant().toEpochMilli()
        vault.saveTodo(
            todo.toBuilder().setDue(
                todoDue {
                    state = TodoDueState.TODO_DUE_STATE_FIXED
                    source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                    dueAt = timestampFromEpochMillis(at)
                },
            ).build(),
        )
    }

    private fun undoNewest(vault: Vault, editor: DraftEditor) {
        val newest = vault.mutations().maxByOrNull { it.createdAt } ?: return
        editor.undo(newest.clientMutationId)
    }

    private fun runOnce(
        coordinator: DueReminderCoordinator,
        reference: Reference,
        notifier: RecordingNotifier,
        vault: Vault,
        clock: FixedClock,
        zone: ZoneId,
        allowed: Boolean,
        label: String,
    ) {
        val before = notifier.deliveries.size
        val expected = reference.run(
            nowMs = clock.now,
            zone = zone,
            allowed = allowed,
            todos = listOfNotNull(vault.todo(TODO_A), vault.todo(TODO_B)),
            records = vault.dueReminders(),
        )
        coordinator.run()
        val delivered = notifier.deliveries.drop(before)
        assertEquals(expected.sortedBy { "${it.first}|${it.second}" }, delivered.sortedBy { "${it.first}|${it.second}" }, "當次該響的集合不一致（$label, now=${clock.now}, zone=$zone, allowed=$allowed）")
        assertNoDuplicateDeliveries(notifier)
        // 已經不在清單上的通知要收掉。
        val live = listOfNotNull(vault.todo(TODO_A), vault.todo(TODO_B))
            .filter { it.state == TodoState.TODO_STATE_ADDED }
            .mapNotNull { todo -> dueDateOf(todo, zone)?.let { tag(todo.todoId, it.toString()) } }
            .toSet()
        assertTrue(notifier.visible.keys.all { it in live }, "清單外的通知沒有收掉：visible=${notifier.visible.keys} live=$live")
    }

    private fun assertNoDuplicateDeliveries(notifier: RecordingNotifier) {
        assertEquals(
            notifier.deliveries.size,
            notifier.deliveries.toSet().size,
            "同一個（待辦, 日期）被通知兩次：${notifier.deliveries}",
        )
    }

    /**
     * 參考模型：只實作 07:30 的時間規則，資格（PENDING／SKIPPED／SHOWN）用寫入時已定的紀錄。
     * A6 的「設定當下就決定資格」由 DueReminderTest 的 deterministic 測試獨立驗證。
     */
    private class Reference {
        val delivered = mutableSetOf<Pair<String, String>>()

        fun run(
            nowMs: Long,
            zone: ZoneId,
            allowed: Boolean,
            todos: List<TodoCard>,
            records: List<DueReminderRecord>,
        ): List<Pair<String, String>> {
            val known = records.associateBy { it.todoId to it.dueDate }
            val result = mutableListOf<Pair<String, String>>()
            val now = Instant.ofEpochMilli(nowMs).atZone(zone)
            for (todo in todos) {
                if (todo.state != TodoState.TODO_STATE_ADDED) continue
                val date = dueDateOf(todo, zone) ?: continue
                val key = todo.todoId to date.toString()
                if (key in delivered) continue
                if (known[key]?.state != DueReminderState.PENDING) continue
                val at = date.atTime(7, 30).atZone(zone).toInstant().toEpochMilli()
                if (now.toLocalDate().isAfter(date)) continue
                if (nowMs < at) continue
                if (allowed) {
                    delivered += key
                    result += key
                }
            }
            return result
        }
    }

    private class RecordingNotifier : DueReminderNotifier {
        val deliveries = mutableListOf<Pair<String, String>>()
        val visible = mutableMapOf<String, DueReminderItem>()

        override fun notify(item: DueReminderItem) {
            deliveries += item.todoId to item.dueDate
            visible[tag(item.todoId, item.dueDate)] = item
        }

        override fun cancel(todoId: String, dueDate: String) {
            visible.remove(tag(todoId, dueDate))
        }
    }

    private class RecordingAlarms : DueReminderAlarms {
        var at: Long? = null
        override fun scheduleAt(epochMs: Long) {
            at = epochMs
        }

        override fun cancel() {
            at = null
        }
    }

}

private const val DRAFT = "draft_reminder"
private const val TODO_A = "todo_a"
private const val TODO_B = "todo_b"

private fun today(clock: FixedClock, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(clock.now).atZone(zone).toLocalDate()

private fun offset(index: Int, clock: FixedClock): Long {
    val choices = longArrayOf(-2, -1, 0, 0, 1, 2)
    return choices[Math.floorMod(index * 7 + (clock.now / 60_000).toInt(), choices.size)]
}

private fun tag(todoId: String, dueDate: String): String = "due:$todoId:$dueDate"

private fun dueDateOf(todo: TodoCard, zone: ZoneId): LocalDate? {
    val raw = todo.due.dueDate
    if (raw.isNotBlank()) return runCatching { LocalDate.parse(raw) }.getOrNull()
    if (!todo.due.hasDueAt()) return null
    return Instant.ofEpochSecond(todo.due.dueAt.seconds, todo.due.dueAt.nanos.toLong()).atZone(zone).toLocalDate()
}
