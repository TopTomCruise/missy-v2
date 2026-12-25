package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.domain.MailNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 票 #433：客戶回信通知規則與共用「響過了沒」（ToldNotices）。 */
class MailNoticeTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 12, 14)

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date, LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

    private fun mail(
        id: String,
        receivedAtMs: Long,
        brandId: String = "brand_mist",
        brandName: String = "山霧美業",
        dealId: String = "deal_mist",
        excerpt: String = "請問報價單何時寄？",
    ): WaitingMail = WaitingMail.newBuilder()
        .setMailId(id)
        .setBrandId(brandId)
        .setBrandDisplayName(brandName)
        .setDealId(dealId)
        .setSenderName("Amy")
        .setReceivedOn(day.toString())
        .setReceivedAtMs(receivedAtMs)
        .setExcerpt(excerpt)
        .build()

    @Test
    fun `白天來信且在等回覆才響，同一封不會響第二次`() {
        val clock = FixedClock(at(10, 0))
        val vault = testVault(clock)
        val rang = mutableListOf<WaitingMail>()
        val coordinator = MailReplyCoordinator(vault, { rang += it }, clock, { zone }, { true })

        val item = mail("m1", at(9, 50))
        assertEquals(MailReplyCoordinator.Outcome(1, null), coordinator.process(listOf(item)))
        assertEquals(1, rang.size)
        assertEquals("山霧美業回信了，在等你", MailNotice.titleOf(rang.single()))
        assertEquals("請問報價單何時寄？", MailNotice.bodyOf(rang.single()))
        assertTrue(ToldNotices(vault).has("mail:m1"))

        // 重跑同一封：不再響。
        assertEquals(MailReplyCoordinator.Outcome(0, null), coordinator.process(listOf(item)))
        assertEquals(1, rang.size)
    }

    @Test
    fun `晚上或清晨來信不單獨響，隔天早上也不補響`() {
        val clock = FixedClock(at(22, 0))
        val vault = testVault(clock)
        val rang = mutableListOf<WaitingMail>()
        val coordinator = MailReplyCoordinator(vault, { rang += it }, clock, { zone }, { true })

        val late = mail("m_late", at(21, 30))
        val early = mail("m_early", at(6, 0, day.plusDays(1)))
        assertEquals(0, coordinator.process(listOf(late)).fired)

        clock.now = at(8, 0, day.plusDays(1))
        assertEquals(0, coordinator.process(listOf(late, early)).fired)
        assertTrue(rang.isEmpty())
    }

    @Test
    fun `開會中回傳會議結束時間等待，不記成已響；結束後再跑才響`() {
        val clock = FixedClock(at(14, 0))
        val vault = testVault(clock)
        val rang = mutableListOf<WaitingMail>()
        var meetingEnd: Long? = at(14, 45)
        val coordinator = MailReplyCoordinator(vault, { rang += it }, clock, { zone }, { true }, { Busy(meetingEndsAtMs = meetingEnd) })

        val item = mail("m_meet", at(13, 55))
        val wait = coordinator.process(listOf(item))
        assertEquals(0, wait.fired)
        assertEquals(at(14, 45), wait.retryAtMs)
        assertTrue(rang.isEmpty())

        meetingEnd = null
        clock.now = at(14, 45)
        val done = coordinator.process(listOf(item))
        assertEquals(1, done.fired)
        assertNull(done.retryAtMs)
        assertEquals(1, rang.size)
    }

    @Test
    fun `白天最多響 2 則，且跟早上那一則共用 ToldNotices 不互扣額度`() {
        val clock = FixedClock(at(10, 0))
        val vault = testVault(clock)
        val told = ToldNotices(vault)
        told.mark("morning:$day", NoticeRule.Kind.MORNING, at(7, 30))

        val rang = mutableListOf<WaitingMail>()
        val coordinator = MailReplyCoordinator(vault, { rang += it }, clock, { zone }, { true })
        val batch = listOf(
            mail("m1", at(9, 10)),
            mail("m2", at(9, 20)),
            mail("m3", at(9, 30)),
        )
        assertEquals(2, coordinator.process(batch).fired)
        assertEquals(listOf("m1", "m2"), rang.map { it.mailId })
    }

    @Test
    fun `沒通知權限或缺商機 ID 不響也不記成已響`() {
        val clock = FixedClock(at(10, 0))
        val vault = testVault(clock)
        val rang = mutableListOf<WaitingMail>()
        var allowed = false
        val coordinator = MailReplyCoordinator(vault, { rang += it }, clock, { zone }, { allowed })

        assertEquals(0, coordinator.process(listOf(mail("m1", at(9, 50)))).fired)
        allowed = true
        assertEquals(0, coordinator.process(listOf(mail("m_no_deal", at(9, 50), dealId = ""))).fired)
        assertEquals(1, coordinator.process(listOf(mail("m1", at(9, 50)))).fired)
    }

    @Test
    fun `錄音中先不響也不記成已響，照 NoticeRule 隔 15 分鐘再看`() {
        val clock = FixedClock(at(14, 0))
        val vault = testVault(clock)
        val rang = mutableListOf<WaitingMail>()
        var recording = true
        val coordinator = MailReplyCoordinator(vault, { rang += it }, clock, { zone }, { true }, { Busy(recording = recording) })

        val item = mail("m_rec", at(13, 55))
        val wait = coordinator.process(listOf(item))
        assertEquals(0, wait.fired)
        assertEquals(at(14, 15), wait.retryAtMs)
        assertTrue(rang.isEmpty())

        recording = false
        clock.now = at(14, 15)
        val done = coordinator.process(listOf(item))
        assertEquals(1, done.fired)
        assertNull(done.retryAtMs)
        assertEquals(1, rang.size)
    }

    @Test
    fun `固定檢查叫醒時間排在台北 12_15 與 18_15`() {
        assertEquals(at(12, 15), MailNotice.nextCheckAtMs(at(8, 0)))
        assertEquals(at(18, 15), MailNotice.nextCheckAtMs(at(12, 15)))
        assertEquals(at(12, 15, day.plusDays(1)), MailNotice.nextCheckAtMs(at(18, 15)))
    }
}
