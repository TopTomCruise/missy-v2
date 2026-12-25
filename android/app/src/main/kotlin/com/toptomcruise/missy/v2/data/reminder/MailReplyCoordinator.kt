package com.toptomcruise.missy.v2.data.reminder

import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.MailNotice
import com.toptomcruise.missy.v2.data.domain.NoticeRule
import com.toptomcruise.missy.v2.data.time.Clock
import java.time.ZoneId

/** 貼客戶回信通知：同一個 mail_id 用固定 tag，重貼不重響。 */
fun interface MailReplyNotifier {
    fun notifyMailReply(mail: WaitingMail)
}

/**
 * 票 #433：客戶回信而且在等你回覆才響。共用 [ToldNotices] 與 [NoticeRule]。
 * 先發通知再記帳：中途當掉重跑時，同一個 tag 不會第二次響。
 */
class MailReplyCoordinator(
    vault: Vault,
    private val notifier: MailReplyNotifier,
    private val clock: Clock,
    private val zone: () -> ZoneId,
    private val notificationsAllowed: () -> Boolean,
    private val busy: (nowMs: Long) -> Busy = { Busy() },
) {
    private val toldNotices = ToldNotices(vault)

    data class Outcome(
        val fired: Int,
        val retryAtMs: Long?,
    )

    @Synchronized
    fun process(mails: List<WaitingMail>): Outcome {
        if (mails.isEmpty() || !notificationsAllowed()) return Outcome(fired = 0, retryAtMs = null)
        val now = clock.nowMs()
        val state = busy(now)
        val plan = MailNotice.plan(
            mails = mails,
            told = toldNotices.all(),
            moment = NoticeRule.Moment(now, zone(), state.recording, state.meetingEndsAtMs),
        )
        for (mail in plan.ring) {
            notifier.notifyMailReply(mail)
            toldNotices.mark(MailNotice.keyOf(mail.mailId), NoticeRule.Kind.DAYTIME, now)
        }
        return Outcome(fired = plan.ring.size, retryAtMs = plan.retryAtMs)
    }

    fun nextCheckAtMs(): Long = MailNotice.nextCheckAtMs(clock.nowMs())

    fun retryAfterFailureAtMs(): Long {
        val now = clock.nowMs()
        return minOf(MailNotice.nextCheckAtMs(now), now + FETCH_RETRY_MS)
    }

    companion object {
        const val FETCH_RETRY_MS = 15 * 60_000L
    }
}
