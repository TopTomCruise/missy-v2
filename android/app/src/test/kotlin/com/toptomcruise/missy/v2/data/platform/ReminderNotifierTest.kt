package com.toptomcruise.missy.v2.data.platform

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.data.domain.Chase
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import com.toptomcruise.missy.v2.notificationMailDeal
import com.toptomcruise.missy.v2.notificationOpensHome
import com.toptomcruise.missy.v2.notificationTodoId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 票 #432：早上那一則寫什麼、鎖定畫面露什麼、點下去去哪、同一天重貼只換不疊。 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class ReminderNotifierTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val manager: NotificationManager = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val notifier = ReminderNotifier(app)

    private fun item(id: String, title: String) = DueReminderItem(id, "draft_1", "2026-12-14", 0, title)

    private fun notice(vararg due: DueReminderItem, chase: Chase? = null, day: String = "2026-12-14") =
        MorningNotice(day, due.toList(), chase)

    private val chase = Chase(3, "山霧美業", "6 天沒有新往來", "打給林經理，問報價看得怎麼樣", "todo_case")

    private fun only(): Notification = shadowOf(manager).allNotifications.single()

    private fun Notification.text(extra: String): String = extras.getCharSequence(extra)?.toString().orEmpty()

    private fun Notification.everything(): String =
        listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).joinToString(" ") { text(it) }

    private fun Notification.tapped(): Intent = shadowOf(contentIntent).savedIntent

    @Test
    fun `今天先追：標題是家數、第一行是第一家的重點，到期的併在下面；點了回首頁`() {
        notifier.notify(notice(item("todo_case", "寄案例給陳店長"), item("todo_b", "整理欄位對照表"), chase = chase))

        val notification = only()
        assertEquals("今天先追 3\u00A0家", notification.text(Notification.EXTRA_TITLE))
        assertEquals("山霧美業：6 天沒有新往來", notification.text(Notification.EXTRA_TEXT))
        assertEquals(
            "山霧美業：6 天沒有新往來\n打給林經理，問報價看得怎麼樣\n今天到期 1\u00A0件：整理欄位對照表",
            notification.text(Notification.EXTRA_BIG_TEXT),
        )
        assertTrue(notificationOpensHome(notification.tapped()))
        assertNull(notificationTodoId(notification.tapped()))
        assertTrue(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
    }

    @Test
    fun `鎖定畫面設為隱藏內容時只寫通用句，不露客戶名`() {
        notifier.notify(notice(item("todo_b", "寄晴禾林經理30萬報價"), chase = chase))

        val notification = only()
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val publicVersion = notification.publicVersion
        assertEquals("今天先追", publicVersion.text(Notification.EXTRA_TITLE))
        assertEquals("打開看今天要追誰", publicVersion.text(Notification.EXTRA_TEXT))
        listOf("山霧", "林經理", "晴禾", "30萬").forEach { assertFalse(publicVersion.everything(), it in publicVersion.everything()) }
        assertEquals(notification.channelId, publicVersion.channelId)
    }

    @Test
    fun `只有一件到期：照原來的樣子，點了開那一件`() {
        notifier.notify(notice(item("todo_1", "寄晴禾林經理30萬報價")))

        val notification = only()
        assertEquals("今天到期", notification.text(Notification.EXTRA_TITLE))
        assertEquals("寄晴禾林經理30萬報價", notification.text(Notification.EXTRA_TEXT))
        assertEquals("todo_1", notificationTodoId(notification.tapped()))
        assertFalse(notificationOpensHome(notification.tapped()))
        val publicVersion = notification.publicVersion
        assertEquals("今天到期", publicVersion.text(Notification.EXTRA_TITLE))
        assertEquals(DueReminder.FALLBACK_TITLE, publicVersion.text(Notification.EXTRA_TEXT))
        assertEquals(DueReminder.FALLBACK_TITLE, publicVersion.text(Notification.EXTRA_BIG_TEXT))
    }

    @Test
    fun `多件到期併成一則，通用句不重複列；點了回首頁`() {
        notifier.notify(notice(item("a", "整理欄位對照表"), item("b", DueReminder.FALLBACK_TITLE), item("c", "約對齊匯入欄位")))

        val notification = only()
        assertEquals("今天到期 3\u00A0件", notification.text(Notification.EXTRA_TITLE))
        assertEquals("整理欄位對照表、約對齊匯入欄位", notification.text(Notification.EXTRA_TEXT))
        assertTrue(notificationOpensHome(notification.tapped()))
        assertFalse(notification.publicVersion.everything(), "整理" in notification.publicVersion.everything())
    }

    @Test
    fun `同一天重貼只換內容、不疊；通知列上只留最新那一天`() {
        notifier.notify(notice(item("a", "甲"), item("b", "乙")))
        notifier.notify(notice(item("b", "乙")))
        assertEquals("乙", only().text(Notification.EXTRA_TEXT))
        assertTrue(notifier.showing("2026-12-14"))

        notifier.notify(notice(item("c", "丙"), day = "2026-12-15"))
        assertEquals("丙", only().text(Notification.EXTRA_TEXT))
        assertFalse(notifier.showing("2026-12-14"))
        notifier.dismiss("2026-12-15")
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun `按完成只收掉只講那一件的那一則`() {
        notifier.notify(notice(item("a", "甲"), item("b", "乙")))
        notifier.cancel("a", "2026-12-14")
        assertEquals(1, shadowOf(manager).allNotifications.size)

        notifier.notify(notice(item("a", "甲"), chase = chase))
        notifier.cancel("a", "2026-12-14")
        assertEquals(1, shadowOf(manager).allNotifications.size)

        notifier.notify(notice(item("a", "甲")))
        notifier.cancel("a", "2026-12-14")
        assertEquals(0, shadowOf(manager).allNotifications.size)
    }

    @Test
    fun `公開的 MainActivity 忽略通知的 extra；只有不公開的通知入口才讀`() {
        val direct = Intent(app, MainActivity::class.java)
            .putExtra(ReminderNotifier.EXTRA_TODO_ID, "todo_spoof")
            .putExtra(ReminderNotifier.EXTRA_OPEN_HOME, true)
        assertNull(notificationTodoId(direct))
        assertFalse(notificationOpensHome(direct))

        val entry = Intent().setClassName(app, ReminderNotifier.NOTIFICATION_ENTRY)
            .putExtra(ReminderNotifier.EXTRA_TODO_ID, "todo_1")
        assertEquals("todo_1", notificationTodoId(entry))
    }

    @Test
    fun `客戶回信通知：標題與一句重點正確、鎖定畫面不露客戶名、點了開商機`() {
        val mail = WaitingMail.newBuilder()
            .setMailId("m_42")
            .setBrandId("brand_mist")
            .setBrandDisplayName("山霧美業")
            .setDealId("deal_mist")
            .setSenderName("Amy")
            .setReceivedOn("2026-12-14")
            .setReceivedAtMs(1000L)
            .setExcerpt("請問報價單何時寄？")
            .build()
        notifier.notifyMailReply(mail)

        val notification = only()
        assertEquals("山霧美業回信了，在等你", notification.text(Notification.EXTRA_TITLE))
        assertEquals("請問報價單何時寄？", notification.text(Notification.EXTRA_TEXT))
        assertEquals("brand_mist" to "deal_mist", notificationMailDeal(notification.tapped()))
        assertTrue(notification.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val publicVersion = notification.publicVersion
        assertEquals("客戶回信了", publicVersion.text(Notification.EXTRA_TITLE))
        assertEquals("打開查看內容", publicVersion.text(Notification.EXTRA_TEXT))
        listOf("山霧", "報價單").forEach { assertFalse(publicVersion.everything(), it in publicVersion.everything()) }

        val spoof = Intent(app, MainActivity::class.java)
            .putExtra(ReminderNotifier.EXTRA_BRAND_ID, "brand_mist")
            .putExtra(ReminderNotifier.EXTRA_DEAL_ID, "deal_mist")
        assertNull(notificationMailDeal(spoof))
    }

    @Test
    fun `早報同時有幫我盯著與取消的會議時_兩者都在且鎖定畫面不露客戶名`() {
        val watch = com.toptomcruise.missy.v2.WatchRule.newBuilder()
            .setWatchId("w_1")
            .setBrandName("山霧美業")
            .setTriggerTitle("山霧美業：林經理回信")
            .setTriggerBody("下週可以安排")
            .build()
        val combined = MorningNotice(
            day = "2026-12-19",
            due = emptyList(),
            chase = null,
            watchItems = listOf(watch),
            cancelledMeetings = listOf("晴禾週會已取消"),
        )
        notifier.notify(combined)

        val notification = only()
        val bigText = notification.text(Notification.EXTRA_BIG_TEXT)
        assertTrue("應含幫我盯著：$bigText", "山霧美業：下週可以安排" in bigText)
        assertTrue("應含取消會議：$bigText", "晴禾週會已取消" in bigText)
        assertTrue(notificationOpensHome(notification.tapped()))
        val publicText = notification.publicVersion.everything()
        listOf("山霧", "林經理", "下週", "晴禾").forEach { assertFalse(publicText, it in publicText) }
    }
}
