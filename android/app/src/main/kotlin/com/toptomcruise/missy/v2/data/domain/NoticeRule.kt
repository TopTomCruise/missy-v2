package com.toptomcruise.missy.v2.data.domain

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/**
 * 所有主動通知共用的「要不要響」（票 #432，父票 #430 第 2、7 條）。
 * 純函式：現在幾點、有沒有在錄音或開會、先前響過什麼都由呼叫端給。拿不準就不響。
 */
object NoticeRule {
    val QUIET_FROM: LocalTime = LocalTime.of(21, 0)
    val QUIET_UNTIL: LocalTime = LocalTime.of(7, 30)

    /** 早上那一則不算在白天的次數裡。 */
    const val DAYTIME_PER_DAY = 2

    /** 錄音什麼時候停不知道：隔這麼久再看一次。 */
    const val RECHECK_MS = 15 * 60_000L

    enum class Kind { MORNING, DAYTIME }

    /** [key] 代表「哪一件事」：響過就不再響。[staleAtMs] 之後這件事就過時了。 */
    data class Notice(val key: String, val kind: Kind, val staleAtMs: Long? = null)

    data class Told(val key: String, val kind: Kind, val atMs: Long)

    data class Moment(
        val nowMs: Long,
        val zone: ZoneId,
        val recording: Boolean = false,
        /** 行事曆上開著的會到幾點；沒在開會或讀不到是 null。 */
        val meetingEndsAtMs: Long? = null,
    )

    sealed interface Verdict {
        data object Ring : Verdict

        /** 先不響，[atMs] 再問一次。 */
        data class Wait(val atMs: Long) : Verdict

        /** 不單獨響，留給下一則早報。 */
        data object NextBrief : Verdict

        /** 不響了：講過了，或今天早上那一則的時間過了。 */
        data object Never : Verdict
    }

    fun decide(notice: Notice, told: List<Told>, moment: Moment): Verdict {
        if (told.any { it.key == notice.key }) return Verdict.Never
        val zone = moment.zone
        val now = Instant.ofEpochMilli(moment.nowMs).atZone(zone)
        val today = now.toLocalDate()
        fun at(time: LocalTime): Long = today.atTime(time).atZone(zone).toInstant().toEpochMilli()
        val morning = notice.kind == Kind.MORNING
        // 現在響不了、之後也沒有今天的機會時的答案。
        val missed = if (morning) Verdict.Never else Verdict.NextBrief
        val sameDay = told.count { it.kind == notice.kind && Instant.ofEpochMilli(it.atMs).atZone(zone).toLocalDate() == today }
        if (sameDay >= if (morning) 1 else DAYTIME_PER_DAY) return missed
        val staleAt = notice.staleAtMs
        if (staleAt != null && moment.nowMs >= staleAt) return missed
        // 安靜時段一結束就是早報，白天的事直接併進去。
        if (now.toLocalTime() < QUIET_UNTIL) return if (morning) Verdict.Wait(at(QUIET_UNTIL)) else Verdict.NextBrief
        if (now.toLocalTime() >= QUIET_FROM) return missed
        val freeAt = listOfNotNull(
            moment.meetingEndsAtMs?.takeIf { it > moment.nowMs },
            (moment.nowMs + RECHECK_MS).takeIf { moment.recording },
        ).maxOrNull() ?: return Verdict.Ring
        if (freeAt >= at(QUIET_FROM) || (staleAt != null && freeAt >= staleAt)) return missed
        return Verdict.Wait(freeAt)
    }
}
