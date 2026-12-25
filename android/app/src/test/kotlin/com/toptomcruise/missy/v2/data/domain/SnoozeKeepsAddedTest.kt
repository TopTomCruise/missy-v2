package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.draft.TodoActionAvailability
import com.toptomcruise.missy.v2.data.draft.UndoWindow
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.draft.toEpochMs
import com.toptomcruise.missy.v2.data.net.ApiException
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.undo
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 票 #329：已加入的待辦按稍後仍是已加入，只是清單先收起來；07:30 提醒照響。 */
class SnoozeKeepsAddedTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val due: LocalDate = LocalDate.of(2026, 12, 16)

    private fun at(hour: Int, minute: Int, day: LocalDate = due): Long =
        ZonedDateTime.of(day, LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

    @Test
    fun `已加入按稍後，時間到回來仍是已加入，不用再按一次`() {
        val phone = Phone(at(10, 0, due.minusDays(2)))
        val wake = at(12, 0, due.minusDays(2))

        phone.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, wake)

        assertEquals(TodoState.TODO_STATE_ADDED, phone.card().state)
        assertEquals(emptyList<String>(), phone.listed().map { it.todoId })

        phone.clock.now = wake
        val back = phone.listed().single()
        assertEquals(TodoState.TODO_STATE_ADDED, back.state)
        assertFalse(back.hasSnoozedUntil())
        assertFalse(phone.can().add, "不用再按加入")
        assertTrue(phone.can().snooze, "喚回後可以再稍後")
    }

    @Test
    fun `稍後後期限當天早上到了，不管喚回了沒，07_30 照樣提醒一次`() {
        for (wake in listOf(at(9, 0, due.minusDays(1)), at(9, 0, due.plusDays(5)))) {
            val phone = Phone(at(10, 0, due.minusDays(2)))
            phone.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, wake)

            phone.runAt(at(7, 30))
            phone.runAt(at(9, 30))

            assertEquals(listOf(ID to due.toString()), phone.notified, "喚回時間 $wake")
        }
    }

    @Test
    fun `期限當天 07_30 前按稍後，07_30 照樣提醒一次`() {
        val phone = Phone(at(7, 0))
        phone.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(17, 0))

        phone.runAt(at(7, 30))
        phone.runAt(at(17, 0))

        assertEquals(listOf(ID to due.toString()), phone.notified)
        assertEquals(TodoState.TODO_STATE_ADDED, phone.listed().single().state)
    }

    @Test
    fun `期限當天 07_30 後按稍後不補響，時間到照樣回到清單`() {
        // 07:30 已經響過才按。
        val rang = Phone(at(7, 0))
        rang.runAt(at(7, 30))
        rang.clock.now = at(8, 0)
        rang.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(17, 0))
        rang.runAt(at(17, 0))
        assertEquals(listOf(ID to due.toString()), rang.notified)
        assertEquals(listOf(ID), rang.listed().map { it.todoId })

        // 07:30 之後才第一次看到這張卡：本來就不響，按稍後也不會多響。
        val late = Phone(at(8, 0))
        late.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(17, 0))
        late.runAt(at(17, 0))
        assertEquals(emptyList<Pair<String, String>>(), late.notified)
        assertEquals(listOf(ID), late.listed().map { it.todoId })
    }

    @Test
    fun `還沒加入按稍後，時間到回到還沒決定，不提醒`() {
        val phone = Phone(at(10, 0, due.minusDays(2)), card(TodoState.TODO_STATE_SUGGESTED))
        phone.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(12, 0, due.minusDays(2)))
        assertEquals(TodoState.TODO_STATE_SNOOZED, phone.card().state)

        phone.runAt(at(7, 30))

        assertEquals(TodoState.TODO_STATE_SUGGESTED, phone.listed().single().state)
        assertEquals(emptyList<Pair<String, String>>(), phone.notified)
    }

    @Test
    fun `稍後之後改期限，新期限當天提醒一次`() {
        val phone = Phone(at(10, 0, due.minusDays(2)))
        val next = due.plusDays(3)
        phone.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(9, 0, due.plusDays(9)))
        phone.api.replyDue = { next.toString() }
        phone.press(TodoActionKind.TODO_ACTION_KIND_REPLY, reply = "改到週六")

        phone.runAt(at(7, 30))
        phone.runAt(at(7, 30, next))
        phone.runAt(at(9, 30, next))

        assertEquals(listOf(ID to next.toString()), phone.notified)
    }

    @Test
    fun `稍後之後完成或移除，不提醒`() {
        for (kind in listOf(TodoActionKind.TODO_ACTION_KIND_COMPLETE, TodoActionKind.TODO_ACTION_KIND_REMOVE)) {
            val phone = Phone(at(10, 0, due.minusDays(2)))
            phone.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(9, 0, due.plusDays(5)))
            phone.press(kind)

            phone.runAt(at(7, 30))

            assertEquals(emptyList<Pair<String, String>>(), phone.notified, kind.name)
        }
    }

    @Test
    fun `稍後按復原，跟按之前完全一樣`() {
        val phone = Phone(at(7, 0))
        phone.runAt(at(7, 0))
        val before = phone.card()
        val records = phone.vault.dueReminders()

        val id = requireNotNull(
            phone.editor.startOnlineTodoAction(ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(17, 0), onlineNow = true),
        )
        assertTrue(phone.editor.undo(id))

        assertEquals(before, phone.card())
        assertEquals(records, phone.vault.dueReminders())
        assertEquals(before, phone.editor.displayTodo(phone.card()))
        phone.runAt(at(7, 30))
        assertEquals(listOf(ID to due.toString()), phone.notified)
    }

    @Test
    fun `稍後中的已加入待辦，能做的事跟一般已加入一樣，只差不能重複稍後`() {
        val normal = Phone(at(10, 0, due.minusDays(2)))
        val snoozing = Phone(at(10, 0, due.minusDays(2)))
        snoozing.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(9, 0, due.plusDays(5)))

        assertEquals(normal.can().copy(snooze = false), snoozing.can())
    }

    @Test
    fun `稍後中的已加入待辦再完成、移除、改期限、改內容、復原，結果跟一般已加入一樣`() {
        val actions: List<Pair<String, Phone.() -> Unit>> = listOf(
            "完成" to { press(TodoActionKind.TODO_ACTION_KIND_COMPLETE) },
            "移除" to { press(TodoActionKind.TODO_ACTION_KIND_REMOVE) },
            "改期限" to {
                api.replyDue = { due.plusDays(3).toString() }
                press(TodoActionKind.TODO_ACTION_KIND_REPLY, reply = "改到週六")
            },
            "改內容" to { press(TodoActionKind.TODO_ACTION_KIND_UPDATE_TEXT, text = "改過的內容") },
            "完成後復原" to {
                val id = requireNotNull(editor.startOnlineTodoAction(ID, TodoActionKind.TODO_ACTION_KIND_COMPLETE, onlineNow = true))
                assertTrue(editor.undo(id))
            },
        )
        for ((name, act) in actions) {
            val normal = Phone(at(10, 0, due.minusDays(2)))
            val snoozing = Phone(at(10, 0, due.minusDays(2)))
            snoozing.press(TodoActionKind.TODO_ACTION_KIND_SNOOZE, at(9, 0, due.plusDays(5)))

            normal.act()
            snoozing.act()

            val a = normal.editor.displayTodo(normal.card())
            val b = snoozing.editor.displayTodo(snoozing.card())
            assertEquals(a.state, b.state, name)
            assertEquals(a.text, b.text, name)
            assertEquals(a.due, b.due, name)
            normal.runAt(at(7, 30))
            snoozing.runAt(at(7, 30))
            assertEquals(normal.notified, snoozing.notified, name)
        }
    }

    @Test
    fun `同一個稍後因回應遺失重送一次，結果不變`() {
        val phone = Phone(at(10, 0, due.minusDays(2)))
        val wake = at(9, 0, due.plusDays(5))
        phone.api.loseNextSendResponse = true
        val id = requireNotNull(
            phone.editor.startOnlineTodoAction(ID, TodoActionKind.TODO_ACTION_KIND_SNOOZE, wake, onlineNow = true),
        )
        phone.clock.now += UndoWindow.WINDOW_MS
        runBlocking { phone.editor.flushOnlineTodoActions() }
        val once = phone.api.draft!!.getTodos(0)

        assertTrue(runBlocking { phone.editor.retryOnlineTodoAction(id) })
        runBlocking { phone.editor.flushOnlineTodoActions() }

        assertEquals(listOf(id, id), phone.api.receivedIds)
        assertEquals(listOf(id), phone.api.appliedIds)
        assertEquals(once, phone.api.draft!!.getTodos(0))
        assertEquals(TodoState.TODO_STATE_ADDED, phone.card().state)
        assertEquals(wake, phone.card().snoozedUntil.toEpochMs())
    }

    @Test
    fun `換手機拿到稍後中的已加入待辦，規則一樣`() {
        val wake = at(9, 0, due.plusDays(5))
        val phone = Phone(at(10, 0, due.minusDays(1)), card().toBuilder().setSnoozedUntil(timestampFromEpochMillis(wake)).build())

        assertEquals(emptyList<String>(), phone.listed().map { it.todoId })
        phone.runAt(at(7, 30))
        assertEquals(listOf(ID to due.toString()), phone.notified)
        phone.clock.now = wake
        assertEquals(TodoState.TODO_STATE_ADDED, phone.listed().single().state)
    }

    @Test
    fun `舊版留下的稍後狀態不動它，時間到照舊回到還沒決定`() {
        val old = card(TodoState.TODO_STATE_SNOOZED).toBuilder()
            .setSnoozedUntil(timestampFromEpochMillis(at(12, 0, due.minusDays(1)))).build()
        val phone = Phone(at(10, 0, due.minusDays(1)), old)

        phone.runAt(at(7, 30))

        assertEquals(TodoState.TODO_STATE_SNOOZED, phone.card().state)
        assertEquals(TodoState.TODO_STATE_SUGGESTED, phone.listed().single().state)
        assertEquals(emptyList<Pair<String, String>>(), phone.notified)
    }

    private fun card(state: TodoState = TodoState.TODO_STATE_ADDED): TodoCard = todoCard {
        workspaceId = "ws_test"
        todoId = ID
        draftId = DRAFT
        text = "整理欄位對照表"
        this.state = state
        due = todoDue {
            this.state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate = this@SnoozeKeepsAddedTest.due.toString()
        }
        revision = 1
    }

    /** 一支手機：真的本機資料、動作引擎與提醒排程，雲端用假的。 */
    private inner class Phone(startMs: Long, initial: TodoCard = card()) {
        val clock = FixedClock(startMs)
        val vault = testVault(clock, zone)
        val api = FakeCloudApi().apply { revision = 1 }
        val notified = mutableListOf<Pair<String, String>>()
        private val coordinator = DueReminderCoordinator(
            vault,
            object : DueReminderNotifier {
                override fun notify(notice: MorningNotice) {
                    notified += notice.due.map { it.todoId to it.dueDate }
                }

                override fun showing(day: String): Boolean = false

                override fun dismiss(day: String) = Unit
            },
            object : DueReminderAlarms {
                override fun scheduleAt(epochMs: Long) = Unit

                override fun cancel() = Unit
            },
            clock,
            { zone },
            { true },
        )
        val editor: DraftEditor

        init {
            vault.saveDraft(
                Draft.newBuilder()
                    .setWorkspaceId("ws_test")
                    .setDraftId(DRAFT)
                    .setRecordingId("rec_test")
                    .setRevision(1)
                    .addTodos(initial)
                    .build(),
            )
            api.draft = vault.draft(DRAFT)
            editor = DraftEditor(vault, api, clock, {}, timezone = { zone.id })
            coordinator.run()
        }

        fun card(): TodoCard = requireNotNull(vault.todo(ID))

        fun listed(): List<TodoCard> = TodoSnooze.visible(listOf(card()), clock.now)

        fun can(): TodoActionAvailability =
            requireNotNull(editor.todoActionAvailability(ID, onlineNow = true, stopped = false))

        fun press(kind: TodoActionKind, snoozeUntilMs: Long? = null, reply: String = "", text: String = "") {
            assertNotNull(
                editor.startOnlineTodoAction(ID, kind, snoozeUntilMs, onlineNow = true, replyText = reply, text = text),
                "這個動作要按得下去：$kind",
            )
            clock.now += UndoWindow.WINDOW_MS
            runBlocking { editor.flushOnlineTodoActions() }
            coordinator.run()
        }

        fun runAt(ms: Long) {
            clock.now = ms
            coordinator.run()
        }
    }

    private companion object {
        const val ID = "todo_1"
        const val DRAFT = "draft_test"
    }
}
