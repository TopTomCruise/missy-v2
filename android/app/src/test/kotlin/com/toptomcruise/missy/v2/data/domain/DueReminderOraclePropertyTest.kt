package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.data.discard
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
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 隨機序列對照獨立參考模型：真 Vault＋假時鐘＋假通知器＋假鬧鐘。
 * 提醒只有一個來源（畫面那張卡）；資格只在加入／設期限的當下寫一次，
 * 完成／復原／稍後不改它，能不能響由響的當下那張卡決定。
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
        val vault: Vault = Vault(testDatabase(), clock) { zone }
        var allowed = true
        val notifier = RecordingNotifier()
        val alarms = RecordingAlarms()
        val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { allowed })
        val api = FakeCloudApi().apply { revision = 1 }
        var counter = 0
        val editor = DraftEditor(vault, api, clock, {}) { "cm_${counter++}" }
        val sender = LegacyWriteDrain(vault, api, clock, onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) })
        seed(vault, clock)
        val reference = Reference().also { it.sync(vault, clock.now, zone) }

        runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "startup")
        var executed = 0
        var mutationOps = 0
        var runs = 1
        for ((index, op) in ops.withIndex()) {
            val todoId = if (index % 2 == 0) TODO_A else TODO_B
            val beforeA = vault.todo(TODO_A)
            val beforeB = vault.todo(TODO_B)
            when (op) {
                0 -> editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_ADD)
                1 -> editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
                2 -> editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_REMOVE)
                3 -> editor.todoAction(todoId, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 2 * 60 * 60 * 1000)
                4 -> rescheduleDate(vault, todoId, today(clock, zone).plusDays(offset(index, clock)))
                5 -> rescheduleAt(vault, todoId, today(clock, zone), hour = if (index % 2 == 0) 6 else 23)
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
                9 -> undoNewest(vault, editor)
                10 -> runBlocking { sender.drain() }
                11 -> zone = if (zone == taipei) utc else taipei
                12 -> allowed = !allowed
                13 -> {
                    // 關機一段時間再開機：中間沒有排程器觀察，醒來只補當天的。
                    clock.now += (index * 53 % 30 + 6) * 60L * 60 * 1000
                    runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "$todoId@$index/${ops.joinToString(",")}")
                    runs++
                }
            }
            val reAdded = op == 0
            vault.todo(TODO_A)?.let { reference.write(beforeA, it, clock.now, zone, reAdded) }
            vault.todo(TODO_B)?.let { reference.write(beforeB, it, clock.now, zone, reAdded) }
            if (op in 0..5) mutationOps++
            executed++
            assertNoDuplicateDeliveries(notifier)
        }

        runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "final")
        assertEquals(reference.delivered.toSet(), notifier.deliveries.toSet(), "累計該響的集合不一致，ops=$ops")
        assertEquals(notifier.deliveries.size, notifier.deliveries.toSet().size, "同一個（待辦, 日期）響了兩次，ops=$ops")
        val expectedRuns = ops.count { it == 7 || it == 13 } + 2 * ops.count { it == 8 }
        assertEquals(expectedRuns + 1, runs, "排程器執行次數不符，ops=$ops")
        assertTrue(executed == ops.size, "每一步都要實際執行，ops=$ops")
        println(
            "期限提醒序列 steps=$executed mutationOps=$mutationOps coordinatorRuns=$runs " +
                "delivered=${notifier.deliveries.size} keys=${notifier.deliveries.toSet().size}",
        )
    }

    @Property(tries = 30)
    fun `同步情境不讓提醒漏響或重響：離線、回執遺失、補拉取消、被殺、跨 07_30 復原、衝突重試`(
        @ForAll @IntRange(min = 0, max = 6) scenario: Int,
        @ForAll @IntRange(min = 0, max = 30) minutesAfter: Int,
    ) {
        val due = LocalDate.of(2026, 12, 14)
        val nextDue = due.plusDays(1)
        val clock = FixedClock(ZonedDateTime.of(due, LocalTime.of(6, 30), taipei).toInstant().toEpochMilli())
        val db = testDatabase()
        val api = FakeCloudApi().apply { revision = 1 }
        var vault = Vault(db, clock) { taipei }
        var editor = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" }) { "cm_sync_0" }
        var counter = 0
        fun resetEditor() {
            editor = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" }) { "cm_sync_${counter++}" }
        }
        resetEditor()

        val notifier = RecordingNotifier()
        val reference = Reference()
        fun sync() {
            reference.sync(vault, clock.now, taipei)
        }

        fun resetVault() {
            vault = Vault(db, clock) { taipei }
            resetEditor()
            sync()
        }

        fun runAt(now: Long) {
            clock.now = now
            val expected = reference.run(now, taipei, true, listOfNotNull(vault.todo(TODO_ID)))
            val before = notifier.deliveries.size
            DueReminderCoordinator(vault, notifier, RecordingAlarms(), clock, { taipei }, { true }).run()
            assertEquals(expected, notifier.deliveries.drop(before), "now=$now scenario=$scenario")
            sync()
            assertNoDuplicateDeliveries(notifier)
        }

        fun seed(state: TodoState, date: LocalDate = due) {
            val card = todo(TODO_ID)
            api.draft = draft(card, state, date, 1)
            vault.saveDraft(api.draft!!)
            sync()
            runAt(clock.now)
        }

        fun reply() {
            editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = nextDue.toString())
            sync()
        }

        // 回執／衝突後補拉要用「這一個 sender 的 client」才知道是斷網或取消；不能借用主 editor 的 api。
        fun senderFor(client: CloudApi = api): LegacyWriteDrain {
            val e = DraftEditor(vault, client, clock, {}, timezone = { "Asia/Taipei" }) { "cm_sender_${counter++}" }
            return LegacyWriteDrain(vault, client, clock, onReceipt = { m, r -> e.applyReceipt(m, r) }, onRejected = { m, r -> e.onMutationRejected(m, r) })
        }

        val atDue = ZonedDateTime.of(due, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L

        when (scenario) {
            0 -> {
                // 回執遺失：伺服器已改明天，回程斷線；先照手機已知的舊日期響一次，重送後改新日期。
                seed(TodoState.TODO_STATE_ADDED)
                reply()
                val lost = object : CloudApi by api {
                    override suspend fun sendMutation(mutation: com.toptomcruise.missy.v2.data.draft.PendingMutation): com.toptomcruise.missy.v2.Receipt {
                        val receipt = api.sendMutation(mutation)
                        api.draft = draft(todo(TODO_ID), TodoState.TODO_STATE_ADDED, nextDue, receipt.revision)
                        throw ApiException.network(IOException())
                    }
                }
                runCatching { runBlocking { senderFor(lost).drain() } }
                sync()
                runAt(atDue)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)

                runBlocking { senderFor().drain() }
                sync()
                runAt(atDue)
                runAt(ZonedDateTime.of(nextDue, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L)
                assertEquals(listOf(TODO_ID to due.toString(), TODO_ID to nextDue.toString()), notifier.deliveries)
            }
            1 -> {
                // 補拉在 GET 被取消：記號在 GET 前落地；重開後由同一個入口補完，新日期響。
                seed(TodoState.TODO_STATE_ADDED)
                reply()
                val cancelled = object : CloudApi by api {
                    override suspend fun getDraft(draftId: String): Draft = throw CancellationException("worker replaced")
                }
                runCatching { runBlocking { senderFor(cancelled).drain() } }
                sync()
                assertTrue(vault.pendingRefreshDraftIds().isNotEmpty())
                api.draft = draft(todo(TODO_ID), TodoState.TODO_STATE_ADDED, nextDue, 2)
                resetVault()
                // 重開後同一個 id 先拿回回執，補拉入口才沒有等待中的列。
                runBlocking { senderFor().drain() }
                assertTrue(runBlocking { editor.refreshPendingDrafts() })
                sync()
                runAt(ZonedDateTime.of(nextDue, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L)
                assertEquals(listOf(TODO_ID to nextDue.toString()), notifier.deliveries)
            }
            2 -> {
                // 衝突後補拉斷網：手機只知道本機的稍後（不是 ADDED），這一天不響；恢復後看到 DONE，也不響。
                seed(TodoState.TODO_STATE_ADDED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                sync()
                api.conflictEveryThing = true
                api.revision = 2
                api.draft = draft(todo(TODO_ID), TodoState.TODO_STATE_DONE, due, 2)
                clock.now += 5_000
                val offline = object : CloudApi by api {
                    override suspend fun getDraft(draftId: String): Draft = throw ApiException.network(IOException())
                }
                runCatching { runBlocking { senderFor(offline).drain() } }
                sync()
                runAt(atDue)
                assertEquals(emptyList<Pair<String, String>>(), notifier.deliveries)
                api.conflictEveryThing = false
                val rejected = vault.legacyWrites().single { it.entityId == TODO_ID }
                resetVault()
                editor.discard(rejected.clientMutationId)
                assertTrue(runBlocking { editor.refreshPendingDrafts() })
                sync()
                runAt(atDue)
                assertEquals(emptyList<Pair<String, String>>(), notifier.deliveries)
                assertEquals(TodoState.TODO_STATE_DONE, vault.todo(TODO_ID)!!.state)
            }
            3 -> {
                // 加入成功、回呼前被殺：卡片已是本機的已加入；重開後仍要響一次。
                seed(TodoState.TODO_STATE_SUGGESTED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                sync()
                val interrupted = LegacyWriteDrain(vault, api, clock, onReceipt = { _, _ -> throw CancellationException() })
                runCatching { runBlocking { interrupted.drain() } }
                resetVault()
                runAt(atDue)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)
            }
            4 -> {
                // 離線加入後，07:29:59 完成、07:30:01 在復原窗內復原：原本的資格要留著。
                seed(TodoState.TODO_STATE_SUGGESTED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                sync()
                clock.now = ZonedDateTime.of(due, LocalTime.of(7, 29, 59), taipei).toInstant().toEpochMilli()
                val complete = editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_COMPLETE)!!
                sync()
                clock.now = ZonedDateTime.of(due, LocalTime.of(7, 30, 1), taipei).toInstant().toEpochMilli()
                assertTrue(editor.undo(complete))
                sync()
                runAt(clock.now + minutesAfter * 60_000L)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)
            }
            5 -> {
                // 衝突拉回 DONE 後重試稍後：不再回到 ADDED、不誤響。
                // 重試沿用主線的版號與補拉規則；這裡只守住提醒。
                seed(TodoState.TODO_STATE_ADDED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                sync()
                api.conflictEveryThing = true
                api.revision = 2
                api.draft = draft(todo(TODO_ID), TodoState.TODO_STATE_DONE, due, 2)
                clock.now += 5_000
                runBlocking { senderFor().drain() }
                sync()
                assertEquals(TodoState.TODO_STATE_SNOOZED, vault.todo(TODO_ID)!!.state)
                api.conflictEveryThing = false
                val rejected = vault.legacyWrites().single()
                runBlocking { editor.retry(rejected.clientMutationId) }
                assertEquals(1, runBlocking { senderFor().drain() }.sent)
                sync()
                // 重試的稍後套在補拉回來的 DONE 上；不是 ADDED，所以不響。
                // 假雲端不套用待辦動作，補拉可能回 DONE；這裡守的是不回到 ADDED。
                assertTrue(vault.todo(TODO_ID)!!.state != TodoState.TODO_STATE_ADDED)
                runAt(atDue)
                assertEquals(emptyList<Pair<String, String>>(), notifier.deliveries)
            }
            else -> {
                // 07:30 以後才加入：直接 SKIPPED，不補響。
                seed(TodoState.TODO_STATE_SUGGESTED)
                clock.now = ZonedDateTime.of(due, LocalTime.of(7, 31), taipei).toInstant().toEpochMilli()
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                sync()
                runAt(clock.now + minutesAfter * 60_000L)
                assertEquals(emptyList<Pair<String, String>>(), notifier.deliveries)
            }
        }
    }

    @Property(tries = 20)
    fun `當天內重開一定補響`(@ForAll @IntRange(min = 0, max = 600) minutesAfter: Int) {
        val due = LocalDate.of(2026, 12, 14)
        val clock = FixedClock(ZonedDateTime.of(due, LocalTime.of(6, 30), taipei).toInstant().toEpochMilli())
        val db = testDatabase()
        Vault(db, clock) { taipei }.saveDraft(draft(todo(TODO_ID), TodoState.TODO_STATE_ADDED, due, 1))
        val reopened = Vault(db, clock) { taipei }
        val notifier = RecordingNotifier()
        clock.now = ZonedDateTime.of(due, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L
        DueReminderCoordinator(reopened, notifier, RecordingAlarms(), clock, { taipei }, { true }).run()
        assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)
        DueReminderCoordinator(reopened, notifier, RecordingAlarms(), clock, { taipei }, { true }).run()
        assertEquals(1, notifier.deliveries.size)
    }

    private fun seed(vault: Vault, clock: FixedClock) {
        val today = today(clock, taipei)
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_test")
                .setDraftId(DRAFT)
                .setRecordingId("rec_test")
                .setRevision(1)
                .addTodos(todo(TODO_A, TodoState.TODO_STATE_ADDED, today))
                .addTodos(todo(TODO_B, TodoState.TODO_STATE_SUGGESTED, today))
                .build(),
        )
    }

    private fun todo(id: String, state: TodoState = TodoState.TODO_STATE_SUGGESTED, date: LocalDate? = null) = todoCard {
        workspaceId = "ws_test"
        todoId = id
        draftId = DRAFT
        text = "待辦 $id"
        this.state = state
        reminderTitle = "短主題 $id"
        due = todoDue {
            this.state = if (date == null) TodoDueState.TODO_DUE_STATE_PENDING else TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            date?.let { dueDate = it.toString() }
        }
        revision = 1
    }

    private fun draft(card: TodoCard, state: TodoState, date: LocalDate, revision: Long): Draft =
        Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT)
            .setRecordingId("rec_test")
            .setRevision(1)
            .addTodos(
                card.toBuilder()
                    .setState(state)
                    .setRevision(revision)
                    .setDue(todoDue {
                        this.state = TodoDueState.TODO_DUE_STATE_FIXED
                        source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                        dueDate = date.toString()
                    })
                    .build(),
            )
            .build()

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
        val newest = vault.legacyWrites().maxByOrNull { it.createdAt } ?: return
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
        )
        coordinator.run()
        val delivered = notifier.deliveries.drop(before)
        assertEquals(expected.sortedBy { "${it.first}|${it.second}" }, delivered.sortedBy { "${it.first}|${it.second}" }, "當次該響的集合不一致（$label, now=${clock.now}, zone=$zone, allowed=$allowed）")
        assertNoDuplicateDeliveries(notifier)
    }

    private fun assertNoDuplicateDeliveries(notifier: RecordingNotifier) {
        assertEquals(
            notifier.deliveries.size,
            notifier.deliveries.toSet().size,
            "同一個（待辦, 日期）被通知兩次：${notifier.deliveries}",
        )
    }

    /**
     * 參考模型：卡片狀態是輸入；資格只由「加入／設期限的當下」決定，完成／復原／稍後不動它。
     * 響的當下再看卡片是否仍為 ADDED、期限是否今天；7:30 後才加入／改到今天則 SKIPPED。
     */
    private class Reference {
        private val eligible = mutableMapOf<Pair<String, String>, Boolean>()
        val delivered = mutableSetOf<Pair<String, String>>()

        /** 場景用：只看目前卡片，不改舊日期（場景的改期都由回執補拉處理）。 */
        fun sync(vault: Vault, nowMs: Long, zone: ZoneId) {
            for (todo in vault.allTodos()) write(null, todo, nowMs, zone)
        }

        fun write(previous: TodoCard?, current: TodoCard, nowMs: Long, zone: ZoneId, reAdded: Boolean = false) {
            val id = current.todoId
            val date = dueDateOf(current, zone)?.toString()
            val oldDate = previous?.let { dueDateOf(it, zone)?.toString() }
            if (oldDate != null && oldDate != date && (id to oldDate) !in delivered) eligible.remove(id to oldDate)
            if (reAdded && previous?.state == TodoState.TODO_STATE_SNOOZED &&
                current.state == TodoState.TODO_STATE_ADDED && date != null && nowMs >= at(date, zone)
            ) {
                // 稍後到期後才重新加入（ADD）：稍後期間已過的 07:30 不補響；4 秒內復原不是 reAdded，會保留。
                if ((id to date) !in delivered) eligible.remove(id to date)
            }
            if (current.state == TodoState.TODO_STATE_SUGGESTED) {
                // 只有退回未決才作廢資格；完成／移除在 4 秒復原窗內先留著，復原跨過 07:30 仍可補響。
                if (date != null && (id to date) !in delivered) eligible.remove(id to date)
                return
            }
            if (current.state != TodoState.TODO_STATE_ADDED || date == null) return
            val key = id to date
            if (key in delivered || key in eligible) return
            eligible[key] = nowMs < at(date, zone)
        }

        fun run(nowMs: Long, zone: ZoneId, allowed: Boolean, todos: List<TodoCard>): List<Pair<String, String>> {
            val now = Instant.ofEpochMilli(nowMs).atZone(zone)
            val result = mutableListOf<Pair<String, String>>()
            for (todo in todos) {
                if (todo.state != TodoState.TODO_STATE_ADDED) continue
                val date = dueDateOf(todo, zone) ?: continue
                val key = todo.todoId to date.toString()
                if (key in delivered) continue
                val at = at(date.toString(), zone)
                var value = eligible[key]
                if (value == null) {
                    value = !(now.toLocalDate().isAfter(date) || (now.toLocalDate() == date && nowMs >= at))
                    eligible[key] = value
                }
                if (value != true) continue
                when {
                    now.toLocalDate().isAfter(date) -> eligible[key] = false
                    now.toLocalDate() != date -> Unit
                    nowMs < at -> Unit
                    !allowed -> eligible[key] = false
                    else -> {
                        delivered += key
                        result += key
                    }
                }
            }
            return result
        }

        private fun at(date: String, zone: ZoneId): Long =
            LocalDate.parse(date).atTime(7, 30).atZone(zone).toInstant().toEpochMilli()
    }

    private class RecordingNotifier : DueReminderNotifier {
        val deliveries = mutableListOf<Pair<String, String>>()
        private val visible = mutableMapOf<String, DueReminderItem>()

        override fun notify(item: DueReminderItem) {
            val key = tag(item.todoId, item.dueDate)
            // 系統同一 tag＋ONLY_ALERT_ONCE：重貼不算第二次響。
            if (key !in visible) deliveries += item.todoId to item.dueDate
            visible[key] = item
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
private const val TODO_ID = "todo_a"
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
