package com.toptomcruise.missy.v2.data.armed

import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.calendar.CalendarEvent
import com.toptomcruise.missy.v2.data.calendar.storageString
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testDatabase
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 票 #257：待錄（先不接模型）的純規則＋協調器；時間、行事曆、通知、鬧鐘與錄音服務都是替身。 */
class ArmedRecordingTest {
    private var zone = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(taipei("2026-12-18T13:35"))
    private val vault = Vault(testDatabase(), clock, { zone })
    private val calendar = FakeCalendar()
    private val permissions = FakePermissions()
    private val alarms = FakeAlarms()
    private val notifier = FakeNotifier()
    private val service = FakeService()
    private val armed = ArmedRecordingCoordinator(vault, clock, { zone }, calendar, permissions, alarms, notifier, service)

    private fun taipei(local: String): Long = LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()
    private fun clockAt(local: String) { clock.now = taipei(local) }
    private fun event(
        id: String,
        title: String,
        start: String,
        end: String,
        recurring: Boolean = false,
        allDay: Boolean = false,
        declined: Boolean = false,
        cancelled: Boolean = false,
    ) = CalendarEvent(
        calendarId = "work",
        eventId = id,
        instanceStartMs = if (recurring) taipei(start) else 0L,
        title = title,
        startMs = taipei(start),
        endMs = taipei(end),
        allDay = allDay,
        declined = declined,
        cancelled = cancelled,
        recurring = recurring,
    )

    private fun enableAt(local: String = "2026-12-18T13:35"): Boolean {
        clockAt(local)
        calendar.eventsNow = calendar.eventsNow.filter { it.startMs > clock.now }.ifEmpty { calendar.eventsNow }
        return armed.enable(clock.now)
    }

    private fun check(id: String, at: String = "2026-12-18T13:35") {
        clockAt(at)
        armed.toggle(calendar.eventsNow.first { it.eventId == id }.storageString(), true, clock.now)
    }

