package com.toptomcruise.missy.v2.data.platform

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.data.armed.ArmedUnrecordedReason
import com.toptomcruise.missy.v2.notificationOpensArmed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ArmedNotifierTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notifier = ArmedNotifier(app)

    @Test
    fun `重疊跳過與三種未錄都寫出原因，同一場重貼只換不疊`() {
        notifier.skipped("work|ev1|0", "泓宇科技・年度提案", "14:30")
        notifier.skipped("work|ev1|0", "泓宇科技・年度提案", "14:30")
        var posted = shadowOf(manager).allNotifications
        assertEquals(1, posted.size)
        assertEquals("未自動錄音", posted.single().extras.getString(Notification.EXTRA_TITLE))
        assertTrue(posted.single().extras.getString(Notification.EXTRA_TEXT).orEmpty().contains("另一場錄音進行中"))

        notifier.unrecorded("work|ev2|0", "晴禾", "14:00", ArmedUnrecordedReason.READ_FAILED)
        notifier.unrecorded("work|ev3|0", "晴禾", "14:00", ArmedUnrecordedReason.LATE)
        notifier.unrecorded("work|ev4|0", "晴禾", "14:00", ArmedUnrecordedReason.RESTRICTED)
        posted = shadowOf(manager).allNotifications
        assertEquals(4, posted.size)
        val texts = posted.map { it.extras.getString(Notification.EXTRA_TEXT).orEmpty().replace('\u00A0', ' ') }
        assertTrue(texts.any { it.contains("行事曆沒有重新讀到") })
        assertTrue(texts.any { it.contains("超過開始 2 分鐘") })
        assertTrue(texts.any { it.contains("不允許背景開麥克風") })
        assertTrue(posted.filter { it.extras.getString(Notification.EXTRA_TITLE) == "這次沒有錄音" }.size == 3)
    }

    @Test
    fun `未錄通知經不公開入口點回待錄頁`() {
        notifier.unrecorded("work|ev1|0", "晴禾", "14:00", ArmedUnrecordedReason.READ_FAILED)
        val posted = shadowOf(manager).allNotifications.single()
        val open = shadowOf(posted.contentIntent).savedIntent
        assertEquals("com.toptomcruise.missy.v2.NotificationEntry", open.component?.className)
        assertTrue(open.getBooleanExtra("com.toptomcruise.missy.v2.extra.OPEN_ARMED", false))
    }

    @Test
    fun `只有不公開通知入口帶 extra 才開待錄頁`() {
        val direct = Intent(app, MainActivity::class.java).putExtra(ArmedNotifier.EXTRA_OPEN_ARMED, true)
        assertFalse(notificationOpensArmed(direct))
        val entry = Intent().setClassName(app, "com.toptomcruise.missy.v2.NotificationEntry").putExtra(ArmedNotifier.EXTRA_OPEN_ARMED, true)
        assertTrue(notificationOpensArmed(entry))
        assertFalse(notificationOpensArmed(Intent().setClassName(app, "com.toptomcruise.missy.v2.NotificationEntry")))
    }

    @Test
    fun `待命通知有今天勾選行程自動錄文案與停用按鈕`() {
        val notification = ArmedNotifier.standbyNotification(app)
        assertEquals("待錄中", notification.extras.getString(Notification.EXTRA_TITLE))
        assertEquals("今天勾選的行程開始時會自動錄音", notification.extras.getString(Notification.EXTRA_TEXT))
        assertTrue(notification.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals(1, notification.actions.size)
        assertEquals("停用待錄", notification.actions.single().title.toString())
    }
}
