package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.LegacyWriteDrain
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking

/** 期限提醒的純規則：07:30、只補當天、改了期限舊的不響、沒有權限不補。 */
class DueReminderTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val date: LocalDate = LocalDate.of(2026, 12, 14)

    private fun at(hour: Int, minute: Int, day: LocalDate = date): Long =
        ZonedDateTime.of(day, java.time.LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

    private fun todo(
        id: String = "todo_1",
        initialState: TodoState = TodoState.TODO_STATE_ADDED,
        dueDate: String? = date.toString(),
        dueAt: Long? = null,
        title: String = "",
        snoozedUntilMs: Long? = null,
    ) = todoCard {
        workspaceId = "ws_test"
        todoId = id
        draftId = "draft_test"
        text = "整理欄位對照表"
        this.state = initialState
        reminderTitle = title
        due = todoDue {
            this.state = if (dueDate == null && dueAt == null) TodoDueState.TODO_DUE_STATE_PENDING else TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate?.let { this.dueDate = it }
            dueAt?.let { this.dueAt = timestampFromEpochMillis(it) }
        }
        snoozedUntilMs?.let { snoozedUntil = timestampFromEpochMillis(it) }
        revision = 1
    }

    @Test
    fun `期限當天 07_30 響一次，響過就不再響`() {
        val record = listOf(DueReminderRecord("todo_1", date.toString(), DueReminderState.PENDING))

        val before = DueReminder.plan(listOf(todo()), emptyList(), at(7, 29), zone)
        assertEquals(listOf("todo_1"), before.start.map { it.todoId })
        assertTrue(before.fire.isEmpty())
        assertEquals(at(7, 30), before.nextAtMs)

        val due = DueReminder.plan(listOf(todo()), record, at(7, 30), zone)
        assertEquals(listOf("todo_1"), due.fire.map { it.todoId })
        assertNull(due.nextAtMs)

        val shown = DueReminder.plan(listOf(todo()), listOf(record.single().copy(state = DueReminderState.SHOWN)), at(9, 0), zone)
        assertTrue(shown.fire.isEmpty() && shown.start.isEmpty() && shown.skip.isEmpty())
    }

    @Test
    fun `下午才把期限改成今天：直接跳過，不立刻響`() {
        val plan = DueReminder.plan(listOf(todo()), emptyList(), at(15, 0), zone)
        assertTrue(plan.fire.isEmpty())
        assertEquals(listOf("todo_1"), plan.skip.map { it.todoId })
    }

    @Test
    fun `07_30 關機、同一天稍後開機補響一次；隔天不補`() {
        val record = listOf(DueReminderRecord("todo_1", date.toString(), DueReminderState.PENDING))
        assertEquals(listOf("todo_1"), DueReminder.plan(listOf(todo()), record, at(9, 0), zone).fire.map { it.todoId })
        assertEquals(
            listOf("todo_1"),
            DueReminder.plan(listOf(todo()), record, at(8, 0, date.plusDays(1)), zone).skip.map { it.todoId },
        )
    }

    @Test
    fun `完成、移除、稍後與還沒決定都不提醒；已加入的稍後照樣照期限響`() {
        val notAdded = listOf(
            TodoState.TODO_STATE_SUGGESTED,
            TodoState.TODO_STATE_DONE,
            TodoState.TODO_STATE_DISMISSED,
            TodoState.TODO_STATE_SNOOZED,
        ).map { state -> DueReminder.plan(listOf(todo(initialState = state)), emptyList(), at(7, 0), zone) }
        assertTrue(notAdded.all { it.start.isEmpty() && it.fire.isEmpty() && it.skip.isEmpty() })

        val addedSnoozed = DueReminder.plan(listOf(todo(snoozedUntilMs = at(12, 0))), emptyList(), at(7, 0), zone)
        assertEquals(listOf("todo_1"), addedSnoozed.start.map { it.todoId })
    }

    @Test
    fun `只有 due_at 的待辦先換成手機時區的日期`() {
        val dueAt = java.time.Instant.parse("2026-12-14T23:30:00Z").toEpochMilli()
        val card = todo(dueDate = null, dueAt = dueAt)
        assertEquals(LocalDate.of(2026, 12, 15), DueReminder.dueDateOf(card, zone))
        assertEquals(LocalDate.of(2026, 12, 14), DueReminder.dueDateOf(card, ZoneId.of("UTC")))

        // 台北時間已經是 12/15：12/15 07:30 才響，不是 12/14。
        val atTaipei = DueReminder.plan(listOf(card), emptyList(), at(7, 0, LocalDate.of(2026, 12, 15)), zone)
        assertEquals("2026-12-15", atTaipei.start.single().dueDate)
        assertEquals(at(7, 30, LocalDate.of(2026, 12, 15)), atTaipei.nextAtMs)
    }

    @Test
    fun `改了期限：舊日期不再排且通知要收掉，新日期照同一條規則`() {
        val records = listOf(DueReminderRecord("todo_1", "2026-12-13", DueReminderState.PENDING))
        val plan = DueReminder.plan(listOf(todo(dueDate = date.toString())), records, at(7, 0), zone)
        assertEquals(listOf(DueReminderKey("todo_1", "2026-12-13")), plan.cancel)
        assertEquals("2026-12-14", plan.start.single().dueDate)
    }

    @Test
    fun `鎖定畫面標題用短主題，模型沒給就用通用句`() {
        assertEquals("整理 POS 欄位對照表", DueReminder.titleOf(todo(title = "整理 POS 欄位對照表")))
        assertEquals(DueReminder.FALLBACK_TITLE, DueReminder.titleOf(todo(title = "  ")))
    }

    @Test
    fun `同一天多件各排一列`() {
        val plan = DueReminder.plan(listOf(todo("a"), todo("b")), emptyList(), at(7, 0), zone)
        assertEquals(listOf("a", "b"), plan.start.map { it.todoId })
        assertEquals(2, plan.start.map { it.key }.toSet().size)
    }

    @Test
    fun `響之前先發通知再標 SHOWN；沒有權限標 SKIPPED 且不補`() {
        val clock = FixedClock(at(7, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        vault.putDueReminder("todo_1", date.toString(), DueReminderState.PENDING)
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        var allowed = true
        val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { allowed })

        allowed = false
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)
        assertEquals(DueReminderState.SKIPPED, vault.dueReminders().single().state)
        assertNull(alarms.at)

        // 之後才給權限也不補響。
        allowed = true
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)
        assertEquals(DueReminderState.SKIPPED, vault.dueReminders().single().state)
    }

    @Test
    fun `通知先發、標記前當掉：重跑用同一個 tag 換掉，仍然只有一則`() {
        val clock = FixedClock(at(7, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        vault.putDueReminder("todo_1", date.toString(), DueReminderState.PENDING)
        val notifier = FakeNotifier().apply { failOnce = true }
        val alarms = FakeAlarms()
        val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { true })

        runCatching { coordinator.run() }
        assertEquals(DueReminderState.PENDING, vault.dueReminders().single().state, "當掉時不能先標 SHOWN")

        coordinator.run()
        assertEquals(2, notifier.attempts)
        assertEquals(1, notifier.visible.size)
        assertEquals(DueReminderState.SHOWN, vault.dueReminders().single().state)
    }

    @Test
    fun `響之前再核對 Vault：剛被完成的那件不響`() {
        val clock = FixedClock(at(7, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo("a"), todo("b")))
        vault.putDueReminder("a", date.toString(), DueReminderState.PENDING)
        vault.putDueReminder("b", date.toString(), DueReminderState.PENDING)
        val notifier = FakeNotifier().apply {
            afterNotify = { vault.saveTodo(vault.todo("b")!!.toBuilder().setState(TodoState.TODO_STATE_DONE).build()) }
        }
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()

        assertEquals(listOf("a"), notifier.delivered)
        assertEquals(DueReminderState.PENDING, vault.dueReminders().single { it.todoId == "b" }.state)
    }

    @Test
    fun `期限在第一次排程前就設好，程序被殺後 07_30 仍要補響`() {
        // 06:30 加入時就把提醒資格寫進同一個交易；背景排程還沒跑就被殺，重啟後不能當成「太晚設定」。
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        clock.now = at(7, 30) + 1_000
        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    @Test
    fun `重排鬧鐘直接更新，中途被殺也不先取消`() {
        val clock = FixedClock(at(6, 0))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val alarms = FakeAlarms()
        val coordinator = DueReminderCoordinator(vault, FakeNotifier(), alarms, clock, { zone }, { true })
        coordinator.run()
        assertEquals(at(7, 30), alarms.at)

        alarms.failSchedule = true
        assertThrows(IllegalStateException::class.java) { coordinator.run() }
        // 沒有先 cancel：排程失敗時舊鬧鐘還在，不會兩頭空。
        assertEquals(at(7, 30), alarms.at)
        assertEquals(0, alarms.cancelCalls)
    }

    @Test
    fun `改期再改回今天，過了 07_30 不會補響`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        coordinator.run()

        val tomorrow = date.plusDays(1).toString()
        vault.saveTodo(todo(dueDate = tomorrow))
        coordinator.run()
        clock.now = at(8, 30)
        vault.saveTodo(todo())
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)
    }

    @Test
    fun `回覆已送出但新期限還沒補拉：舊日期最多響一次，補拉後改響新日期`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        clock.now = at(7, 30)
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        coordinator.run()
        assertEquals(listOf("todo_1"), notifier.delivered)
        coordinator.run()
        assertEquals(1, notifier.delivered.size)

        // 補拉成功後卡片換到新日期：舊日期已響過不重響，新日期有自己的資格。
        vault.saveTodo(todo(dueDate = date.plusDays(1).toString()))
        clock.now = at(7, 30) + 86_400_000
        coordinator.run()
        assertEquals(2, notifier.delivered.size)
    }

    @Test
    fun `完成後 4 秒內復原，原本的提醒資格還在`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        coordinator.run()
        vault.saveTodo(todo(initialState = TodoState.TODO_STATE_DONE))
        vault.saveTodo(todo())
        clock.now = at(7, 30)
        coordinator.run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    @Test
    fun `加入後 4 秒內收回，之後再加入不會補響`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo(initialState = TodoState.TODO_STATE_SUGGESTED)))
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        coordinator.run()
        vault.saveTodo(todo())
        vault.saveTodo(todo(initialState = TodoState.TODO_STATE_SUGGESTED))
        clock.now = at(8, 0)
        vault.saveTodo(todo())
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)
    }

    @Test
    fun `離線加入後跨過 07_30 完成再復原，原本的資格仍要補響`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo(initialState = TodoState.TODO_STATE_SUGGESTED)))
        vault.saveTodo(todo())
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        coordinator.run()
        clock.now = at(7, 29).let { it + 59_000 }
        vault.saveTodo(todo(initialState = TodoState.TODO_STATE_DONE))
        clock.now = at(7, 30) + 1_000
        vault.saveTodo(todo())
        coordinator.run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    @Test
    fun `07_30 後才收到加入回執，不會把先前的資格重設成太晚`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo(initialState = TodoState.TODO_STATE_SUGGESTED)))
        vault.saveTodo(todo())
        clock.now = at(7, 30) + 1_000
        // 回執／補拉把同一張卡再寫一次：日期與狀態沒變，資格仍是 06:30 那次。
        vault.saveDraft(draftWith(todo()))
        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(listOf("todo_1"), notifier.delivered)
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(1, notifier.delivered.size)
    }

    @Test
    fun `已響的日期改走再改回，不重響`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        clock.now = at(7, 30)
        coordinator.run()
        assertEquals(listOf("todo_1"), notifier.delivered)
        vault.saveTodo(todo(dueDate = date.plusDays(1).toString()))
        vault.saveTodo(todo())
        coordinator.run()
        assertEquals(1, notifier.delivered.size)
        assertEquals(DueReminderState.SHOWN, vault.dueReminders().single { it.dueDate == date.toString() }.state)
    }

    @Test
    fun `補拉後期限變了：舊鬧鐘取消，新鬧鐘排上`() {
        val clock = FixedClock(at(6, 0))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { true })
        coordinator.run()
        assertEquals(at(7, 30), alarms.at)

        // 補拉換到新日期：舊日期的不再排、通知收掉，新日期照同一條 07:30 規則。
        vault.saveDraft(draftWith(todo(dueDate = date.plusDays(1).toString())))
        coordinator.run()
        assertEquals(at(7, 30, date.plusDays(1)), alarms.at)
        assertTrue(notifier.visible.keys.none { it.endsWith(date.toString()) })
        assertEquals(
            listOf(DueReminderRecord("todo_1", date.plusDays(1).toString(), DueReminderState.PENDING)),
            vault.dueReminders(),
        )
    }

    @Test
    fun `下一個鬧鐘只排一個，完成的待辦會被收掉`() {
        val clock = FixedClock(at(6, 0))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo("a"), todo("b", dueDate = date.plusDays(1).toString())))
        val notifier = FakeNotifier()
        val alarms = FakeAlarms()
        DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { true }).run()

        assertEquals(at(7, 30), alarms.at)
        assertEquals(1, alarms.scheduled.filterNotNull().size)
        assertTrue(notifier.visible.isEmpty())
    }

    /** 一筆壞掉的本機待辦只丟那一筆，其他待辦照常提醒。 */
    @Test
    fun `一筆待辦資料壞掉其他照常提醒`() {
        val clock = FixedClock(at(6, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        vault.queries.insertTodoCard(
            todo_id = "broken",
            draft_id = "draft_test",
            state = TodoState.TODO_STATE_ADDED.name,
            snoozed_until = null,
            revision = 1,
            payload_json = "{ not a todo",
        )
        clock.now = at(7, 30)
        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    @Test
    fun `改期限後會不會再響一次只問提醒規則`() {
        // 未來的新期限：那天 07:30 會再響一次。
        assertTrue(DueReminder.willRemindAgain(todo(dueDate = "2026-12-23"), emptyList(), at(8, 0), zone))
        // 改成今天而且還沒 07:30：今天稍後仍會響。
        assertTrue(DueReminder.willRemindAgain(todo(), emptyList(), at(7, 0), zone))
        // 改成今天但已過 07:30：不補響。
        assertTrue(!DueReminder.willRemindAgain(todo(), emptyList(), at(8, 0), zone))
        // 改成過去：不補響。
        assertTrue(!DueReminder.willRemindAgain(todo(dueDate = "2026-12-13"), emptyList(), at(8, 0), zone))
        // 那天已經響過：不再響。
        assertTrue(
            !DueReminder.willRemindAgain(
                todo(),
                listOf(DueReminderRecord("todo_1", date.toString(), DueReminderState.SHOWN)),
                at(8, 0),
                zone,
            ),
        )
        // 已經排在那天（還沒響）：還是會響。
        assertTrue(
            DueReminder.willRemindAgain(
                todo(dueDate = "2026-12-15"),
                listOf(DueReminderRecord("todo_1", "2026-12-15", DueReminderState.PENDING)),
                at(8, 0),
                zone,
            ),
        )
        // 已跳過：不再響。
        assertTrue(
            !DueReminder.willRemindAgain(
                todo(),
                listOf(DueReminderRecord("todo_1", date.toString(), DueReminderState.SKIPPED)),
                at(7, 0),
                zone,
            ),
        )
        // 完成的不再提醒。
        assertTrue(
            !DueReminder.willRemindAgain(
                todo(initialState = TodoState.TODO_STATE_DONE, dueDate = "2026-12-23"),
                emptyList(),
                at(8, 0),
                zone,
            ),
        )
    }

    @Test
    fun `已完成的待辦即使提醒紀錄還留著也不說會再提醒`() {
        // Vault 在完成時刻意留下 PENDING 紀錄，讓 4 秒復原還能補響；查「會不會再響」要跟 plan 完全一致。
        val done = todo(initialState = TodoState.TODO_STATE_DONE, dueDate = "2026-12-23")
        val records = listOf(DueReminderRecord("todo_1", "2026-12-23", DueReminderState.PENDING))
        assertNull(DueReminder.plan(listOf(done), records, at(8, 0), zone).nextAtMs, "完成的待辦不排下一次")
        assertTrue(
            !DueReminder.willRemindAgain(done, records, at(8, 0), zone),
            "不能說已完成的待辦會再提醒",
        )
    }

    /** 完成後復原跨過 07:30：完成只是暫時的，復原後原本那天的提醒仍要補響。 */
    @Test
    fun `07_30 前一秒按完成、過了 07_30 才復原，原本那天的提醒仍要響`() {
        val clock = FixedClock(at(7, 29) + 59_000)
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val editor = DraftEditor(vault, FakeCloudApi(), clock, {}, timezone = { "Asia/Taipei" }) { "cm_complete_before_0730" }
        val id = editor.todoAction("todo_1", TodoActionKind.TODO_ACTION_KIND_COMPLETE)!!

        clock.now = at(7, 30) + 1_000
        assertTrue(editor.undo(id))

        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    /** 移除後 4 秒內復原跨過 07:30：移除只是暫時的，復原後原本那天的提醒仍要補響。 */
    @Test
    fun `07_30 前按移除、過了 07_30 才復原，今天的提醒要補響一次`() {
        val clock = FixedClock(at(7, 29) + 59_000)
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val editor = DraftEditor(vault, FakeCloudApi(), clock, {}, timezone = { "Asia/Taipei" }) { "cm_remove_before_0730" }
        val id = editor.todoAction("todo_1", TodoActionKind.TODO_ACTION_KIND_REMOVE)!!

        clock.now = at(7, 30) + 1_000
        assertTrue(editor.undo(id))

        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    /** 稍後在 4 秒內復原等於沒有按過：跨過 07:30 也跟完成／移除一樣要補響。 */
    @Test
    fun `07_30 前按稍後、過了 07_30 才復原，今天的提醒要補響一次`() {
        val clock = FixedClock(at(7, 29) + 59_000)
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo(id = "todo_1")))
        val editor = DraftEditor(vault, FakeCloudApi(), clock, {}, timezone = { "Asia/Taipei" }) { "cm_snooze_undo_after_0730" }
        val id = editor.todoAction("todo_1", TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = at(7, 40))!!

        clock.now = at(7, 30) + 1_000
        assertTrue(editor.undo(id))

        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(listOf("todo_1"), notifier.delivered)
    }

    /** 稍後跨過 07:30 才到期重新出現：只是回到眼前，不補響已經過去的今天提醒。 */
    @Test
    fun `07_30 前按稍後、稍後時間到才重新出現，不補響`() {
        val clock = FixedClock(at(7, 29) + 59_000)
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        val wake = at(7, 40)
        // 稍後已由雲端收下（票 #108 之後本機等回覆才換狀態）：提醒邏輯看的是收下後的卡片。
        vault.saveTodo(todo(initialState = TodoState.TODO_STATE_SNOOZED, snoozedUntilMs = wake))

        clock.now = wake + 1_000
        // 稍後時間到：草稿清單重新看得到這一件（回到還沒決定），提醒卻不能補響。
        val visible = TodoSnooze.visible(listOf(vault.todo("todo_1")!!), clock.now)
        assertEquals(listOf("todo_1"), visible.map { it.todoId })

        val notifier = FakeNotifier()
        DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true }).run()
        assertEquals(emptyList<String>(), notifier.delivered)
        assertEquals(
            emptyList<String>(),
            DueReminder.plan(listOf(vault.todo("todo_1")!!), vault.dueReminders(), clock.now, zone).fire.map { it.todoId },
        )
    }

    /** 通知列上那一則沿用同一個 cancel：收起來就收掉，已響過的復原也不重貼。 */
    @Test
    fun `按稍後或移除會收掉通知列那一則，已響過復原也不重貼`() {
        val clock = FixedClock(at(7, 30))
        val vault = testVault(clock)
        vault.saveDraft(draftWith(todo()))
        vault.putDueReminder("todo_1", date.toString(), DueReminderState.PENDING)
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })
        coordinator.run()
        assertEquals(listOf("todo_1"), notifier.delivered)
        assertTrue(notifier.visible.isNotEmpty())

        // 移除已由雲端收下：提醒看的是收下後的卡片，通知列要跟著收掉。
        vault.saveTodo(vault.todo("todo_1")!!.toBuilder().setState(TodoState.TODO_STATE_DISMISSED).build())
        coordinator.run()
        assertTrue(notifier.visible.isEmpty(), "移除後通知列要收掉")

        // 4 秒內復原：卡片回到原狀，已經響過的那一則不重貼。
        vault.saveTodo(vault.todo("todo_1")!!.toBuilder().setState(TodoState.TODO_STATE_ADDED).build())
        coordinator.run()
        assertEquals(1, notifier.delivered.size, "已響過的復原不重貼")
        assertTrue(notifier.visible.isEmpty())
    }

    /** PR #55 審查 repro1：稍後到期後真的按「加入待辦」（TODO_ACTION_KIND_ADD）重新加入，不補響。 */
    @Test
    fun `07_30 前按稍後、過了 07_30 稍後到期重新加入不補響`() {
        val clock = FixedClock(at(7, 29) + 59_000)
        val vault = testVault(clock)
        val api = FakeCloudApi().apply { revision = 1 }
        vault.saveDraft(draftWith(todo(id = "todo_1")))
        api.draft = vault.draft("draft_test")
        val editor = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" })
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })

        val wake = at(7, 40)
        requireNotNull(editor.startOnlineTodoAction("todo_1", TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = wake, onlineNow = true))
        coordinator.run()

        // 07:30 到達、4 秒窗結束，稍後送出到雲端；這時還不能響。
        clock.now = at(7, 30) + 5_000
        runBlocking { editor.flushOnlineTodoActions() }
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)

        // 07:40:01 稍後到期：草稿頁回到 SUGGESTED，使用者按「加入待辦」。
        clock.now = wake + 1_000
        assertEquals(
            TodoState.TODO_STATE_SUGGESTED,
            TodoSnooze.visible(listOf(vault.todo("todo_1")!!), clock.now).single().state,
        )
        // 加入待辦已由雲端收下：卡片回到 ADDED，稍後欄位清掉。
        vault.saveTodo(
            vault.todo("todo_1")!!.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build(),
        )
        assertEquals(TodoState.TODO_STATE_ADDED, vault.todo("todo_1")!!.state)

        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)
    }

    /** PR #55 審查 repro1b：真實 nextMondayAtNine 時間軸，週五稍後到週一 09:00 後重新加入，不補響。 */
    @Test
    fun `週五按稍後到週一 09_00 後重新加入不補響`() {
        val friday = LocalDate.of(2026, 12, 11)
        val clock = FixedClock(at(10, 0, friday))
        val vault = testVault(clock)
        val api = FakeCloudApi().apply { revision = 1 }
        vault.saveDraft(draftWith(todo(id = "todo_1")))
        api.draft = vault.draft("draft_test")
        val editor = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" })
        val sender = LegacyWriteDrain(
            vault = vault,
            api = api,
            clock = clock,
            onReceipt = { mutation, receipt -> editor.applyReceipt(mutation, receipt) },
            onRejected = { mutation, revision -> editor.onMutationRejected(mutation, revision) },
        )
        val notifier = FakeNotifier()
        val coordinator = DueReminderCoordinator(vault, notifier, FakeAlarms(), clock, { zone }, { true })

        val mondayNine = at(9, 0, date)
        requireNotNull(editor.startOnlineTodoAction("todo_1", TodoActionKind.TODO_ACTION_KIND_SNOOZE, snoozeUntilMs = mondayNine, onlineNow = true))
        clock.now += 4_000
        runBlocking { editor.flushOnlineTodoActions() }

        clock.now = at(7, 30, date)
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)

        clock.now = at(9, 1, date)
        // 加入待辦已由雲端收下：卡片回到 ADDED，稍後欄位清掉。
        vault.saveTodo(
            vault.todo("todo_1")!!.toBuilder()
                .setState(TodoState.TODO_STATE_ADDED)
                .clearSnoozedUntil()
                .build(),
        )
        coordinator.run()
        assertEquals(emptyList<String>(), notifier.delivered)
    }

    private fun draftWith(vararg todos: com.toptomcruise.missy.v2.TodoCard) =
        com.toptomcruise.missy.v2.Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_test")
            .setRecordingId("rec_test")
            .setRevision(1)
            .addAllTodos(todos.toList())
            .build()

    private class FakeNotifier : DueReminderNotifier {
        val delivered = mutableListOf<String>()
        val visible = mutableMapOf<String, DueReminderItem>()
        var attempts = 0
        var failOnce = false
        var afterNotify: (() -> Unit)? = null

        override fun notify(item: DueReminderItem) {
            attempts++
            if (failOnce) {
                failOnce = false
                throw IllegalStateException("當在通知與標記之間")
            }
            delivered += item.todoId
            visible["due:${item.todoId}:${item.dueDate}"] = item
            afterNotify?.invoke()
        }

        override fun cancel(todoId: String, dueDate: String) {
            visible.remove("due:$todoId:$dueDate")
        }
    }

    private class FakeAlarms : DueReminderAlarms {
        var at: Long? = null
        var failSchedule = false
        var cancelCalls = 0
        val scheduled = mutableListOf<Long?>()

        override fun scheduleAt(epochMs: Long) {
            if (failSchedule) error("排程中途被殺")
            at = epochMs
            scheduled += epochMs
        }

        override fun cancel() {
            cancelCalls++
            at = null
            scheduled += null
        }
    }
}