    @Test
    fun `待錄預設關閉，缺麥克風通知行事曆或未勾行事曆一律不啟用`() {
        clockAt("2026-12-18T13:35")
        assertFalse(armed.page(clock.now).enabled, "待錄預設關閉")
        assertFalse(armed.active(clock.now))
        permissions.microphone = false
        assertEquals(ArmedBlocker.MICROPHONE, armed.page(clock.now).blocker)
        assertFalse(armed.enable(clock.now))
        assertFalse(armed.active(clock.now))

        permissions.microphone = true
        permissions.notifications = false
        assertEquals(ArmedBlocker.NOTIFICATIONS, armed.blockerNow())
        assertFalse(armed.enable(clock.now))
        assertFalse(armed.active(clock.now))

        permissions.notifications = true
        calendar.allowedNow = false
        assertEquals(ArmedBlocker.CALENDAR, armed.blockerNow())
        assertFalse(armed.enable(clock.now))

        calendar.allowedNow = true
        calendar.selectedNow = 0
        assertEquals(ArmedBlocker.CALENDAR_SELECTION, armed.blockerNow())
        assertFalse(armed.enable(clock.now))
        assertFalse(armed.active(clock.now))

        calendar.selectedNow = 1
        calendar.eventsNow = listOf(event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        assertTrue(armed.active(clock.now))
        assertEquals(taipei("2026-12-19T00:00"), alarms.lastScheduled)
        assertTrue(service.armCalls == 1)
    }

    @Test
    fun `只列今天勾選行事曆還沒開始、非全天、沒婉拒、沒取消的行程，沒判斷過放要你看一下不勾`() {
        clockAt("2026-12-18T13:35")
        calendar.eventsNow = listOf(
            event("done", "已結束", "2026-12-18T11:00", "2026-12-18T12:00"),
            event("started", "已開始", "2026-12-18T13:00", "2026-12-18T14:00"),
            event("allday", "全天", "2026-12-18T14:00", "2026-12-18T15:00", allDay = true),
            event("declined", "婉拒", "2026-12-18T14:00", "2026-12-18T15:00", declined = true),
            event("cancelled", "取消", "2026-12-18T14:00", "2026-12-18T15:00", cancelled = true),
            event("tomorrow", "明天", "2026-12-19T14:00", "2026-12-19T15:00"),
            event("ev3", "泓宇科技・年度提案", "2026-12-18T16:30", "2026-12-18T17:30"),
            event("ev1", "晴禾選品・五店擴點討論", "2026-12-18T14:00", "2026-12-18T15:00"),
        )
        assertTrue(armed.enable(clock.now))
        val page = armed.page(clock.now)
        assertTrue(page.enabled)
        assertEquals(listOf("晴禾選品・五店擴點討論", "泓宇科技・年度提案"), page.attention.map { it.title })
        assertTrue(page.attention.none { it.checked })
        assertEquals("14:00–15:00 · 工作", page.attention.first().meta.replace('\u00A0', ' '))
        assertTrue(page.willRecord.isEmpty() && page.others.isEmpty())
    }

    @Test
    fun `勾選移到會自動錄，取消收進其他，其他勾回再移回，沒有來源標籤`() {
        clockAt("2026-12-18T13:35")
        calendar.eventsNow = listOf(
            event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("ev2", "泓宇", "2026-12-18T15:00", "2026-12-18T16:00"),
        )
        assertTrue(armed.enable(clock.now))
        val key = calendar.eventsNow.first().storageString()

        assertEquals("晴禾", armed.toggle(key, true, clock.now))
        var page = armed.page(clock.now)
        assertEquals(listOf("泓宇"), page.attention.map { it.title })
        assertEquals(listOf("晴禾"), page.willRecord.map { it.title })
        assertEquals(taipei("2026-12-18T14:00"), alarms.lastScheduled)

        armed.toggle(key, false, clock.now)
        page = armed.page(clock.now)
        assertTrue(page.willRecord.isEmpty())
        assertEquals(listOf("泓宇"), page.attention.map { it.title })
        assertEquals(listOf("晴禾"), page.others.map { it.title })
        assertEquals(taipei("2026-12-19T00:00"), alarms.lastScheduled)

        armed.toggle(key, true, clock.now)
        page = armed.page(clock.now)
        assertEquals(listOf("晴禾"), page.willRecord.map { it.title })
        assertTrue(page.others.isEmpty())
    }

    @Test
    fun `到點先成功重讀行事曆才開錄，草稿用同一場識別，延長與最長 3 小時規則由服務套用`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.freshEvents = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        calendar.rereadResult = true

        armed.onAlarm(clock.now)

        assertEquals(1, calendar.rereads)
        assertEquals(listOf("work|ev1|0"), service.startedKeys)
        assertEquals(taipei("2026-12-18T15:10"), service.startedStopAt.single())
        assertEquals(0, notifier.unrecorded.size + notifier.skipped.size)
    }

    @Test
    fun `同一個行程重複觸發只開錄一次`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true

        armed.onAlarm(clock.now)
        armed.onAlarm(clock.now + 10_000)

