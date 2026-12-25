package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDue
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.prep.ConfirmedMeetingDeal
import com.toptomcruise.missy.v2.data.prep.MeetingMappingStore
import com.toptomcruise.missy.v2.data.prep.MeetingPrepSettingsStore
import com.toptomcruise.missy.v2.data.reminder.Busy
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.reminder.MeetingPrepNoticeCoordinator
import com.toptomcruise.missy.v2.data.reminder.ToldNotices
import com.toptomcruise.missy.v2.data.testDatabase
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeetingPrepNoticeTest {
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

    private fun seedConfirmedDeal(vault: Vault, ev: CalendarEvent, dealId: String = "deal_1", openTodo: Boolean = true) {
        MeetingMappingStore(vault).confirm(
            ev,
            ConfirmedMeetingDeal("brand_1", "晴禾選品", dealId, "五店 POS", 1L),
        )
        if (openTodo) {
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
    }

    @Test
    fun leadLabelFormatsOptionsCorrectly() {
        assertEquals(30, MeetingPrepNotice.DEFAULT_LEAD_MINUTES)
        assertEquals("開始時", MeetingPrepNotice.leadLabel(0))
        assertEquals("30\u00A0分鐘前", MeetingPrepNotice.leadLabel(30))
        assertEquals(listOf(0, 10, 15, 30, 60), MeetingPrepNotice.LEAD_OPTIONS)
    }

    @Test
    fun meetingWithNoOpenTodoNeverRingsAndSchedulesNothing() {
        val clock = FixedClock(at("2026-12-26T05:30:00Z")) // 13:30 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val ev = event("ev_clean", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z")
        seedConfirmedDeal(vault, ev, openTodo = false)
        val rung = mutableListOf<MeetingPrepNotice.Candidate>()
        val coordinator = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { rung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { listOf(ev) },
        )

        val outcome = coordinator.process()
        assertEquals(0, outcome.fired)
        assertNull(outcome.nextAtMs)
        assertTrue(rung.isEmpty())
    }

    @Test
    fun openTodoSchedulesAtLeadTimeThenRingsOnce() {
        val clock = FixedClock(at("2026-12-26T05:00:00Z")) // 13:00 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val ev = event("ev_1", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z") // 14:00 台北
        seedConfirmedDeal(vault, ev, openTodo = true)
        val rung = mutableListOf<MeetingPrepNotice.Candidate>()
        val coordinator = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { rung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { listOf(ev) },
        )

        // 13:00 -> 預設提前 30 分，排在 13:30
        val early = coordinator.process()
        assertEquals(0, early.fired)
        assertEquals(at("2026-12-26T05:30:00Z"), early.nextAtMs)

        // 13:30 -> 響一次
        clock.now = at("2026-12-26T05:30:00Z")
        val due = coordinator.process()
        assertEquals(1, due.fired)
        assertEquals(1, rung.size)
        assertTrue(ToldNotices(vault).has(MeetingPrepNotice.keyOf("work|ev_1|0")))

        // 再跑一次不重響
        val repeat = coordinator.process()
        assertEquals(0, repeat.fired)
        assertEquals(1, rung.size)
    }

    @Test
    fun rescheduledMeetingFollowsNewTimeAndIsNotMarkedCancelled() {
        val clock = FixedClock(at("2026-12-26T05:00:00Z"))
        val vault = Vault(testDatabase(), clock, { taipei })
        var events = listOf(event("ev_move", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z"))
        seedConfirmedDeal(vault, events.single(), openTodo = true)
        val rung = mutableListOf<MeetingPrepNotice.Candidate>()
        val coordinator = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { rung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { events },
        )

        assertEquals(at("2026-12-26T05:30:00Z"), coordinator.process().nextAtMs)

        // 改到 15:00 台北 -> 鬧鐘跟著移到 14:30，且不進取消清單
        events = listOf(event("ev_move", "晴禾週會", "2026-12-26T07:00:00Z", "2026-12-26T08:00:00Z"))
        val moved = coordinator.process()
        assertEquals(0, moved.cancelled)
        assertTrue(coordinator.pendingCancelledLines().isEmpty())
        assertEquals(at("2026-12-26T06:30:00Z"), moved.nextAtMs)

        // 原本的 13:30 不響
        clock.now = at("2026-12-26T05:30:00Z")
        assertEquals(0, coordinator.process().fired)
        assertTrue(rung.isEmpty())
    }

    @Test
    fun cancelledMeetingDoesNotRingAndAppearsInNextMorningNoticeOnce() {
        val clock = FixedClock(at("2026-12-26T05:00:00Z")) // 13:00 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val ev = event("ev_cancel", "晴禾週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z")
        var events = listOf(ev)
        seedConfirmedDeal(vault, ev, openTodo = true)
        val rung = mutableListOf<MeetingPrepNotice.Candidate>()
        val prep = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { rung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { events },
        )
        prep.process()

        // 行程消失（被取消）
        events = emptyList()
        clock.now = at("2026-12-26T05:30:00Z")
        val cancelledOutcome = prep.process()
        assertEquals(0, cancelledOutcome.fired)
        assertEquals(1, cancelledOutcome.cancelled)
        assertTrue(rung.isEmpty())
        assertEquals(listOf("原訂 14:00「晴禾週會」已取消"), prep.pendingCancelledLines())

        // 隔天 07:30 早報帶出一次並清掉佇列
        val posted = mutableListOf<MorningNotice>()
        clock.now = at("2026-12-26T23:30:00Z") // 2026-12-27 07:30 台北
        val due = DueReminderCoordinator(
            vault = vault,
            notifier = object : DueReminderNotifier {
                override fun notify(notice: MorningNotice) { posted += notice }
                override fun showing(day: String) = posted.any { it.day == day }
                override fun dismiss(day: String) { posted.removeAll { it.day == day } }
            },
            alarms = object : DueReminderAlarms {
                override fun scheduleAt(epochMs: Long) = Unit
                override fun cancel() = Unit
            },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            cancelledMeetings = { prep.pendingCancelledLines() },
            onCancelledShown = { prep.consumeCancelled() },
        )
        due.run()
        assertEquals(1, posted.size)
        assertEquals(listOf("原訂 14:00「晴禾週會」已取消"), posted.single().cancelledMeetings)
        assertTrue(prep.pendingCancelledLines().isEmpty())
    }

    @Test
    fun backToBackRecordingDefersThenRingsOnlyBeforeNextStart() {
        val clock = FixedClock(at("2026-12-26T05:40:00Z")) // 13:40 台北
        val vault = Vault(testDatabase(), clock, { taipei })
        val next = event("ev_b", "海風週會", "2026-12-26T06:00:00Z", "2026-12-26T07:00:00Z") // 14:00 台北
        seedConfirmedDeal(vault, next, dealId = "deal_b", openTodo = true)
        var capturing = true
        val rung = mutableListOf<MeetingPrepNotice.Candidate>()
        val coordinator = MeetingPrepNoticeCoordinator(
            vault = vault,
            notifier = { rung += it },
            clock = clock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { listOf(next) },
            busy = { Busy(recording = capturing) },
        )

        // 前一場錄音中：先不響，延後再看
        val deferred = coordinator.process()
        assertEquals(0, deferred.fired)
        assertNotNull(deferred.nextAtMs)

        // 13:50 停錄（下一場 14:00 還沒開始）-> 補響
        capturing = false
        clock.now = at("2026-12-26T05:50:00Z")
        val afterStop = coordinator.process()
        assertEquals(1, afterStop.fired)
        assertEquals(1, rung.size)

        // 另一場已經開始才停錄 -> 不再打斷
        val lateClock = FixedClock(at("2026-12-26T06:05:00Z")) // 14:05 已開始
        val lateVault = Vault(testDatabase(), lateClock, { taipei })
        seedConfirmedDeal(lateVault, next, dealId = "deal_b", openTodo = true)
        val lateRung = mutableListOf<MeetingPrepNotice.Candidate>()
        val lateCoord = MeetingPrepNoticeCoordinator(
            vault = lateVault,
            notifier = { lateRung += it },
            clock = lateClock,
            zone = { taipei },
            notificationsAllowed = { true },
            calendarEvents = { listOf(next) },
            busy = { Busy(recording = false) },
        )
        assertEquals(0, lateCoord.process().fired)
        assertTrue(lateRung.isEmpty())
    }

    @Test
    fun settingsAndCancelledQueueAreIsolatedPerAccount() {
        val clock = FixedClock(at("2026-12-26T05:00:00Z"))
        val vaultA = Vault(testDatabase(), clock, { taipei })
        val vaultB = Vault(testDatabase(), clock, { taipei })
        val storeA = MeetingPrepSettingsStore(vaultA)
        val storeB = MeetingPrepSettingsStore(vaultB)

        assertEquals(30, storeA.leadMinutes())
        storeA.setLeadMinutes(10)
        storeA.recordCancelled(listOf(MeetingPrepNotice.CancelledMeeting("work|a|0", "秘密會議", at("2026-12-26T06:00:00Z"))))

        assertEquals(10, storeA.leadMinutes())
        assertEquals(30, storeB.leadMinutes())
        assertEquals(1, storeA.pendingCancelled().size)
        assertFalse(storeB.pendingCancelled().isNotEmpty())
    }
}
