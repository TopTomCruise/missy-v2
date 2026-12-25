package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import java.time.Instant
import java.time.ZoneId

/**
 * 幫我盯著的通知決策（票 #434）：沿用共用 [NoticeRule]，不改變早報與客戶回信的行為。
 *
 * - 條件觸發（幾天沒動靜、對方回信、會議異動）：走 [NoticeRule.Kind.DAYTIME]，遵守安靜時段、錄音／開會延後，
 *   並算進每天 2 次上限。
 * - 使用者指定了明確時間（AT_TIME 且 timeOfDay 非空）：白天準時響、**不算進 2 次上限**；
 *   仍走 [NoticeRule] 遵守安靜時段（落在安靜時段就等隔天早上 07:30）、錄音／開會延後與只響一次。
 * - 只說日期沒說幾點（AT_TIME 且 timeOfDay 為空）：不另外響，回傳在 [Plan.morningItems] 併入早報通知。
 */
object WatchNotice {
    data class Plan(
        /** 立刻響的（含一般條件類與指定時間類）。 */
        val ring: List<RingItem>,
        /** 只說日期沒說幾點：併入早上那一則，不多響一次。 */
        val morningItems: List<WatchRule>,
        /** 下一次重試的時刻（錄音中、開會中、或安靜時段等早上 07:30）。 */
        val retryAtMs: Long?,
    )

    data class RingItem(
        val watch: WatchRule,
        val key: String,
        /** true＝使用者指定時間（不佔用白天 2 次上限，不寫進 DAYTIME 帳本）。 */
        val scheduled: Boolean,
    )

    fun keyOf(watch: WatchRule): String = "watch:${watch.watchId}:${watch.triggeredAtMs}"

    /** 指定時間用的去重鍵，避免佔用 DAYTIME 的 2 次額度或 MORNING 的 1 次額度。 */
    fun scheduledKeyOf(watch: WatchRule): String = "watch_sched:${watch.watchId}:${watch.triggeredAtMs}"

    fun isDateOnly(watch: WatchRule): Boolean =
        watch.kind == WatchKind.WATCH_KIND_AT_TIME && watch.timeOfDay.isBlank()

    fun isExplicitTime(watch: WatchRule): Boolean =
        watch.kind == WatchKind.WATCH_KIND_AT_TIME && watch.timeOfDay.isNotBlank()

    fun plan(
        watches: List<WatchRule>,
        told: List<NoticeRule.Told>,
        toldScheduledKeys: Set<String>,
        moment: NoticeRule.Moment,
    ): Plan {
        val runningTold = told.toMutableList()
        val ring = mutableListOf<RingItem>()
        val morningItems = mutableListOf<WatchRule>()
        var retryAtMs: Long? = null

        val triggered = watches
            .filter { it.state == WatchState.WATCH_STATE_TRIGGERED && it.triggeredAtMs > 0L }
            .sortedWith(compareBy<WatchRule> { it.triggeredAtMs }.thenBy { it.watchId })

        for (watch in triggered) {
            if (isDateOnly(watch)) {
                morningItems += watch
                continue
            }
            if (isExplicitTime(watch)) {
                val schedKey = scheduledKeyOf(watch)
                if (schedKey in toldScheduledKeys) continue
                val localTime = Instant.ofEpochMilli(moment.nowMs).atZone(moment.zone).toLocalTime()
                val today = Instant.ofEpochMilli(moment.nowMs).atZone(moment.zone).toLocalDate()
                // 落在安靜時段：等早上 07:30（不丟給 NextBrief，也不佔用白天 2 次上限）。
                if (localTime < NoticeRule.QUIET_UNTIL) {
                    val wake = today.atTime(NoticeRule.QUIET_UNTIL).atZone(moment.zone).toInstant().toEpochMilli()
                    retryAtMs = minNonNull(retryAtMs, wake)
                    continue
                }
                if (localTime >= NoticeRule.QUIET_FROM) {
                    val wake = today.plusDays(1).atTime(NoticeRule.QUIET_UNTIL).atZone(moment.zone).toInstant().toEpochMilli()
                    retryAtMs = minNonNull(retryAtMs, wake)
                    continue
                }
                // 白天內沿用 NoticeRule 處理錄音／開會延後，且只對同一筆去重（不算進 DAYTIME 2 次）。
                val verdict = NoticeRule.decide(
                    NoticeRule.Notice(schedKey, NoticeRule.Kind.DAYTIME, staleAtMs = null),
                    emptyList(),
                    moment,
                )
                when (verdict) {
                    NoticeRule.Verdict.Ring -> ring += RingItem(watch, schedKey, scheduled = true)
                    is NoticeRule.Verdict.Wait -> retryAtMs = minNonNull(retryAtMs, verdict.atMs)
                    NoticeRule.Verdict.NextBrief, NoticeRule.Verdict.Never -> Unit
                }
                continue
            }

            // 一般條件類（幾天沒動靜、對方回信、會議改時間或取消）：完全走共用 NoticeRule DAYTIME。
            val key = keyOf(watch)
            val staleAtMs = staleAtMs(watch.triggeredAtMs, moment.zone)
            val verdict = NoticeRule.decide(
                NoticeRule.Notice(key, NoticeRule.Kind.DAYTIME, staleAtMs),
                runningTold,
                moment,
            )
            when (verdict) {
                NoticeRule.Verdict.Ring -> {
                    ring += RingItem(watch, key, scheduled = false)
                    runningTold += NoticeRule.Told(key, NoticeRule.Kind.DAYTIME, moment.nowMs)
                }
                is NoticeRule.Verdict.Wait -> retryAtMs = minNonNull(retryAtMs, verdict.atMs)
                NoticeRule.Verdict.NextBrief, NoticeRule.Verdict.Never -> Unit
            }
        }
        return Plan(ring = ring, morningItems = morningItems, retryAtMs = retryAtMs)
    }

    private fun staleAtMs(triggeredAtMs: Long, zone: ZoneId): Long {
        val triggered = Instant.ofEpochMilli(triggeredAtMs).atZone(zone)
        val time = triggered.toLocalTime()
        if (time < NoticeRule.QUIET_UNTIL || time >= NoticeRule.QUIET_FROM) return triggeredAtMs
        return triggered.toLocalDate().atTime(NoticeRule.QUIET_FROM).atZone(zone).toInstant().toEpochMilli()
    }

    private fun minNonNull(current: Long?, candidate: Long): Long =
        if (current == null) candidate else minOf(current, candidate)
}
