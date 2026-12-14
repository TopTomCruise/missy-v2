package com.toptomcruise.missy.v2.data.platform

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.notificationTodoId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 鎖定畫面提醒：一則對一件、tag 固定（todo_id＋日期），重貼只換不疊。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ReminderNotifierTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notifier = ReminderNotifier(app)

    @Test
    fun `同一件重複貼只留一則，標題只有短主題並帶 todo_id`() {
        val item = DueReminderItem("todo_1", "draft_1", "2026-12-14", 0, "整理欄位對照表")

        notifier.notify(item)
        notifier.notify(item)

        val notifications = shadowOf(manager).allNotifications
        assertEquals(1, notifications.size)
        val notification = notifications.single()
        assertEquals("今天到期", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("整理欄位對照表", notification.extras.getString(Notification.EXTRA_TEXT))
        val intent = shadowOf(notification.contentIntent).savedIntent
        assertEquals("todo_1", intent.getStringExtra(ReminderNotifier.EXTRA_TODO_ID))
        assertEquals(ReminderNotifier.NOTIFICATION_ENTRY, intent.component?.className)
        assertTrue(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        val shown = "${notification.extras.getString(Notification.EXTRA_TITLE)} ${notification.extras.getString(Notification.EXTRA_TEXT)}"
        assertFalse(shown.contains("林經理"))
        assertFalse(shown.contains("晴禾"))
    }

    @Test
    fun `系統隱藏敏感通知時，鎖定畫面只顯示通用句`() {
        val unsafe = "寄晴禾林經理30萬報價"
        notifier.notify(DueReminderItem("todo_1", "draft_1", "2026-12-14", 0, unsafe))

        val notification = shadowOf(manager).allNotifications.single()
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        // 一般版本（解鎖後）仍顯示模型寫的短主題。
        assertEquals("今天到期", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(unsafe, notification.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(unsafe, notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString())

        val publicVersion = notification.publicVersion
        assertEquals("今天到期", publicVersion.extras.getString(Notification.EXTRA_TITLE))
        assertEquals(DueReminder.FALLBACK_TITLE, publicVersion.extras.getString(Notification.EXTRA_TEXT))
        assertEquals(
            DueReminder.FALLBACK_TITLE,
            publicVersion.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString(),
        )
        assertEquals(notification.channelId, publicVersion.channelId)
        val shown = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT)
            .joinToString(" ") { publicVersion.extras.getCharSequence(it)?.toString().orEmpty() }
        listOf("晴禾", "林經理", "30萬").forEach { assertFalse(shown, it in shown) }
    }

    @Test
    fun `公開的 MainActivity 忽略 todo_id；只有不公開的通知入口才讀`() {
        val direct = Intent(app, MainActivity::class.java)
            .putExtra(ReminderNotifier.EXTRA_TODO_ID, "todo_spoof")
        assertNull(notificationTodoId(direct))

        val entry = Intent().setClassName(app, ReminderNotifier.NOTIFICATION_ENTRY)
            .putExtra(ReminderNotifier.EXTRA_TODO_ID, "todo_1")
        assertEquals("todo_1", notificationTodoId(entry))
    }

    @Test
    fun `兩個待辦的點擊資料各自獨立，不因 32 位元 hash 碰撞互換`() {
        notifier.notify(DueReminderItem("todo_an_0", "draft_an", "2026-12-14", 0, "第一件"))
        val first = shadowOf(manager).allNotifications.single().contentIntent
        assertEquals("todo_an_0", notificationTodoId(shadowOf(first).savedIntent))

        notifier.notify(DueReminderItem("todo_c0_0", "draft_c0", "2026-12-14", 0, "第二件"))
        assertEquals(2, shadowOf(manager).allNotifications.size)
        assertEquals("todo_an_0", notificationTodoId(shadowOf(first).savedIntent))
    }

    @Test
    fun `同一天兩件各一則，收掉其中一件只留另一件`() {
        notifier.notify(DueReminderItem("todo_1", "draft_1", "2026-12-14", 0, "整理欄位對照表"))
        notifier.notify(DueReminderItem("todo_2", "draft_1", "2026-12-14", 0, "約對齊匯入欄位"))
        assertEquals(2, shadowOf(manager).allNotifications.size)

        notifier.cancel("todo_1", "2026-12-14")
        assertEquals(1, shadowOf(manager).allNotifications.size)
    }
}
