package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 票 #435：會前準備通知的純規則，共用 [NoticeRule]，不另開一套、也不改早報或回信的行為。
 * - 只有已確認商機、且有至少 1 件答應過還沒做的待辦（TODO_STATE_ADDED）才提醒；都準備好了就不吵。
 * - 響的時機是 `startMs - leadMinutes * 60_000L`；過了會議開始時間（`staleAtMs = startMs`）就不再響。
 * - 連著開會錄音中會回 `Wait`；停錄後重算，如果下一場還沒開始就會補響，已經開始就不打斷。
 */
object MeetingPrepNotice {
    val LEAD_OPTIONS: List<Int> = listOf(0, 10, 15, 30, 60)
    const val DEFAULT_LEAD_MINUTES = 30
    private val CLOCK_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    data class Candidate(
        val occurrenceKey: String,
        val title: String,
        val startMs: Long,
        val dealLabel: String,
        val openTodoCount: Int,
    )

    data class KnownMeeting(
        val occurrenceKey: String,
        val title: String,
        val startMs: Long,
        val dealId: String,
    )

    data class CancelledMeeting(
        val occurrenceKey: String,
        val title: String,
        val startMs: Long,
    )

    data class Plan(
        val ring: List<Candidate>,
        val nextAtMs: Long?,
    )

    fun keyOf(occurrenceKey: String): String = "meeting_prep:$occurrenceKey"

    fun leadLabel(minutes: Int): String =
        if (minutes <= 0) "開始時" else "${numberWithUnit(minutes, "分鐘")}前"

    fun fireAtMs(startMs: Long, leadMinutes: Int): Long =
        startMs - leadMinutes.coerceAtLeast(0) * 60_000L

    fun titleOf(candidate: Candidate): String =
        candidate.dealLabel.trim().ifEmpty { candidate.title.trim() }.ifEmpty { "下一場會議" }

    fun bodyOf(candidate: Candidate): String =
        "還有${numberWithUnit(candidate.openTodoCount, "件")}答應的事還沒做，打開看會前準備"

    fun cancelledLineOf(cancelled: CancelledMeeting, zone: ZoneId): String {
        val clock = Instant.ofEpochMilli(cancelled.startMs).atZone(zone).toLocalTime().format(CLOCK_FMT)
        val name = cancelled.title.trim().ifEmpty { "會議" }
        return "原訂 $clock「$name」已取消"
    }

    /** 比對上次追蹤的未來會議與這次重讀的行程，找出被取消（消失且尚未開始）的會議。 */
    fun detectCancelled(
        previouslyKnown: List<KnownMeeting>,
        currentOccurrenceKeys: Set<String>,
        nowMs: Long,
    ): List<CancelledMeeting> = previouslyKnown
        .filter { it.startMs > nowMs && it.occurrenceKey !in currentOccurrenceKeys }
        .map { CancelledMeeting(it.occurrenceKey, it.title, it.startMs) }

    fun plan(
        candidates: List<Candidate>,
        told: List<NoticeRule.Told>,
        moment: NoticeRule.Moment,
        leadMinutes: Int,
    ): Plan {
        val runningTold = told.toMutableList()
        val ring = mutableListOf<Candidate>()
        var nextAtMs: Long? = null
        fun noteNext(atMs: Long) {
            if (nextAtMs == null || atMs < nextAtMs!!) nextAtMs = atMs
        }

        val ordered = candidates
            .filter { it.occurrenceKey.isNotBlank() && it.openTodoCount > 0 }
            .sortedWith(compareBy<Candidate> { it.startMs }.thenBy { it.occurrenceKey })

        for (candidate in ordered) {
            val key = keyOf(candidate.occurrenceKey)
            if (runningTold.any { it.key == key }) continue
            val fireAt = fireAtMs(candidate.startMs, leadMinutes)
            if (moment.nowMs < fireAt) {
                noteNext(fireAt)
                continue
            }
            val verdict = NoticeRule.decide(
                NoticeRule.Notice(key, NoticeRule.Kind.DAYTIME, staleAtMs = candidate.startMs),
                runningTold,
                moment,
            )
            when (verdict) {
                NoticeRule.Verdict.Ring -> {
                    ring += candidate
                    runningTold += NoticeRule.Told(key, NoticeRule.Kind.DAYTIME, moment.nowMs)
                }
                is NoticeRule.Verdict.Wait -> noteNext(verdict.atMs)
                NoticeRule.Verdict.NextBrief, NoticeRule.Verdict.Never -> Unit
            }
        }
        return Plan(ring = ring, nextAtMs = nextAtMs)
    }

    /** 給早報用：現在是否還有沒講過的取消會議。 */
    fun morningLines(cancelled: List<CancelledMeeting>, zone: ZoneId): List<String> =
        cancelled.sortedBy { it.startMs }.map { cancelledLineOf(it, zone) }
}
