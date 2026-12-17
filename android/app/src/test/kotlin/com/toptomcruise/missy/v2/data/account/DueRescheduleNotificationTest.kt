package com.toptomcruise.missy.v2.data.account

import com.toptomcruise.missy.v2.data.todoAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.draft.mutationWork
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 改期限後提醒要換到新日期：舊日期已經貼在通知列上的那一則也要收掉；
 * 由背景待送工作（LegacyWriteDrain.flush）寫回時，跟開著畫面改一樣。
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
        bgApp.currentAccount().legacyDrain.drain()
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

    /**
     * 背景工作回報的這一刻就是程序可能被凍結的一刻：重算還沒做完就回報，舊通知沒收、新鬧鐘沒排，
     * 之後也沒有人再算一次。這裡讓重算停在門口（同一個 Coordinator 一次只跑一次），
     * 工作沒等它就一定會先回報；放行後回報的那一刻，通知與鬧鐘都必須已經是新的。
     */
    @Test
    fun `背景待送工作要等提醒重算做完才回報`() = runBlocking {
        val app = launchApp()
        setClock(6, 0, "2025-12-18")
        app.signIn("ws_bg")
        val first = app.currentAccount()
        val firstCloud = cloud("ws_bg").reference.apply {
            todoId = "todo_bg_due"
            todoState = TodoState.TODO_STATE_ADDED
            todoDueDate = "2025-12-18"
            todoRevision = 3
            replyDueDate = "2025-12-19"
        }
        first.vault.saveDraft(firstCloud.serverDraft())
        first.rescheduleNow()
        assertEquals(listOf(at(7, 30, "2025-12-18")), alarms().map { it.triggerAtTime })

        // 07:30 響了：2025-12-18 的通知貼在通知列上。
        setClock(7, 30, "2025-12-18")
        first.rescheduleNow()
        assertEquals(listOf("todo_bg_due"), posted().flatMap { it.notificationOwners() })

        // 送出改期限「明天」後把 App 關掉，只剩背景待送工作。
        val id = first.repository.todoAction("todo_bg_due", TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "明天")
        assertTrue(id != null)
        val bgApp = launchApp()
        bgApp.awaitAccount("ws_bg")
        // App 啟動時自己排的那一次重算也是背景的：先讓它做完，才不會蓋掉工作寫回來之後的結果。
        bgApp.currentAccount().awaitReminder()
        val account = bgApp.currentAccount()

        // 重算本身是同一個 Coordinator 上的一次 run（一次只跑一次）：抓著它就等於「重算還沒做完」。
        var worker: CompletableFuture<ListenableWorker.Result>? = null
        synchronized(account.reminders) {
            worker = CompletableFuture.supplyAsync { runBlocking { mutationWork(context, account) } }
            // 重算被擋在門外時，工作再快也只能等到它做完；先回來就代表沒有等。
            val early = try {
                worker!!.get(1, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                null
            }
            assertNull("提醒重算還沒做完，背景工作就不能先回報；實際上先回了 $early", early)
        }

        // 放行重算；工作等的就是這一段，回報時它一定已經做完。
        val result = worker!!.get(10, TimeUnit.SECONDS)
        assertTrue("背景待送工作這一輪要算做完了，實際=$result", result is ListenableWorker.Result.Success)
        assertEquals(
            "舊日期（2025-12-18）那一則必須已經收掉，實際=${posted().flatMap { it.notificationOwners() }}",
            emptyList<String>(),
            posted().flatMap { it.notificationOwners() },
        )
        assertEquals(
            "鬧鐘必須已經排到新日期 2025-12-19 07:30",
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
