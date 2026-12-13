package com.toptomcruise.missy.v2.data.platform

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        val shown = "${notification.extras.getString(Notification.EXTRA_TITLE)} ${notification.extras.getString(Notification.EXTRA_TEXT)}"
        assertFalse(shown.contains("林經理"))
        assertFalse(shown.contains("晴禾"))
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
