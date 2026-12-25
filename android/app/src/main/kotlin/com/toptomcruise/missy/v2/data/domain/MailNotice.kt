package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.WaitingMail
import java.time.Instant
import java.time.ZoneId

/**
 * 客戶回信通知的純規則（票 #433）：共用 [NoticeRule]，不碰 Android 或資料庫。
 * - 白天（07:30–21:00）收到的來信，過期線是當天 21:00；
 * - 安靜時段（< 07:30 或 >= 21:00）收到的來信，白天不再補響，留給隔天早報。
 */
object MailNotice {
    data class Plan(
        val ring: List<WaitingMail>,
        val retryAtMs: Long?,
    )

    fun keyOf(mailId: String): String = "mail:$mailId"

    fun titleOf(mail: WaitingMail): String {
        val brand = mail.brandDisplayName.trim()
        return if (brand.isNotEmpty()) "${brand}回信了，在等你" else "客戶回信了，在等你"
    }

    fun bodyOf(mail: WaitingMail): String = mail.excerpt.trim().ifEmpty { "打開查看來信重點" }

    fun staleAtMs(receivedAtMs: Long, zone: ZoneId): Long {
        val received = Instant.ofEpochMilli(receivedAtMs).atZone(zone)
        val time = received.toLocalTime()
        if (time < NoticeRule.QUIET_UNTIL || time >= NoticeRule.QUIET_FROM) return receivedAtMs
        return received.toLocalDate().atTime(NoticeRule.QUIET_FROM).atZone(zone).toInstant().toEpochMilli()
    }

    fun plan(
        mails: List<WaitingMail>,
        told: List<NoticeRule.Told>,
        moment: NoticeRule.Moment,
    ): Plan {
        val runningTold = told.toMutableList()
        val ring = mutableListOf<WaitingMail>()
        var retryAtMs: Long? = null
        val ordered = mails
            .filter { it.mailId.isNotBlank() && it.brandId.isNotBlank() && it.dealId.isNotBlank() }
            .sortedWith(compareBy<WaitingMail> { it.receivedAtMs }.thenBy { it.mailId })

        for (mail in ordered) {
            val key = keyOf(mail.mailId)
            val stale = staleAtMs(mail.receivedAtMs, moment.zone)
            val verdict = NoticeRule.decide(
                NoticeRule.Notice(key, NoticeRule.Kind.DAYTIME, stale),
                runningTold,
                moment,
            )
            when (verdict) {
                NoticeRule.Verdict.Ring -> {
                    ring += mail
                    runningTold += NoticeRule.Told(key, NoticeRule.Kind.DAYTIME, moment.nowMs)
                }
                is NoticeRule.Verdict.Wait -> {
                    retryAtMs = if (retryAtMs == null) verdict.atMs else minOf(retryAtMs, verdict.atMs)
                }
                NoticeRule.Verdict.NextBrief, NoticeRule.Verdict.Never -> Unit
            }
        }
        return Plan(ring = ring, retryAtMs = retryAtMs)
    }
}
