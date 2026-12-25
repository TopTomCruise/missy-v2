package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.data.domain.NoticeRule.Kind
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Moment
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Notice
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Told
import com.toptomcruise.missy.v2.data.domain.NoticeRule.Verdict
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.constraints.IntRange
import net.jqwik.api.constraints.Size
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 隨機時間線：每一步往後走一段、錄音或開會與否、丟一件事進來。
 * 安靜時段、上限、不重講這三條由測試自己算，不問規則。固定種子，CI 每次同一批。
 */
class NoticeRulePropertyTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val start = ZonedDateTime.of(LocalDate.of(2026, 12, 14), LocalTime.MIDNIGHT, zone).toInstant().toEpochMilli()

    @Property(tries = 1000, seed = "432")
    fun `安靜時段永遠不響、一天不超過上限、同一件事不響第二次`(
        @ForAll @Size(min = 1, max = 80) steps: List<@IntRange(min = 0, max = 1_000_000) Int>,
    ) {
        var now = start
        val told = mutableListOf<Told>()
        val rung = mutableListOf<Triple<String, Kind, ZonedDateTime>>()
        for (seed in steps) {
            val random = java.util.Random(seed.toLong())
            now += (random.nextInt(240) + 1) * 60_000L
            val recording = random.nextInt(5) == 0
            val meetingEnds = if (random.nextInt(4) == 0) now + (random.nextInt(180) - 30) * 60_000L else null
            val kind = if (random.nextInt(3) == 0) Kind.MORNING else Kind.DAYTIME
            val time = Instant.ofEpochMilli(now).atZone(zone)
            val key = if (kind == Kind.MORNING) "morning:${time.toLocalDate()}" else "event:${random.nextInt(12)}"
            val stale = if (kind == Kind.DAYTIME && random.nextInt(4) == 0) now + (random.nextInt(240) - 60) * 60_000L else null

            val verdict = NoticeRule.decide(Notice(key, kind, stale), told, Moment(now, zone, recording, meetingEnds))

            val quiet = time.toLocalTime() < LocalTime.of(7, 30) || time.toLocalTime() >= LocalTime.of(21, 0)
            val busy = recording || (meetingEnds != null && meetingEnds > now)
            val sameDay = rung.count { it.second == kind && it.third.toLocalDate() == time.toLocalDate() }
            val full = sameDay >= if (kind == Kind.MORNING) 1 else 2
            val repeated = rung.any { it.first == key }
            val expired = stale != null && now >= stale
            if (quiet || busy || full || repeated || expired) {
                assertTrue(verdict != Verdict.Ring, "不該響：$time $key quiet=$quiet busy=$busy full=$full repeated=$repeated expired=$expired")
                if (verdict is Verdict.Wait) assertTrue(verdict.atMs > now, "再看的時間要在後面")
            } else {
                // 沒有任何理由不響就要響；永遠不響的規則過不了。
                assertEquals(Verdict.Ring, verdict, "該響沒響：$time $key")
                told += Told(key, kind, now)
                rung += Triple(key, kind, time)
            }
        }
    }
}
