package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.prep.ConfirmedMeetingDeal
import com.toptomcruise.missy.v2.data.prep.MeetingMappingStore
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.reminder.MeetingPrepNoticeCoordinator
import com.toptomcruise.missy.v2.data.testDatabase
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingPrepReviewRedTest {
    private val taipei = ZoneId.of("Asia/Taipei")

    private fun at(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private fun event(id: String, title: String, startIso: String, endIso: String) = CalendarEvent(
        calendarId = "work",
        eventId = id,
        instanceStartMs = 0L,
        title = title,
        startMs = at(startIso),
        endMs = at(endIso),
        allDay = false,
        location = null,
        description = null,
        attendees = emptyList(),
    )

    private fun seedConfirmedDeal(vault: Vault, ev: CalendarEvent, dealId: String = "deal_1") {
        MeetingMappingStore(vault).confirm(
            ev,
            ConfirmedMeetingDeal("brand_1", "晴禾選品", dealId, "五店 POS", 1L),
        )
        val todo = TodoCard.newBuilder()
            .setWorkspaceId("ws_a")
            .setTodoId("todo_$dealId")
            .setDealId(dealId)
            .setText("寄欄位對照表")
            .setState(TodoState.TODO_STATE_ADDED)
            .setRevision(1)
            .setDue(TodoDue.newBuilder().setState(TodoDueState.TODO_DUE_STATE_PENDING))
            .build()
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId("ws_a")
                .setDeal(Deal.newBuilder().setWorkspaceId("ws_a").setBrandId("brand_1").setDealId(dealId).setShortName("五店 POS"))
                .addTodos(todo)
                .build(),
        )
        vault.saveTodo(todo)
    }

    @Test
    fun leadTimeZeroRingsAtMeetingStart() {
        val clock = FixedClock(at("2026-12-26T05:50:00Z")) // 13:50 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        MeetingPrepSettingsStore(vault).setLeadMinutes(0) // 使用者在設定選「開始時」
        val ev = event("ev_zero", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z") // 14:00 台北
        seedConfirmedDeal(vault, ev)
        val rung = mutableListOf<MeetingPrepNotice.Candidate>()
        val coordinator = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { rung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { listOf(ev) },
        )

        val scheduled = coordinator.process()
        assertEquals(at("2026-12-26T06:00:00Z"), scheduled.nextAtMs)

        // 會議開始時間 14:00 到點：選「開始時」應該要響一次
        clock.now = at("2026-12-26T06:00:00Z")
        val atStart = coordinator.process()
        assertEquals("提前時間選 0（開始時）到點必須響一次", 1, atStart.fired)
        assertEquals(1, rung.size)
    }

    @Test
    fun cancelledMeetingDoesNotRingSameAfternoonOnQuietMorningDay() {
        val clock = FixedClock(at("2026-12-25T23:30:00Z")) // 2026-12-26 07:30 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val ev = event("ev_cancel", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z") // 14:00 台北
        var events = listOf(ev)
        seedConfirmedDeal(vault, ev)
        val prepRung = mutableListOf<MeetingPrepNotice.Candidate>()
        val prep = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { prepRung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { events },
        )
        val morningPosted = mutableListOf<MorningNotice>()
        val due = DueReminderCoordinator(
            vault = vault,
            notifier = object : DueReminderNotifier {
                override fun notify(notice: MorningNotice) { morningPosted += notice }
                override fun showing(day: String) = morningPosted.any { it.day == day }
                override fun dismiss(day: String) { morningPosted.removeAll { it.day == day } }
            },
            alarms = object : DueReminderAlarms {
                override fun scheduleAt(epochMs: Long) = Unit
                override fun cancel() = Unit
            },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            cancelledMeetingsForDay = prep::pendingCancelledLinesForDay,
            hasPendingCancelled = { prep.pendingCancelledLines().isNotEmpty() },
            onCancelledShown = {
                val today = Instant.ofEpochMilli(clock.nowMs()).atZone(taipei).toLocalDate()
                prep.consumeCancelledForDay(today)
            },
        )

        // 今天 07:30 沒有到期待辦也沒有要追的商機 -> 早報安靜結束
        due.run()
        assertTrue(morningPosted.isEmpty())

        // 13:00 追蹤到下午 14:00 的已確認會議
        clock.now = at("2026-12-26T05:00:00Z")
        prep.process()

        // 13:30 會議被取消
        events = emptyList()
        clock.now = at("2026-12-26T05:30:00Z")
        val cancelledOutcome = prep.process()
        assertEquals(1, cancelledOutcome.cancelled)
        assertTrue(prepRung.isEmpty())

        // 13:35 同一天下午再次重算排程：絕不可當天下午就響，要留到隔天 07:30 早報
        clock.now = at("2026-12-26T05:35:00Z")
        due.run()
        assertTrue("會議取消不應在當天下午就響早報通知，實際=$morningPosted", morningPosted.isEmpty())
        assertEquals(listOf("原訂 14:00「晴禾週會」已取消"), prep.pendingCancelledLines())

        // 隔天 07:30 響一次並清空佇列
        clock.now = at("2026-12-26T23:30:00Z")
        due.run()
        assertEquals(1, morningPosted.size)
        assertEquals(listOf("原訂 14:00「晴禾週會」已取消"), morningPosted.single().cancelledMeetings)
        assertTrue(prep.pendingCancelledLines().isEmpty())
    }

    @Test
    fun cancelledMeetingInMorningNoticeSurvivesCompletingDueTodo() {
        val clock = FixedClock(at("2026-12-26T22:00:00Z")) // 2026-12-27 06:00 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val settings = MeetingPrepSettingsStore(vault)
        settings.recordCancelled(
            listOf(MeetingPrepNotice.CancelledMeeting("work|ev_cancel|0", "晴禾週會", at("2026-12-26T06:00:00Z"))),
        )
        val dueTodo = TodoCard.newBuilder()
            .setWorkspaceId("ws_a")
            .setTodoId("todo_due_1")
            .setDraftId("draft_1")
            .setText("寄報價單")
            .setReminderTitle("寄報價單")
            .setState(TodoState.TODO_STATE_ADDED)
            .setRevision(1)
            .setDue(
                TodoDue.newBuilder()
                    .setState(TodoDueState.TODO_DUE_STATE_FIXED)
                    .setSource(TodoDueSource.TODO_DUE_SOURCE_AGENT)
                    .setDueDate("2026-12-27"),
            )
            .build()
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_a")
                .setDraftId("draft_1")
                .setRecordingId("rec_1")
                .setRevision(1)
                .addTodos(dueTodo)
                .build(),
        )

        var visible: MorningNotice? = null
        val due = DueReminderCoordinator(
            vault = vault,
            notifier = object : DueReminderNotifier {
                override fun notify(notice: MorningNotice) { visible = notice }
                override fun showing(day: String) = visible?.day == day
                override fun dismiss(day: String) { if (visible?.day == day) visible = null }
            },
            alarms = object : DueReminderAlarms {
                override fun scheduleAt(epochMs: Long) = Unit
                override fun cancel() = Unit
            },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            cancelledMeetingsForDay = { day ->
                MeetingPrepNotice.morningLines(MeetingPrepNotice.eligibleForDay(settings.pendingCancelled(), day, taipei), taipei)
            },
            hasPendingCancelled = { settings.pendingCancelled().isNotEmpty() },
            onCancelledShown = { settings.clearCancelled() },
        )

        // 06:00 先建立 PENDING，07:30 早報同時貼出到期待辦與取消會議
        due.run()
        clock.now = at("2026-12-26T23:30:00Z") // 2026-12-27 07:30 台北
        due.run()
        assertNotNull(visible)
        assertEquals(listOf("todo_due_1"), visible!!.due.map { it.todoId })
        assertEquals(listOf("原訂 14:00「晴禾週會」已取消"), visible!!.cancelledMeetings)

        // 07:45 做完那件到期待辦後重算：早報裡的取消會議訊息不應被整則撤掉或洗掉
        vault.saveTodo(dueTodo.toBuilder().setState(TodoState.TODO_STATE_DONE).setRevision(2).build())
        clock.now = at("2026-12-26T23:45:00Z")
        due.run()
        assertNotNull("做完到期待辦後，含取消會議的早報通知不應被直接收掉", visible)
        assertEquals(listOf("原訂 14:00「晴禾週會」已取消"), visible!!.cancelledMeetings)
    }

    @Test
    fun cancelledMeetingSchedulesNextMorningAlarmInAccountRescheduleOrder() {
        val clock = FixedClock(at("2026-12-26T05:00:00Z")) // 13:00 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val ev = event("ev_cancel_alarm", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z")
        var events = listOf(ev)
        seedConfirmedDeal(vault, ev)
        var scheduledAlarmAt: Long? = null
        val settings = MeetingPrepSettingsStore(vault)
        val prep = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = {},
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { events },
        )
        val due = DueReminderCoordinator(
            vault = vault,
            notifier = object : DueReminderNotifier {
                override fun notify(notice: MorningNotice) = Unit
                override fun showing(day: String) = false
                override fun dismiss(day: String) = Unit
            },
            alarms = object : DueReminderAlarms {
                override fun scheduleAt(epochMs: Long) { scheduledAlarmAt = epochMs }
                override fun cancel() { scheduledAlarmAt = null }
            },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            cancelledMeetingsForDay = prep::pendingCancelledLinesForDay,
            hasPendingCancelled = { settings.pendingCancelled().isNotEmpty() },
            onCancelledShown = { settings.clearCancelled() },
        )

        fun simulateAccountRescheduleNow() {
            val nextPrepAt = prep.process().nextAtMs
            val outcome = due.run()
            if (nextPrepAt != null && (outcome.nextAtMs == null || nextPrepAt < outcome.nextAtMs)) {
                due.ensureAlarmAt(nextPrepAt)
            }
        }
        simulateAccountRescheduleNow()
        assertEquals(at("2026-12-26T05:30:00Z"), scheduledAlarmAt)

        // 13:30 會議取消後執行 AccountData.rescheduleNow() 的順序：應排進隔天 07:30 鬧鐘
        events = emptyList()
        clock.now = at("2026-12-26T05:30:00Z")
        simulateAccountRescheduleNow()
        assertEquals(
            "取消會議進佇列後應排入隔天 07:30 早報鬧鐘",
            at("2026-12-26T23:30:00Z"),
            scheduledAlarmAt,
        )
    }

    @Test
    fun unselectedCalendarDoesNotRecordCancelledMeeting() {
        val clock = FixedClock(at("2026-12-26T05:00:00Z"))
        val vault = Vault(testDatabase(), clock, { taipei })
        val ev = event("ev_unsel", "私人會議", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z")
        var events = listOf(ev)
        var selected = setOf("work")
        seedConfirmedDeal(vault, ev)
        val prep = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = {},
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { events },
            selectedCalendarIds = { selected },
        )
        prep.process()

        // 使用者取消勾選 work 行事曆，不是會議取消
        selected = emptySet()
        events = emptyList()
        clock.now = at("2026-12-26T05:30:00Z")
        assertEquals(0, prep.process().cancelled)
        assertTrue(prep.pendingCancelledLines().isEmpty())
    }
}
