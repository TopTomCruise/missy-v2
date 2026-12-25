package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.WatchKind
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.WatchState
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * 幫我盯著的通知決策（票 #434）：沿用共用 [NoticeRule]，不改變早報與客戶回信的行為。
 *
 * - 條件觸發（幾天沒動靜、對方回信、會議異動）：走 [NoticeRule.Kind.DAYTIME]，遵守安靜時段、錄音／開會延後，
 *   並算進每天 2 次上限。落在安靜時段就等早上 07:30；當天已響滿 2 次則併入隔天早報 [Plan.morningItems]，不悄悄丟掉。
 * - 使用者指定了明確時間（AT_TIME 且 timeOfDay 非空）：白天準時響、**不算進 2 次上限**；
 *   還沒到點也會把目標時刻寫進 [Plan.retryAtMs] 排鬧鐘；落在安靜時段就等隔天早上 07:30。
 * - 只說日期沒說幾點（AT_TIME 且 timeOfDay 為空）：不另外響，回傳在 [Plan.morningItems] 併入早報通知；
 *   還沒到那天早上 07:30 也會把時刻寫進 [Plan.retryAtMs]。
 * - 同一封信若已經用「客戶回信」通知過（[WatchRule.triggerMailId]），不再響第二次。
 */
object WatchNotice {
    data class Plan(
        /** 立刻響的（含一般條件類與指定時間類）。 */
        val ring: List<RingItem>,
        /** 只說日期沒說幾點、或當天已響滿 2 次改放早報的項目：併入早上那一則，不多響一次。 */
        val morningItems: List<WatchRule>,
        /** 下一次重試或到點的時刻（錄音中、開會中、安靜時段等 07:30、或指定時間還沒到點）。 */
        val retryAtMs: Long?,
    )

    data class RingItem(
        val watch: WatchRule,
        val key: String,
        /** true＝使用者指定時間（不佔用白天 2 次上限，不寫進 DAYTIME 帳本）。 */
        val scheduled: Boolean,
    )

    fun keyOf(watch: WatchRule): String = "watch:${watch.watchId}:${watch.triggeredAtMs}"

    /** 指定時間或早報併入用的去重鍵，避免佔用 DAYTIME 的 2 次額度或 MORNING 的 1 次額度。 */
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
        val toldKeys = told.map { it.key }.toSet()
        val ring = mutableListOf<RingItem>()
        val morningItems = mutableListOf<WatchRule>()
        var retryAtMs: Long? = null

        // 還沒到點的 AT_TIME（指定時間或只說日期）：排鬧鐘讓手機放口袋也會醒來。
        for (watch in watches) {
            if (watch.state != WatchState.WATCH_STATE_ACTIVE || watch.kind != WatchKind.WATCH_KIND_AT_TIME) continue
            val targetMs = targetEpochMs(watch, moment.zone) ?: continue
            if (targetMs > moment.nowMs) retryAtMs = minNonNull(retryAtMs, targetMs)
        }

        val triggered = watches
            .filter { it.state == WatchState.WATCH_STATE_TRIGGERED && it.triggeredAtMs > 0L }
            .sortedWith(compareBy<WatchRule> { it.triggeredAtMs }.thenBy { it.watchId })

        for (watch in triggered) {
            // 同一封信已經用「客戶回信」通知過，不再響第二次，但仍算條件成立並結束。
            if (watch.kind == WatchKind.WATCH_KIND_MAIL_REPLY &&
                watch.triggerMailId.isNotBlank() &&
                MailNotice.keyOf(watch.triggerMailId) in toldKeys
            ) {
                continue
            }
            if (isDateOnly(watch)) {
                if (scheduledKeyOf(watch) !in toldScheduledKeys) {
                    morningItems += watch
                }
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
            // 不傳 staleAtMs，讓清晨 06:30 或晚上安靜時段成立的提醒等到早上 07:30 才響，不會被當過時丟掉。
            val key = keyOf(watch)
            val verdict = NoticeRule.decide(
                NoticeRule.Notice(key, NoticeRule.Kind.DAYTIME, staleAtMs = null),
                runningTold,
                moment,
            )
            when (verdict) {
                NoticeRule.Verdict.Ring -> {
                    ring += RingItem(watch, key, scheduled = false)
                    runningTold += NoticeRule.Told(key, NoticeRule.Kind.DAYTIME, moment.nowMs)
                }
                is NoticeRule.Verdict.Wait -> retryAtMs = minNonNull(retryAtMs, verdict.atMs)
                NoticeRule.Verdict.NextBrief -> {
                    if (scheduledKeyOf(watch) !in toldScheduledKeys) morningItems += watch
                }
                NoticeRule.Verdict.Never -> Unit
            }
        }
        return Plan(ring = ring, morningItems = morningItems, retryAtMs = retryAtMs)
    }

    private fun targetEpochMs(watch: WatchRule, zone: ZoneId): Long? {
        if (watch.targetDate.isBlank()) return null
        val date = runCatching { LocalDate.parse(watch.targetDate) }.getOrNull() ?: return null
        val time = if (watch.timeOfDay.isBlank()) {
            NoticeRule.QUIET_UNTIL
        } else {
            val parts = watch.timeOfDay.split(":")
            if (parts.size != 2) return null
            val h = parts[0].toIntOrNull() ?: return null
            val m = parts[1].toIntOrNull() ?: return null
            runCatching { LocalTime.of(h, m) }.getOrNull() ?: return null
        }
        return date.atTime(time).atZone(zone).toInstant().toEpochMilli()
    }

    private fun minNonNull(current: Long?, candidate: Long): Long =
        if (current == null) candidate else minOf(current, candidate)
}
