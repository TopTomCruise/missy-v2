package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.data.domain.NoticeRule.Kind
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Moment
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Notice
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Told
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Verdict
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** 票 #432：所有主動通知共用的「要不要響」。時間、錄音、開會、響過什麼都由測試給。 */
class NoticeRuleTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.of(2026, 12, 14)

    private fun at(hour: Int, minute: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date, LocalTime.of(hour, minute), zone).toInstant().toEpochMilli()

    private val morning = Notice("morning:2026-12-14", Kind.MORNING)
    private val reply = Notice("reply:msg_1", Kind.DAYTIME)

    private fun decide(notice: Notice, nowMs: Long, told: List<Told> = emptyList(), recording: Boolean = false, meetingEnds: Long? = null) =
        NoticeRule.decide(notice, told, Moment(nowMs, zone, recording, meetingEnds))

    @Test
    fun `07_30 起到 21_00 前、手上沒事就響`() {
        assertEquals(Verdict.Ring, decide(morning, at(7, 30)))
        assertEquals(Verdict.Ring, decide(reply, at(20, 59)))
    }

    @Test
    fun `21_00 到 07_30 不響：白天的事留到早報，早報當天過了就不補`() {
        assertEquals(Verdict.Wait(at(7, 30)), decide(morning, at(7, 29)))
        assertEquals(Verdict.Never, decide(morning, at(21, 0)))
        assertEquals(Verdict.NextBrief, decide(reply, at(21, 0)))
        assertEquals(Verdict.NextBrief, decide(reply, at(6, 0)))
    }

    @Test
    fun `錄音中不響：過一會再看`() {
        assertEquals(Verdict.Wait(at(10, 15)), decide(morning, at(10, 0), recording = true))
        assertEquals(Verdict.Wait(at(10, 15)), decide(reply, at(10, 0), recording = true))
    }

    @Test
    fun `開會中不響：散會那一刻再看；散了就照響`() {
        assertEquals(Verdict.Wait(at(11, 0)), decide(reply, at(10, 0), meetingEnds = at(11, 0)))
        assertEquals(Verdict.Ring, decide(reply, at(11, 0), meetingEnds = at(11, 0)))
    }

    @Test
    fun `結束時已經過時或進了安靜時段，留到隔天早報`() {
        val expiring = reply.copy(staleAtMs = at(10, 30))
        assertEquals(Verdict.NextBrief, decide(expiring, at(10, 0), meetingEnds = at(11, 0)))
        assertEquals(Verdict.NextBrief, decide(expiring, at(10, 30)))
        assertEquals(Verdict.NextBrief, decide(reply, at(20, 0), meetingEnds = at(21, 30)))
        assertEquals(Verdict.Never, decide(morning, at(20, 0), meetingEnds = at(21, 30)))
    }

    @Test
    fun `白天一天最多 2 次，早上那一則不算；隔天重新算`() {
        val morningTold = Told("morning:2026-12-14", Kind.MORNING, at(7, 30))
        val one = listOf(morningTold, Told("reply:a", Kind.DAYTIME, at(9, 0)))
        assertEquals(Verdict.Ring, decide(reply, at(10, 0), one))
        val two = one + Told("reply:b", Kind.DAYTIME, at(9, 30))
        assertEquals(Verdict.NextBrief, decide(reply, at(10, 0), two))
        assertEquals(Verdict.Ring, decide(reply, at(10, 0, day.plusDays(1)), two))
    }

    @Test
    fun `同一件事只講一次，隔幾天也一樣；早報一天一則`() {
        val told = listOf(Told("reply:msg_1", Kind.DAYTIME, at(9, 0)), Told("morning:2026-12-14", Kind.MORNING, at(7, 30)))
        assertEquals(Verdict.Never, decide(reply, at(10, 0, day.plusDays(3)), told))
        assertEquals(Verdict.Never, decide(morning, at(10, 0), told))
        assertEquals(Verdict.Never, decide(Notice("morning:other", Kind.MORNING), at(10, 0), told))
    }
}
