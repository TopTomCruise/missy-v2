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
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.MutationRejection
import com.toptomcruise.missy.v2.data.draft.OnlineActionPhase
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.testDatabase
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.runBlocking
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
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

    /** 固定種子跑 20 輪（每輪 100 串），CI 每次跑同一批；紅的訊息帶步驟，種子就在這裡。 */
    @Property(tries = 2000, seed = "327")
    fun `隨機序列與參考模型一致`(
        @ForAll @Size(min = 0, max = 60) ops: List<@IntRange(min = 0, max = 14) Int>,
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
                9 -> undoNewest(editor)
                // 送出 4 秒窗已過的連網動作（雲端真的收到；不是對空的舊佇列 drain）。
                10 -> runBlocking { editor.flushOnlineTodoActions() }
                11 -> zone = if (zone == taipei) utc else taipei
                12 -> allowed = !allowed
                13 -> {
                    // 關機一段時間再開機：中間沒有排程器觀察，醒來只補當天的。
                    clock.now += (index * 53 % 30 + 6) * 60L * 60 * 1000
                    runOnce(coordinator, reference, notifier, vault, clock, zone, allowed, "$todoId@$index/${ops.joinToString(",")}")
                    runs++
                }
                14 -> vault.todo(todoId)
                    ?.takeIf { it.state == TodoState.TODO_STATE_ADDED || it.state == TodoState.TODO_STATE_SUGGESTED }
                    ?.let {
                        // 舊版留下的資料：已加入的也曾被改成稍後狀態，新版不動它（票 #329）。
                        vault.saveTodo(
                            it.toBuilder()
                                .setState(TodoState.TODO_STATE_SNOOZED)
                                .setSnoozedUntil(timestampFromEpochMillis(clock.now + 2 * 60 * 60 * 1000))
                                .build(),
                        )
                    }
            }
            if (op != 14) {
                // 新規則（票 #329）：稍後不把已加入的變成稍後狀態，提醒資格才跟著留住。
                for ((before, id) in listOf(beforeA to TODO_A, beforeB to TODO_B)) {
                    if (before?.state != TodoState.TODO_STATE_ADDED) continue
                    assertTrue(vault.todo(id)?.state != TodoState.TODO_STATE_SNOOZED, "已加入的變成稍後狀態，ops=$ops")
                }
            }
            vault.todo(TODO_A)?.let { reference.write(beforeA, it, clock.now, zone) }
            vault.todo(TODO_B)?.let { reference.write(beforeB, it, clock.now, zone) }
            if (op in 0..5 || op == 14) mutationOps++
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

    /** 票 #327：稍後過了 07:30 才重新加入；卡片到送出成功那一步才變回已加入，那天不補響。 */
    @Test
    fun `稍後到期後重新加入_送出成功才算回到已加入_不補響`() {
        `隨機序列與參考模型一致`(listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 14, 0, 0, 6, 0, 0, 0, 0, 0, 0, 0, 0, 10, 0, 0, 0, 0, 6, 0, 0, 0, 0, 10, 8))
    }

    /** 票 #329：已加入的按稍後，送出後仍是已加入。 */
    @Test
    fun `已加入的稍後送出後仍是已加入`() {
        `隨機序列與參考模型一致`(listOf(3, 6, 10, 7))
    }

    @Property(tries = 30)
    fun `同步情境不讓提醒漏響或重響：離線、回執遺失、補拉取消、被殺、跨 07_30 復原、衝突重試`(
        @ForAll @IntRange(min = 0, max = 6) scenario: Int,
        @ForAll @IntRange(min = 0, max = 30) minutesAfter: Int,
    ) {
        syncScenario(scenario, minutesAfter)
    }

    /** jqwik 只抽 30 組；這裡把同一個情境空間（7×31）逐一跑完，紅燈不會靠種子才出現。 */
    @Test
    fun `同步情境每個組合都跑過`() {
        for (scenario in 0..6) {
            for (minutesAfter in 0..30) syncScenario(scenario, minutesAfter)
        }
    }

    /**
     * 連網版：動作只活在 editor 記憶體（沒有本機佇列列可重放），所以每一步都走畫面上那個入口
     * ——按下、4 秒窗、送出、再送一次／放棄。雲端的失敗模式由假雲端注入（丟回應、取消補拉、斷網、衝突）。
     */
    private fun syncScenario(scenario: Int, minutesAfter: Int) {
        val due = LocalDate.of(2026, 12, 14)
        val nextDue = due.plusDays(1)
        val clock = FixedClock(ZonedDateTime.of(due, LocalTime.of(6, 30), taipei).toInstant().toEpochMilli())
        val db = testDatabase()
        val api = FakeCloudApi().apply { revision = 1 }
        var vault = Vault(db, clock) { taipei }
        var counter = 0
        fun newEditor() = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" }) { "cm_sync_${counter++}" }
        var editor = newEditor()
        fun resetEditor() {
            editor = newEditor()
        }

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

        /** 連網的改期限回覆：回傳它的 client_mutation_id（重試要沿用同一個）。 */
        fun reply(): String = requireNotNull(
            editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = nextDue.toString()),
        ) { "回覆排不進去" }

        /** 4 秒復原窗過了才送得出去。 */
        fun afterWindow() {
            clock.now += 5_000
        }

        fun sends() {
            runBlocking { editor.flushOnlineTodoActions() }
        }

        val atDue = ZonedDateTime.of(due, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L
        val atNextDue = ZonedDateTime.of(nextDue, LocalTime.of(7, 30), taipei).toInstant().toEpochMilli() + minutesAfter * 60_000L

        when (scenario) {
            0 -> {
                // 雲端套用後回應遺失：動作停在等重試；用同一個 client_mutation_id 重送，雲端只算一次，
                // 手機已知的舊日期照樣響一次，補拉換成新日期後再響一次，不重複也不漏。
                api.replyDue = { nextDue.toString() }
                seed(TodoState.TODO_STATE_ADDED)
                val replyId = reply()
                api.loseNextSendResponse = true
                afterWindow()
                sends()
                assertEquals(OnlineActionPhase.FAILED, editor.onlineTodoAction(TODO_ID)!!.phase, "回應遺失後停在等重試")
                sync()
                runAt(atDue)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)

                assertTrue(runBlocking { editor.retryOnlineTodoAction(replyId) }, "再送一次要用同一個 id 才拿得到那一張回執")
                assertEquals(listOf(replyId), api.appliedIds, "雲端只算一次")
                sync()
                assertEquals(nextDue.toString(), vault.todo(TODO_ID)!!.due.dueDate, "補拉換成雲端讀成的新日期")
                runAt(atDue)
                runAt(atNextDue)
                assertEquals(listOf(TODO_ID to due.toString(), TODO_ID to nextDue.toString()), notifier.deliveries)
            }
            1 -> {
                // 送出已套用、補拉的 GET 被取消（Worker 被換掉）：記號在 GET 之前就落地，
                // 動作只在本機記憶體、重開就沒了，所以重開一定要補拉；舊日期不響，新日期響一次。
                api.replyDue = { nextDue.toString() }
                seed(TodoState.TODO_STATE_ADDED)
                reply()
                api.getDraftCancels = true
                afterWindow()
                runCatching { sends() }
                sync()
                assertTrue(editor.needsRefresh(DRAFT), "補拉被取消也要留記號")
                assertEquals(nextDue.toString(), api.draft!!.todosList.single().due.dueDate, "雲端已經套用了")
                assertEquals(due.toString(), vault.todo(TODO_ID)!!.due.dueDate, "手機還沒看到新日期")
                resetVault()
                assertTrue(runBlocking { editor.refreshPendingDrafts() }, "重開後補拉要補完")
                sync()
                runAt(atDue)
                runAt(atNextDue)
                assertEquals(listOf(TODO_ID to nextDue.toString()), notifier.deliveries)
            }
            2 -> {
                // 衝突後補拉斷網：手機只知道已確認的已加入，07:30 照這張卡響一次；
                // 恢復後看到雲端的 DONE，之後不補響、不重響。
                seed(TodoState.TODO_STATE_ADDED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000)
                sync()
                api.conflictEveryThing = true
                api.revision = 2
                api.draft = draft(todo(TODO_ID), TodoState.TODO_STATE_DONE, due, 2)
                afterWindow()
                sends()
                val stopped = editor.onlineTodoAction(TODO_ID)!!
                assertEquals(OnlineActionPhase.FAILED, stopped.phase)
                assertEquals(MutationRejection.VERSION_CONFLICT, stopped.rejection)
                api.getDraftFailure = true
                assertTrue(!runBlocking { editor.refreshPendingDrafts() }, "補拉斷網：記號留著")
                sync()
                assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO_ID)!!.state)
                runAt(atDue)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries, "卡片仍是已加入，這一天照這張卡響一次")

                api.getDraftFailure = false
                api.conflictEveryThing = false
                assertTrue(runBlocking { editor.refreshPendingDrafts() })
                sync()
                assertEquals(TodoState.TODO_STATE_DONE, vault.todo(TODO_ID)!!.state)
                runAt(atDue)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries, "看到 DONE 之後不補響也不重響")
            }
            3 -> {
                // 加入已套用、回執在回程遺失就被殺：動作只在記憶體，重開靠補拉看到雲端的已加入，
                // 07:30 照樣響一次（不漏）。
                seed(TodoState.TODO_STATE_SUGGESTED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                sync()
                api.loseNextSendResponse = true
                afterWindow()
                sends()
                assertEquals(TodoState.TODO_STATE_SUGGESTED, vault.todo(TODO_ID)!!.state, "回執遺失，本機還沒套用")
                resetVault()
                assertTrue(runBlocking { editor.refreshPendingDrafts() }, "重開要補拉雲端已經收下的那一版")
                assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO_ID)!!.state)
                sync()
                runAt(atDue)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)
            }
            4 -> {
                // 07:29:59 按下完成（還在 4 秒窗）、07:30:01 復原：兩次都沒送出去，
                // 這張卡一直是已加入，07:30 照樣響一次（沒送出的動作不算數，復原不動資格）。
                seed(TodoState.TODO_STATE_SUGGESTED)
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                sync()
                afterWindow()
                sends()
                sync()
                clock.now = ZonedDateTime.of(due, LocalTime.of(7, 29, 59), taipei).toInstant().toEpochMilli()
                val complete = requireNotNull(editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_COMPLETE))
                sync()
                assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO_ID)!!.state, "等復原的完成還沒寫進本機")
                clock.now = ZonedDateTime.of(due, LocalTime.of(7, 30, 1), taipei).toInstant().toEpochMilli()
                assertTrue(editor.undo(complete))
                sync()
                runAt(clock.now + minutesAfter * 60_000L)
                assertEquals(listOf(TODO_ID to due.toString()), notifier.deliveries)
            }
            5 -> {
                // 版本衝突：補拉回雲端的 DONE，放棄那一筆稍後、再按一次（新的 id、新的 base）。
                // 稍後套在 DONE 上，不回到已加入、不誤響。
                // 衝突那一筆不能用同一個 id 再送（雲端把拒絕回執存起來，重送只會拿回同一張）。
                seed(TodoState.TODO_STATE_ADDED)
                val snoozeId = requireNotNull(
                    editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000),
                )
                sync()
                api.conflictEveryThing = true
                api.revision = 2
                api.draft = draft(todo(TODO_ID), TodoState.TODO_STATE_DONE, due, 2)
                afterWindow()
                sends()
                val stopped = editor.onlineTodoAction(TODO_ID)!!
                assertEquals(OnlineActionPhase.FAILED, stopped.phase)
                assertEquals(MutationRejection.VERSION_CONFLICT, stopped.rejection)

                api.conflictEveryThing = false
                assertTrue(runBlocking { editor.refreshPendingDrafts() }, "先補拉回雲端的 DONE")
                sync()
                assertEquals(TodoState.TODO_STATE_DONE, vault.todo(TODO_ID)!!.state)

                assertTrue(editor.discardOnlineTodoAction(snoozeId) != null, "放棄被衝突擋住的那一筆")
                val again = requireNotNull(
                    editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = clock.now + 60_000),
                ) { "放棄後可以再按一次稍後" }
                afterWindow()
                sends()
                sync()
                assertEquals(listOf(again), api.appliedIds, "只有新的那一筆真的套用")
                assertTrue(vault.todo(TODO_ID)!!.state != TodoState.TODO_STATE_ADDED, "不回到已加入")
                assertEquals(TodoState.TODO_STATE_SNOOZED, vault.todo(TODO_ID)!!.state)
                runAt(atDue)
                assertEquals(emptyList<Pair<String, String>>(), notifier.deliveries)
            }
            else -> {
                // 07:30 以後才加入：直接 SKIPPED，不補響。
                seed(TodoState.TODO_STATE_SUGGESTED)
                clock.now = ZonedDateTime.of(due, LocalTime.of(7, 31), taipei).toInstant().toEpochMilli()
                editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_ADD)
                afterWindow()
                sends()
                sync()
                assertEquals(TodoState.TODO_STATE_ADDED, vault.todo(TODO_ID)!!.state)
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

    /** 復原最新按下的那一筆連網動作（4 秒窗內才有東西可復原；送出去就只能放棄）。 */
    private fun undoNewest(editor: DraftEditor) {
        val newest = listOf(TODO_A, TODO_B)
            .mapNotNull { editor.onlineTodoAction(it) }
            .maxByOrNull { it.notBefore }
            ?: return
        editor.undoOnlineTodoAction(newest.clientMutationId)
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
        /** 票 #432：早上一天只有一則。響過哪幾天、那一則裡現在還有哪幾件。 */
        private val rangOn = mutableMapOf<LocalDate, Long>()
        private var noticeDay: LocalDate? = null
        private val shown = mutableSetOf<Pair<String, String>>()

        /** 場景用：只看目前卡片，不改舊日期（場景的改期都由回執補拉處理）。 */
        fun sync(vault: Vault, nowMs: Long, zone: ZoneId) {
            for (todo in vault.allTodos()) write(null, todo, nowMs, zone)
        }

        fun write(previous: TodoCard?, current: TodoCard, nowMs: Long, zone: ZoneId) {
            val id = current.todoId
            val date = dueDateOf(current, zone)?.toString()
            val oldDate = previous?.let { dueDateOf(it, zone)?.toString() }
            if (oldDate != null && oldDate != date && (id to oldDate) !in delivered) eligible.remove(id to oldDate)
            if (previous?.state == TodoState.TODO_STATE_SNOOZED && oldDate == date &&
                current.state == TodoState.TODO_STATE_ADDED && date != null && nowMs >= at(date, zone)
            ) {
                // 稍後到期後才重新加入（#29）：稍後期間已過的 07:30 不補響。連網送出（#112）後，
                // 卡片在送出成功或補拉那一步才變回已加入，看的是卡片的變化，不是哪一步按的。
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
            val today = now.toLocalDate()
            // 做完、移除、改期的先從貼著的那一則拿掉。
            shown.retainAll(
                todos.filter { it.state == TodoState.TODO_STATE_ADDED }
                    .mapNotNull { todo -> dueDateOf(todo, zone)?.let { todo.todoId to it.toString() } }
                    .toSet(),
            )
            val result = mutableListOf<Pair<String, String>>()
            val ready = mutableListOf<Pair<String, String>>()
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
                    else -> ready += key
                }
            }
            if (ready.isEmpty()) return result
            val rang = today in rangOn
            when {
                // 今天已經響過：還貼著就併進去，滑掉或收掉了就不再打擾。
                rang && noticeDay == today && shown.isNotEmpty() -> result += ready
                rang -> for (key in ready) eligible[key] = false
                // 21:00 起不響；換時區後這支手機「今天」已經響過也不響。
                now.hour >= 21 || rangOn.values.any { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today } -> Unit
                else -> {
                    rangOn[today] = nowMs
                    noticeDay = today
                    shown.clear()
                    result += ready
                }
            }
            shown += result
            delivered += result
            return result
        }

        private fun at(date: String, zone: ZoneId): Long =
            LocalDate.parse(date).atTime(7, 30).atZone(zone).toInstant().toEpochMilli()
    }

    private class RecordingNotifier : DueReminderNotifier {
        val deliveries = mutableListOf<Pair<String, String>>()
        private var visible: MorningNotice? = null

        override fun notify(notice: MorningNotice) {
            // 一天一則、系統 ONLY_ALERT_ONCE：同一天重貼只換內容，新出現的那幾件才算提醒到。
            val before = visible?.takeIf { it.day == notice.day }?.due.orEmpty().map { it.todoId to it.dueDate }.toSet()
            deliveries += notice.due.map { it.todoId to it.dueDate } - before
            visible = notice
        }

        override fun showing(day: String): Boolean = visible?.day == day

        override fun dismiss(day: String) {
            if (visible?.day == day) visible = null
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

private fun dueDateOf(todo: TodoCard, zone: ZoneId): LocalDate? {
    val raw = todo.due.dueDate
    if (raw.isNotBlank()) return runCatching { LocalDate.parse(raw) }.getOrNull()
    if (!todo.due.hasDueAt()) return null
    return Instant.ofEpochSecond(todo.due.dueAt.seconds, todo.due.dueAt.nanos.toLong()).atZone(zone).toLocalDate()
}
