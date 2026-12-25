package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoCard
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.brief.BriefCardUi
import com.toptomcruise.missy.v2.data.brief.HomeBriefUi
import com.toptomcruise.missy.v2.data.domain.Chase
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 票 #432：早上那一則。真的 Vault 與排程器，時間、早報、錄音、開會由測試給；看手機上貼出什麼、鬧鐘排到哪。 */
class MorningNoticeTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 12, 14)

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date, LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

    private val clock = FixedClock(at(6, 0))
    private val vault = testVault(clock)
    private val notifier = Shade()
    private val brief = Brief()
    private val alarms = Alarms()
    private var allowed = true
    private var busy = Busy()
    private val coordinator = DueReminderCoordinator(vault, notifier, alarms, clock, { zone }, { allowed }, brief, { busy })

    private fun run(atMs: Long = clock.now) {
        clock.now = atMs
        coordinator.run()
    }

    private fun todo(id: String, title: String, state: TodoState = TodoState.TODO_STATE_ADDED, date: LocalDate = day): TodoCard = todoCard {
        workspaceId = "ws_test"
        todoId = id
        draftId = "draft_test"
        text = title
        reminderTitle = title
        this.state = state
        due = todoDue {
            this.state = TodoDueState.TODO_DUE_STATE_FIXED
            source = TodoDueSource.TODO_DUE_SOURCE_AGENT
            dueDate = date.toString()
        }
        revision = 1
    }

    private fun seed(vararg todos: TodoCard) = vault.saveDraft(
        Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_test")
            .setRecordingId("rec_test")
            .setRevision(1)
            .addAllTodos(todos.toList())
            .build(),
    )

    private fun done(id: String) = vault.saveTodo(vault.todo(id)!!.toBuilder().setState(TodoState.TODO_STATE_DONE).setRevision(2).build())

    private fun card(name: String, reason: String, next: String, todo: TodoCard? = null) =
        BriefCardUi("item_$name", "deal_$name", "brand_$name", name, "案", reason, next, todo)

    private val three = listOf(
        card("山霧美業", "6 天沒有新往來", "打給林經理"),
        card("晨光髮藝", "逾期 2 天", "寄案例"),
        card("小島餐飲", "沒有下一步", "約老闆"),
    )

    private val chaseThree = Chase(3, "山霧美業", "6 天沒有新往來", "打給林經理", null)

    private fun dueIds(notice: MorningNotice) = notice.due.map { it.todoId }

    @Test
    fun `07_30 只響一則：今天先追的家數與第一家，今天到期的併在同一則`() {
        seed(todo("a", "整理欄位對照表"), todo("b", "寄報價"))
        brief.ui = HomeBriefUi(three)
        run()
        assertEquals(at(7, 30), alarms.at)
        assertEquals(0, notifier.rings.size)

        run(at(7, 30))
        val notice = notifier.rings.single()
        assertEquals(chaseThree, notice.chase)
        assertEquals(listOf("a", "b"), dueIds(notice))
        assertEquals(at(7, 30, day.plusDays(1)), alarms.at)

        notifier.clear()
        run(at(9, 0))
        run(at(12, 0))
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `沒有要追的、也沒有到期的就不響；當天稍後才出現的早報留到隔天`() {
        run()
        assertEquals(at(7, 30), alarms.at)
        run(at(7, 30))
        brief.ui = HomeBriefUi(three)
        run(at(10, 0))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)

        run(at(7, 30, day.plusDays(1)))
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `沒取到早報就只提醒到期待辦，之後不再為早報響第二次`() {
        seed(todo("a", "整理欄位對照表"))
        run()
        brief.fetched = false
        run(at(7, 30))
        assertEquals(listOf("a"), dueIds(notifier.rings.single()))
        assertNull(notifier.rings.single().chase)

        brief.fetched = true
        brief.ui = HomeBriefUi(three)
        // 他滑掉了：還貼著的話重貼本來就不出聲，分不出有沒有再響。
        notifier.clear()
        run(at(9, 0))
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `07_30 沒網路又沒有到期的：隔半小時再試，拿到了補一次`() {
        run()
        brief.fetched = false
        run(at(7, 30))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)
        assertEquals(at(8, 0), alarms.at)

        brief.fetched = true
        brief.ui = HomeBriefUi(three)
        run(at(8, 0))
        run(at(8, 30))
        assertEquals(chaseThree, notifier.rings.single().chase)
    }

    @Test
    fun `07_30 手機關機：開機後當天補一次`() {
        seed(todo("a", "整理欄位對照表"))
        brief.ui = HomeBriefUi(three)
        run()
        run(at(10, 0))
        run(at(10, 1))
        assertEquals(listOf("a"), dueIds(notifier.rings.single()))
        assertEquals(chaseThree, notifier.rings.single().chase)
    }

    @Test
    fun `07_30 之前已經做完的不提`() {
        seed(todo("a", "整理欄位對照表"), todo("b", "寄報價"))
        brief.ui = HomeBriefUi(three)
        run()
        done("a")
        brief.ui = HomeBriefUi(three.drop(1))
        run(at(7, 30))
        val notice = notifier.rings.single()
        assertEquals(listOf("b"), dueIds(notice))
        assertEquals("晨光髮藝", notice.chase?.brandName)
        assertEquals(2, notice.chase?.count)
    }

    @Test
    fun `按過明天再提的那一件不列進今天到期`() {
        seed(todo("a", "整理欄位對照表"), todo("b", "寄報價"))
        brief.ui = HomeBriefUi(cards = emptyList(), hiddenTodoIds = setOf("a"))
        run()
        run(at(7, 30))
        assertEquals(listOf("b"), dueIds(notifier.rings.single()))
    }

    @Test
    fun `沒開通知權限：不響，之後給權限也不補`() {
        seed(todo("a", "整理欄位對照表"))
        brief.ui = HomeBriefUi(three)
        run()
        allowed = false
        run(at(7, 30))
        allowed = true
        run(at(9, 0))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)
    }

    @Test
    fun `07_30 正在開會：散會那一刻才響`() {
        seed(todo("a", "整理欄位對照表"))
        brief.ui = HomeBriefUi(three)
        run()
        busy = Busy(meetingEndsAtMs = at(8, 30))
        run(at(7, 30))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)
        assertEquals(at(8, 30), alarms.at)

        busy = Busy()
        run(at(8, 30))
        assertEquals(chaseThree, notifier.rings.single().chase)
        assertEquals(listOf("a"), dueIds(notifier.rings.single()))
    }

    @Test
    fun `錄音中不響，錄完再看`() {
        brief.ui = HomeBriefUi(three)
        run()
        busy = Busy(recording = true)
        run(at(7, 30))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)
        assertEquals(at(7, 45), alarms.at)
        busy = Busy()
        run(at(7, 45))
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `21_00 之後才開機不響`() {
        seed(todo("a", "整理欄位對照表"))
        brief.ui = HomeBriefUi(three)
        run()
        run(at(21, 0))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)
    }

    @Test
    fun `07_30 之後才第一次安裝或換到這個帳號：當天不補早報，隔天照響`() {
        brief.ui = HomeBriefUi(three)
        run(at(10, 0))
        assertEquals(emptyList<MorningNotice>(), notifier.rings)
        run(at(7, 30, day.plusDays(1)))
        assertEquals(1, notifier.rings.size)

        // 換走又換回來。
        notifier.clear()
        coordinator.ownerChanged()
        run(at(10, 0, day.plusDays(1)))
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `通知還貼著時做完一件：內容靜靜換掉；全部做完就收掉`() {
        seed(todo("a", "整理欄位對照表"), todo("b", "寄報價"))
        run()
        run(at(7, 30))

        done("a")
        run(at(8, 0))
        assertEquals(listOf("b"), dueIds(notifier.visible!!))
        done("b")
        run(at(8, 1))
        assertNull(notifier.visible)
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `早報那幾家在手機上都處理掉了就把通知收掉`() {
        brief.ui = HomeBriefUi(three)
        run()
        run(at(7, 30))
        brief.ui = HomeBriefUi(three.drop(1))
        run(at(8, 0))
        assertEquals(2, notifier.visible!!.chase!!.count)
        brief.ui = HomeBriefUi()
        run(at(8, 1))
        assertNull(notifier.visible)
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `早上響過後才復原回來的到期件併進同一則，不另外響；滑掉了就不再響`() {
        seed(todo("a", "整理欄位對照表"), todo("b", "寄報價"), todo("c", "回信"))
        run()
        done("b")
        done("c")
        run(at(7, 30))
        assertEquals(listOf("a"), dueIds(notifier.rings.single()))

        vault.saveTodo(todo("b", "寄報價"))
        run(at(7, 31))
        assertEquals(listOf("a", "b"), dueIds(notifier.visible!!))

        notifier.clear()
        vault.saveTodo(todo("c", "回信"))
        run(at(7, 32))
        assertNull(notifier.visible)
        assertEquals(1, notifier.rings.size)
    }

    @Test
    fun `07_30 之前登入、到點才知道有早報，照樣響`() {
        brief.has = false
        coordinator.ownerChanged()
        run(at(6, 0))
        brief.has = true
        brief.ui = HomeBriefUi(three)
        run(at(7, 30))
        assertEquals(chaseThree, notifier.rings.single().chase)
    }

    /** 通知列：貼著時重貼只換內容（系統 ONLY_ALERT_ONCE），沒貼著時貼上去算響一次。 */
    private class Shade : DueReminderNotifier {
        var visible: MorningNotice? = null
        val rings = mutableListOf<MorningNotice>()

        override fun notify(notice: MorningNotice) {
            if (visible?.day != notice.day) rings += notice
            visible = notice
        }

        override fun showing(day: String): Boolean = visible?.day == day

        override fun dismiss(day: String) {
            if (visible?.day == day) visible = null
        }

        fun clear() {
            visible = null
        }
    }

    private class Brief : MorningBriefSource {
        var ui = HomeBriefUi()
        var fetched = true
        var has = true

        override fun available() = has

        override fun fetchedSince(atMs: Long) = fetched

        override fun snapshot(): HomeBriefUi = ui
    }

    private class Alarms : DueReminderAlarms {
        var at: Long? = null

        override fun scheduleAt(epochMs: Long) {
            at = epochMs
        }

        override fun cancel() {
            at = null
        }
    }
}