        assertEquals(1, service.startedKeys.size)
        assertEquals(0, notifier.unrecorded.size)
    }

    @Test
    fun `觸發時已晚於開始 2 分鐘不錄並發未錄通知寫原因`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:02")
        calendar.rereadResult = true

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertEquals(1, notifier.unrecorded.size)
        assertEquals(ArmedUnrecordedReason.LATE, notifier.unrecorded.single().reason)
        assertEquals(ArmedWarningUi("14:00", ArmedUnrecordedReason.LATE), armed.page(clock.now).warning)
        assertTrue(armed.active(clock.now), "晚到只跳過這一場，不關待錄")
    }

    @Test
    fun `觸發前重讀失敗不從舊資料開麥，發未錄通知`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = false

        armed.onAlarm(clock.now)

        assertEquals(1, calendar.rereads)
        assertTrue(service.startedKeys.isEmpty())
        assertEquals(ArmedUnrecordedReason.READ_FAILED, notifier.unrecorded.single().reason)
        assertTrue(armed.active(clock.now), "重讀失敗不關待錄")
    }

    @Test
    fun `重讀發現改時間就改排程，不在舊時間開麥，新時間到點才錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.freshEvents = listOf(event("ev1", "晴禾", "2026-12-18T15:30", "2026-12-18T16:30"))
        calendar.rereadResult = true

        armed.onAlarm(clock.now)
        assertTrue(service.startedKeys.isEmpty())
        assertEquals(taipei("2026-12-18T15:30"), alarms.lastScheduled)

        clockAt("2026-12-18T15:30")
        calendar.freshEvents = listOf(event("ev1", "晴禾", "2026-12-18T15:30", "2026-12-18T16:30"))
        armed.onAlarm(clock.now)
        assertEquals(listOf("work|ev1|0"), service.startedKeys)
        assertEquals(taipei("2026-12-18T16:40"), service.startedStopAt.single())
    }

    @Test
    fun `重讀發現行程刪除就收回排程，不開麥也不發通知`() = runBlocking {
        calendar.eventsNow = listOf(
            event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"),
            event("ev2", "泓宇", "2026-12-18T16:00", "2026-12-18T17:00"),
        )
        assertTrue(armed.enable(clock.now))
        clockAt("2026-12-18T13:36")
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.freshEvents = listOf(event("ev2", "泓宇", "2026-12-18T16:00", "2026-12-18T17:00"))
        calendar.rereadResult = true

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertTrue(notifier.unrecorded.isEmpty())
        assertEquals(taipei("2026-12-19T00:00"), alarms.lastScheduled)
        assertEquals(listOf("泓宇"), armed.page(clock.now).attention.map { it.title })
    }

    @Test
    fun `到點時已在錄音就跳過這一場並通知，不動既有錄音`() = runBlocking {
        calendar.eventsNow = listOf(
            event("ev1", "晴禾", "2026-12-18T13:30", "2026-12-18T14:30"),
            event("ev2", "泓宇", "2026-12-18T14:00", "2026-12-18T15:00"),
        )
        assertTrue(armed.enable(clock.now))
        check("ev2")
        service.capturingNow = true
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertTrue(service.leaveCalls == 0)
        assertEquals(1, notifier.skipped.size)
        assertEquals("泓宇", notifier.skipped.single().title)
        assertTrue(armed.active(clock.now))
    }

    @Test
    fun `系統不讓背景開麥時如實通知並關閉待錄，不繞過權限`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true
        service.startSucceeds = false

        armed.onAlarm(clock.now)

        assertEquals(ArmedUnrecordedReason.RESTRICTED, notifier.unrecorded.single().reason)
        assertTrue(service.leaveCalls > 0)
        assertFalse(armed.active(clock.now))
        assertTrue(alarms.cancelled)
    }

    @Test
    fun `麥克風權限被撤時到點通知受限並關閉待錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        permissions.microphone = false
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertEquals(ArmedUnrecordedReason.RESTRICTED, notifier.unrecorded.single().reason)
        assertFalse(armed.active(clock.now))
    }

    @Test
    fun `停用待錄收回排程，已經開麥的錄音不停`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true
        armed.onAlarm(clock.now)
        service.capturingNow = true

        armed.disable(clock.now)

        assertTrue(alarms.cancelled)
        assertTrue(service.leaveCalls > 0)
        assertTrue(service.stopCalls == 0)
        assertFalse(armed.active(clock.now))
    }

    @Test
    fun `午夜到期自動關閉，正在錄的繼續錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T23:00", "2026-12-18T23:55"))
        clockAt("2026-12-18T22:00")
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T23:00", "2026-12-18T23:55"))
        assertTrue(armed.enable(clock.now))
        check("ev1", "2026-12-18T22:00")
        clockAt("2026-12-18T23:00")
        calendar.rereadResult = true
        armed.onAlarm(clock.now)
        assertEquals(1, service.startedKeys.size)
        service.capturingNow = true

        clockAt("2026-12-19T00:00")
        armed.onAlarm(clock.now)

        assertFalse(armed.active(clock.now))
        assertTrue(alarms.cancelled)
        assertTrue(service.leaveCalls > 0)
        assertTrue(service.stopCalls == 0)
    }

    @Test
    fun `重複行程記住上次的選擇，隔天直接放進會自動錄或其他`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "每週進度會議", "2026-12-18T15:00", "2026-12-18T16:00", recurring = true))
        assertTrue(armed.enable(clock.now))
        val day1Key = calendar.eventsNow.single().storageString()
        armed.toggle(day1Key, true, clock.now)

        clockAt("2026-12-19T09:00")
        calendar.eventsNow = listOf(event("ev1", "每週進度會議", "2026-12-19T15:00", "2026-12-19T16:00", recurring = true))
        assertTrue(armed.enable(clock.now))
        var page = armed.page(clock.now)
        assertEquals(listOf("每週進度會議"), page.willRecord.map { it.title })
        assertTrue(page.attention.isEmpty())
        assertEquals(taipei("2026-12-19T15:00"), alarms.lastScheduled)

        armed.toggle(calendar.eventsNow.single().storageString(), false, clock.now)
        clockAt("2026-12-20T09:00")
        calendar.eventsNow = listOf(event("ev1", "每週進度會議", "2026-12-20T15:00", "2026-12-20T16:00", recurring = true))
        assertTrue(armed.enable(clock.now))
        page = armed.page(clock.now)
        assertTrue(page.willRecord.isEmpty())
        assertEquals(listOf("每週進度會議"), page.others.map { it.title })
    }

    @Test
    fun `單次行程的選擇只到今天，隔天回到要你看一下`() {
        calendar.eventsNow = listOf(event("ev1", "單次", "2026-12-18T15:00", "2026-12-18T16:00"))
        assertTrue(armed.enable(clock.now))
        armed.toggle(calendar.eventsNow.single().storageString(), true, clock.now)

        clockAt("2026-12-19T09:00")
        calendar.eventsNow = listOf(
            CalendarEvent("work", "ev1", 0, "單次", taipei("2026-12-19T15:00"), taipei("2026-12-19T16:00"), false),
        )
        assertTrue(armed.enable(clock.now))
        val page = armed.page(clock.now)
        assertEquals(listOf("單次"), page.attention.map { it.title })
        assertTrue(page.attention.none { it.checked } && page.willRecord.isEmpty())
    }

    @Test
    fun `開機或重開 App 先成功重讀才恢復仍有效排程，已過期不補錄`() = runBlocking {
        calendar.eventsNow = listOf(
            event("past", "已過", "2026-12-18T13:00", "2026-12-18T13:30"),
            event("future", "下一場", "2026-12-18T16:00", "2026-12-18T17:00"),
        )
        clockAt("2026-12-18T13:35")
        calendar.eventsNow = calendar.eventsNow.filter { it.startMs > clock.now }
        assertTrue(armed.enable(clock.now))
        check("future")

        calendar.eventsNow = emptyList()
        clockAt("2026-12-18T15:00")
        calendar.rereadResult = false
        alarms.cancelled = false
        armed.restore(clock.now, startStandby = false)
        assertTrue(alarms.cancelled)

        calendar.freshEvents = listOf(
            event("past", "已過", "2026-12-18T13:00", "2026-12-18T13:30"),
            event("future", "下一場", "2026-12-18T16:00", "2026-12-18T17:00"),
        )
        calendar.rereadResult = true
        armed.restore(clock.now, startStandby = false)
        assertEquals(taipei("2026-12-18T16:00"), alarms.lastScheduled)
        assertTrue(service.startedKeys.isEmpty(), "重開不補錄已過期的行程")
        assertFalse(service.armCalls > 1, "boot 不在背景啟動前景麥克風")
    }

    @Test
    fun `自動錄音在行程結束後 10 分鐘停，最長 3 小時，延長 30 分鐘不超過上限，手動維持 2 小時`() {
        val start = taipei("2026-12-18T14:00")
        val oneHourEnd = taipei("2026-12-18T15:00")
        assertEquals(taipei("2026-12-18T15:10"), ArmedStopRules.autoStopAt(oneHourEnd, start))
        assertEquals(start + 3 * 3_600_000L, ArmedStopRules.autoStopAt(taipei("2026-12-18T18:00"), start))
        val armedStop = ArmedStopRules.autoStopAt(oneHourEnd, start)
        assertEquals(armedStop + 30 * 60_000L, ArmedStopRules.extend(armedStop, start, armedAuto = true))
        assertEquals(start + 3 * 3_600_000L, ArmedStopRules.extend(start + 2 * 3_600_000L + 50 * 60_000L, start, armedAuto = true))
        assertEquals(start + 2 * 3_600_000L + 30 * 60_000L, ArmedStopRules.extend(start + 2 * 3_600_000L, start, armedAuto = false))
    }

    @Test
    fun `首頁提示只在今天還有沒開始的可列行程時成立`() {
        clockAt("2026-12-18T13:35")
        calendar.eventsNow = listOf(
            event("done", "已結束", "2026-12-18T11:00", "2026-12-18T12:00"),
            event("allday", "全天", "2026-12-18T14:00", "2026-12-18T15:00", allDay = true),
            event("declined", "婉拒", "2026-12-18T14:00", "2026-12-18T15:00", declined = true),
            event("cancelled", "取消", "2026-12-18T14:00", "2026-12-18T15:00", cancelled = true),
            event("tomorrow", "明天", "2026-12-19T14:00", "2026-12-19T15:00"),
        )
        assertFalse(armed.hasUnstartedToday(clock.now))
        calendar.eventsNow = calendar.eventsNow + event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00")
        assertTrue(armed.hasUnstartedToday(clock.now))
    }

    @Test
    fun `停用再啟用保留今天的勾選，但換帳號是另一份 Vault`() {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        val key = calendar.eventsNow.single().storageString()
        armed.toggle(key, true, clock.now)
        armed.disable(clock.now)
        assertTrue(armed.enable(clock.now))
        assertEquals(listOf("晴禾"), armed.page(clock.now).willRecord.map { it.title })

        val otherVault = Vault(testDatabase(), clock, { zone })
        val other = ArmedRecordingCoordinator(otherVault, clock, { zone }, calendar, permissions, alarms, notifier, service)
        assertTrue(other.enable(clock.now))
        assertEquals(listOf("晴禾"), other.page(clock.now).attention.map { it.title }.filter { it == "晴禾" })
        assertTrue(other.page(clock.now).attention.none { it.checked })
    }

    @Test
    fun `重讀途中停用或換帳號，讀失敗也不通知`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = false
        calendar.onReread = { armed.clearForAccountChange() }

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertTrue(notifier.unrecorded.isEmpty())
        assertTrue(alarms.cancelled)
    }

    @Test
    fun `重讀途中停用或換帳號，讀成功也不送開錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true
        calendar.onReread = { armed.disable(clock.now) }

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertTrue(notifier.unrecorded.isEmpty())
    }

    @Test
    fun `23時59分讀取途中跨午夜就不開錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T23:59", "2026-12-19T00:10"))
        clockAt("2026-12-18T23:50")
        assertTrue(armed.enable(clock.now))
        armed.toggle(calendar.eventsNow.single().storageString(), true, clock.now)
        clockAt("2026-12-18T23:59")
        calendar.rereadResult = true
        calendar.onReread = { clockAt("2026-12-19T00:00") }

        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertTrue(notifier.unrecorded.isEmpty())
        assertTrue(alarms.cancelled)
        assertFalse(armed.active(clock.now))
    }

    @Test
    fun `啟用後撤通知權限頁面不再顯示已啟用，到點不開錄並關閉待錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        permissions.notifications = false
        val page = armed.page(clock.now)
        assertFalse(page.enabled)
        assertEquals(ArmedBlocker.NOTIFICATIONS, page.blocker)

        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true
        alarms.cancelled = false
        armed.onAlarm(clock.now)

        assertTrue(service.startedKeys.isEmpty())
        assertEquals(ArmedUnrecordedReason.RESTRICTED, notifier.unrecorded.single().reason)
        assertFalse(armed.active(clock.now))
        assertTrue(alarms.cancelled)
        assertTrue(service.leaveCalls > 0)
    }

    @Test
    fun `取消最後一本行事曆後 restore 清掉待錄與排程`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        val leaveBefore = service.leaveCalls
        calendar.selectedNow = 0
        alarms.cancelled = false

        armed.restore(clock.now, startStandby = false)

        assertFalse(armed.active(clock.now))
        assertNull(vault.setting(ArmedStore.KEY_UNTIL))
        assertTrue(alarms.cancelled)
        assertTrue(service.leaveCalls > leaveBefore)
    }

    @Test
    fun `撤行事曆權限快照清空，到點仍用已排程行程通知未錄`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        calendar.allowedNow = false
        calendar.eventsNow = emptyList()
        calendar.rereadResult = false
        clockAt("2026-12-18T14:00")

        armed.onAlarm(clock.now)

        assertEquals(1, notifier.unrecorded.size)
        assertEquals(ArmedUnrecordedReason.READ_FAILED, notifier.unrecorded.single().reason)
        assertEquals("晴禾", notifier.unrecorded.single().title)
    }

    @Test
    fun `跨時區後當地日期不同，restore 就清掉待錄`() = runBlocking {
        clockAt("2026-12-18T23:20")
        assertTrue(armed.enable(clock.now))
        val leaveBefore = service.leaveCalls
        zone = ZoneId.of("Asia/Tokyo")
        alarms.cancelled = false

        armed.restore(clock.now, startStandby = false)

        assertFalse(armed.active(clock.now))
        assertNull(vault.setting(ArmedStore.KEY_UNTIL))
        assertTrue(alarms.cancelled)
        assertTrue(service.leaveCalls > leaveBefore)
    }

    @Test
    fun `改期例外沿用母系列記憶，隔週仍自動勾選`() {
        val exception = CalendarEvent(
            calendarId = "work", eventId = "series", instanceStartMs = taipei("2026-12-18T14:00"),
            title = "改期會議", startMs = taipei("2026-12-18T15:30"), endMs = taipei("2026-12-18T16:30"),
            allDay = false, recurring = true,
        )
        calendar.eventsNow = listOf(exception)
        assertTrue(armed.enable(clock.now))
        armed.toggle(exception.storageString(), true, clock.now)

        clockAt("2026-12-25T09:00")
        calendar.eventsNow = listOf(
            exception.copy(
                instanceStartMs = taipei("2026-12-25T14:00"),
                startMs = taipei("2026-12-25T15:30"), endMs = taipei("2026-12-25T16:30"),
            ),
        )
        assertTrue(armed.enable(clock.now))
        assertEquals(listOf("改期會議"), armed.page(clock.now).willRecord.map { it.title })
    }

    @Test
    fun `未錄原因存進待錄頁，重開仍在，停用才清掉`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = false
        armed.onAlarm(clock.now)

        assertEquals(ArmedWarningUi("14:00", ArmedUnrecordedReason.READ_FAILED), armed.page(clock.now).warning)
        val restarted = ArmedRecordingCoordinator(vault, clock, { zone }, calendar, permissions, alarms, notifier, service)
        assertEquals(ArmedWarningUi("14:00", ArmedUnrecordedReason.READ_FAILED), restarted.page(clock.now).warning)
        restarted.disable(clock.now)
        assertNull(restarted.page(clock.now).warning)
    }

    @Test
    fun `系統限制後未啟用仍顯示原因，重新啟用才清掉`() = runBlocking {
        calendar.eventsNow = listOf(event("ev1", "晴禾", "2026-12-18T14:00", "2026-12-18T15:00"))
        assertTrue(armed.enable(clock.now))
        check("ev1")
        clockAt("2026-12-18T14:00")
        calendar.rereadResult = true
        service.startSucceeds = false
        armed.onAlarm(clock.now)

        val page = armed.page(clock.now)
        assertFalse(page.enabled)
        assertEquals(ArmedWarningUi("14:00", ArmedUnrecordedReason.RESTRICTED), page.warning)
        service.startSucceeds = true
        assertTrue(armed.enable(clock.now))
        assertNull(armed.page(clock.now).warning)
    }

    private class FakeCalendar : ArmedCalendar {
        var allowedNow = true
        var selectedNow = 1
        var eventsNow: List<CalendarEvent> = emptyList()
        var freshEvents: List<CalendarEvent>? = null
        var rereadResult = true
        var rereads = 0
        var onReread: (() -> Unit)? = null
        override fun allowed(): Boolean = allowedNow
        override fun selectedCount(): Int = selectedNow
        override fun events(): List<CalendarEvent> = eventsNow
        override fun calendarName(calendarId: String): String = "工作"
        override suspend fun rereadNow(): Boolean {
            rereads++
            onReread?.invoke()
            if (!rereadResult) return false
            freshEvents?.let { eventsNow = it }
            return true
        }
    }

    private class FakePermissions : ArmedPermissions {
        var microphone = true
        var notifications = true
        override fun microphone(): Boolean = microphone
        override fun notifications(): Boolean = notifications
    }

    private class FakeAlarms : ArmedAlarms {
        var lastScheduled: Long? = null
        var cancelled = false
        override fun scheduleAt(epochMs: Long) { lastScheduled = epochMs; cancelled = false }
        override fun cancel() { cancelled = true }
    }

    private class FakeNotifier : ArmedNotifier {
        data class Unrecorded(val occurrenceKey: String, val title: String, val startClock: String, val reason: ArmedUnrecordedReason)
        data class Skipped(val occurrenceKey: String, val title: String, val startClock: String)
        val unrecorded = mutableListOf<Unrecorded>()
        val skipped = mutableListOf<Skipped>()
        override fun skipped(occurrenceKey: String, title: String, startClock: String) { skipped += Skipped(occurrenceKey, title, startClock) }
        override fun unrecorded(occurrenceKey: String, title: String, startClock: String, reason: ArmedUnrecordedReason) {
            unrecorded += Unrecorded(occurrenceKey, title, startClock, reason)
        }
    }

    private class FakeService : ArmedService {
        var armCalls = 0
        var leaveCalls = 0
        var stopCalls = 0
        var capturingNow = false
        var startSucceeds = true
        val startedKeys = mutableListOf<String>()
        val startedStopAt = mutableListOf<Long>()
        override fun armStandby(): Boolean { armCalls++; return true }
        override fun leaveStandby() { leaveCalls++ }
        override fun capturing(): Boolean = capturingNow
        override fun standbyActive(): Boolean = armCalls > 0 && leaveCalls == 0
        override fun startRecorder(meetingKey: String, autoStopAtMs: Long): Boolean {
            if (!startSucceeds) return false
            startedKeys += meetingKey
            startedStopAt += autoStopAtMs
            capturingNow = true
            return true
        }
    }
}
