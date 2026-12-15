package com.toptomcruise.missy.v2.data.account

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 改期限後提醒要換到新日期：舊日期已經貼在通知列上的那一則也要收掉；
 * 由背景待送工作（MutationSender.flush）寫回時，跟開著畫面改一樣。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class DueRescheduleNotificationTest : AccountSwitchTestBase() {
    private val taipei = ZoneId.of("Asia/Taipei")

    override val appClock: Clock get() = clock
    override val appZone: ZoneId get() = taipei

    @Test
    fun `改到別天後通知列上舊日期的通知會收掉_背景待送工作寫回也一樣`() = runBlocking {
        val app = launchApp()
        setClock(6, 0, "2025-12-18")
        app.signIn("ws_jia")
        val jia = app.currentAccount()
        val jiaCloud = cloud("ws_jia").reference.apply {
            todoId = "todo_jia_due"
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2025-12-18"
            todoRevision = 3
            replyDueDate = "2025-12-19"
        }
        jia.vault.saveDraft(jiaCloud.serverDraft())
        jia.rescheduleNow()
        assertEquals(listOf(at(7, 30, "2025-12-18")), alarms().map { it.triggerAtTime })

        // 07:30 響了：2025-12-18 的通知貼在通知列上。
        setClock(7, 30, "2025-12-18")
        jia.rescheduleNow()
        assertEquals(listOf("todo_jia_due"), posted().flatMap { it.notificationOwners() })

        // 送出改期限「明天」後把 App 關掉，由背景待送工作寫回（沒有打開任何畫面）。
        val id = jia.repository.todoAction("todo_jia_due", TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "明天")
        assertTrue(id != null)
        val bgApp = launchApp()
        bgApp.awaitAccount("ws_jia")
        bgApp.currentAccount().mutationSender.flush()
        bgApp.currentAccount().awaitReminder()

        // 等 todosChangedListener → requestReminderReschedule() 跑完（CI 較慢時多給一點時間）。
        val deadline = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadline) {
            if (posted().isEmpty() && alarms().map { it.triggerAtTime } == listOf(at(7, 30, "2025-12-19"))) break
            Thread.sleep(20)
        }
        assertTrue(
            "改到明天後，通知列上舊日期（2025-12-18）那一則必須收掉，實際=${posted().flatMap { it.notificationOwners() }}",
            posted().isEmpty(),
        )
        assertEquals(
            "鬧鐘必須改排到新日期 2025-12-19 07:30",
            listOf(at(7, 30, "2025-12-19")),
            alarms().map { it.triggerAtTime },
        )
    }

    private fun setClock(hour: Int, minute: Int, isoDate: String) {
        clock.now = at(hour, minute, isoDate)
    }

    private fun at(hour: Int, minute: Int, isoDate: String): Long =
        ZonedDateTime.of(LocalDate.parse(isoDate), LocalTime.of(hour, minute), taipei).toInstant().toEpochMilli()
}
