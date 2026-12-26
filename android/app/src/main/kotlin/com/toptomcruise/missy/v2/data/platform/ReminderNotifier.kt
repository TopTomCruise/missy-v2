package com.toptomcruise.missy.v2.data.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.service.notification.StatusBarNotification
import com.toptomcruise.missy.v2.WaitingMail
import com.toptomcruise.missy.v2.WatchRule
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.domain.MailNotice
import com.toptomcruise.missy.v2.data.domain.MeetingPrepNotice
import com.toptomcruise.missy.v2.data.domain.MorningNotice
import com.toptomcruise.missy.v2.data.domain.WatchNotice
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.reminder.MailReplyNotifier
import com.toptomcruise.missy.v2.data.reminder.MeetingPrepNotifier
import com.toptomcruise.missy.v2.data.watch.WatchNotifier
import com.toptomcruise.missy.v2.designsystem.numberWithUnit

/**
 * 早上那一則（票 #432）：「今天先追」與今天到期的待辦併在一起。
 * 系統設定「隱藏敏感通知」時，鎖定畫面只顯示通用句；客戶名與待辦內容解鎖後才看得到。
 * 點通知回首頁；只有一件到期、沒有要追的時，直接開那一件。
 *
 * tag 固定是那一天：重貼只換內容、不再響一次。通知列上只留最新那一天的。
 */
class ReminderNotifier(private val context: Context) : DueReminderNotifier, MailReplyNotifier, WatchNotifier, MeetingPrepNotifier {
    override fun notify(notice: MorningNotice) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "早上提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "早上 7:30 一則：今天先追誰、今天到期的待辦"
                setShowBadge(true)
            },
        )
        val tag = tagOf(notice.day)
        posted(manager).filter { it.tag != tag }.forEach { manager.cancel(it.tag, it.id) }
        val single = notice.due.singleOrNull()?.takeIf { notice.chase == null && notice.watchItems.isEmpty() && notice.cancelledMeetings.isEmpty() }
        val intent = Intent()
            .setClassName(context, NOTIFICATION_ENTRY)
            .setData(Uri.Builder().scheme("missy").authority("morning").appendPath(notice.day).build())
        if (single != null) intent.putExtra(EXTRA_TODO_ID, single.todoId) else intent.putExtra(EXTRA_OPEN_HOME, true)
        val open = PendingIntent.getActivity(context, idOf(notice.day), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = textOf(notice)
        val publicText = publicTextOf(notice)
        val icon = android.R.drawable.ic_dialog_info
        // 鎖定畫面若設定隱藏敏感內容，Android 只會顯示這一版：不含客戶名與待辦內容。
        val publicVersion = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(publicText.title)
            .setContentText(publicText.line)
            .setStyle(Notification.BigTextStyle().bigText(publicText.line))
            .setContentIntent(open)
            .build()
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(text.title)
            .setContentText(text.line)
            .setStyle(Notification.BigTextStyle().bigText(text.full))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .addExtras(
                Bundle().apply {
                    // 只有一件到期、沒有要追的那一則，按完成時可以直接收掉。
                    putString(EXTRA_ONLY, single?.let { "${it.todoId}@${it.dueDate}" }.orEmpty())
                },
            )
            // 同一個 tag 重貼（例如崩潰後重跑、做完一件換內容）不該再震動／響鈴一次。
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        manager.notify(tag, idOf(notice.day), notification)
    }

    override fun showing(day: String): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return posted(manager).any { it.tag == tagOf(day) }
    }

    override fun dismiss(day: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(tagOf(day), idOf(day))
    }

    /** 客戶回信且在等你回覆才貼（票 #433）：點開那個商機，鎖定畫面隱藏品牌名與重點。 */
    override fun notifyMailReply(mail: WaitingMail) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MAIL_REPLY, "客戶回信", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "客戶回信而且在等你回覆時通知"
                setShowBadge(true)
            },
        )
        val tag = MailNotice.keyOf(mail.mailId)
        val id = tag.hashCode()
        val intent = Intent()
            .setClassName(context, NOTIFICATION_ENTRY)
            .setData(Uri.Builder().scheme("missy").authority("mail").appendPath(mail.mailId).build())
            .putExtra(EXTRA_BRAND_ID, mail.brandId)
            .putExtra(EXTRA_DEAL_ID, mail.dealId)
        val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = MailNotice.titleOf(mail)
        val body = MailNotice.bodyOf(mail)
        val icon = android.R.drawable.ic_dialog_email
        val publicVersion = Notification.Builder(context, CHANNEL_MAIL_REPLY)
            .setSmallIcon(icon)
            .setContentTitle("客戶回信了")
            .setContentText("打開查看內容")
            .setContentIntent(open)
            .build()
        val notification = Notification.Builder(context, CHANNEL_MAIL_REPLY)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        manager.notify(tag, id, notification)
    }

    /** 幫我盯著條件成立才貼（票 #434）：點開商機或首頁，鎖定畫面隱藏品牌名與內容。 */
    override fun notifyWatch(watch: WatchRule) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_WATCH, "幫我盯著", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "你請 Missy 盯的事成立時提醒一次"
                setShowBadge(true)
            },
        )
        val tag = WatchNotice.keyOf(watch)
        val id = tag.hashCode()
        val intent = Intent()
            .setClassName(context, NOTIFICATION_ENTRY)
            .setData(Uri.Builder().scheme("missy").authority("watch").appendPath(watch.watchId).build())
            .apply {
                if (watch.brandId.isNotBlank() && watch.dealId.isNotBlank()) {
                    putExtra(EXTRA_BRAND_ID, watch.brandId)
                    putExtra(EXTRA_DEAL_ID, watch.dealId)
                } else {
                    putExtra(EXTRA_OPEN_HOME, true)
                }
            }
        val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = watch.triggerTitle.ifBlank { watch.brandName.ifBlank { "Missy 提醒" } }
        val body = watch.triggerBody.ifBlank { watch.reminderText.ifBlank { "打開查看" } }
        val icon = android.R.drawable.ic_dialog_info
        val publicVersion = Notification.Builder(context, CHANNEL_WATCH)
            .setSmallIcon(icon)
            .setContentTitle("Missy 提醒")
            .setContentText("打開查看你請 Missy 盯的事")
            .setContentIntent(open)
            .build()
        val notification = Notification.Builder(context, CHANNEL_WATCH)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        manager.notify(tag, id, notification)
    }

    /** 會前準備提醒（票 #435）：只在有答應過還沒做的事時才貼，鎖定畫面隱藏品牌名與內容。 */
    override fun notifyMeetingPrep(candidate: MeetingPrepNotice.Candidate) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_MEETING_PREP, "會前提醒", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "已確認商機的會議還有答應的事沒做時提醒"
                setShowBadge(true)
            },
        )
        val tag = MeetingPrepNotice.keyOf(candidate.occurrenceKey)
        val id = tag.hashCode()
        val intent = Intent()
            .setClassName(context, NOTIFICATION_ENTRY)
            .setData(Uri.Builder().scheme("missy").authority("meeting-prep").appendPath(candidate.occurrenceKey).build())
            .putExtra(EXTRA_MEETING_PREP_KEY, candidate.occurrenceKey)
        val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = MeetingPrepNotice.titleOf(candidate)
        val body = MeetingPrepNotice.bodyOf(candidate)
        val icon = android.R.drawable.ic_dialog_info
        val publicVersion = Notification.Builder(context, CHANNEL_MEETING_PREP)
            .setSmallIcon(icon)
            .setContentTitle("會前提醒")
            .setContentText("打開查看會前準備")
            .setContentIntent(open)
            .build()
        val notification = Notification.Builder(context, CHANNEL_MEETING_PREP)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        manager.notify(tag, id, notification)
    }

    /** 按下完成的當下就收掉只講這一件的那一則；還講到別的事的，等下一次重算換內容。 */
    fun cancel(todoId: String, dueDate: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        posted(manager)
            .filter { it.notification.extras.getString(EXTRA_ONLY) == "$todoId@$dueDate" }
            .forEach { manager.cancel(it.tag, it.id) }
    }

    /** 換帳號或登出：通知列上這一支手機的通知一次收掉。 */
    fun cancelAll() {
        context.getSystemService(NotificationManager::class.java)?.cancelAll()
    }

    private fun posted(manager: NotificationManager): List<StatusBarNotification> =
        manager.activeNotifications.filter { it.tag?.startsWith(TAG_PREFIX) == true }

    private class Text(val title: String, val line: String, val full: String = line)

    private fun textOf(notice: MorningNotice): Text {
        val watchLines = notice.watchItems.map { item ->
            val who = item.brandName.ifBlank { item.triggerTitle.ifBlank { "提醒" } }
            val detail = item.triggerBody.ifBlank { item.reminderText.ifBlank { item.triggerTitle } }
            if (detail.isBlank()) who else "$who：$detail"
        }
        val extraLines = watchLines + notice.cancelledMeetings
        val extraSuffix = if (extraLines.isEmpty()) "" else "\n" + extraLines.joinToString("\n")
        val chase = notice.chase
        if (chase != null) {
            val line = "${chase.brandName}：${chase.reason}"
            // 第一家那張卡本來就是今天到期的待辦時，上面已經講了。
            val others = notice.due.filter { it.todoId != chase.todoId }
            val more = if (others.isEmpty()) "" else "\n今天到期 ${numberWithUnit(others.size, "件")}${named(others.map { it.title }, "：")}"
            return Text("今天先追 ${numberWithUnit(chase.count, "家")}", line, "$line\n${chase.nextStep}$more$extraSuffix")
        }
        if (notice.due.isEmpty() && extraLines.isNotEmpty()) {
            val title = if (watchLines.isEmpty()) "會議行程有異動" else "今天提醒"
            return Text(title, extraLines.first(), extraLines.joinToString("\n"))
        }
        notice.due.singleOrNull()?.let { return Text("今天到期", it.title, it.title + extraSuffix) }
        val titles = named(notice.due.map { it.title }, "").ifEmpty { "有 ${numberWithUnit(notice.due.size, "件")}待辦今天到期" }
        return Text("今天到期 ${numberWithUnit(notice.due.size, "件")}", titles, titles + extraSuffix)
    }

    /** 有短主題的列出來；模型沒給的不重複列通用句。 */
    private fun named(titles: List<String>, prefix: String): String {
        val own = titles.filter { it != DueReminder.FALLBACK_TITLE }
        return if (own.isEmpty()) "" else prefix + own.joinToString("、")
    }

    private fun publicTextOf(notice: MorningNotice): Text = when {
        notice.chase != null -> Text("今天先追", "打開看今天要追誰")
        notice.due.isEmpty() && notice.watchItems.isNotEmpty() -> Text("今天提醒", "打開查看今天要提醒的事")
        notice.due.isEmpty() && notice.cancelledMeetings.isNotEmpty() -> Text("會議行程有異動", "打開查看最新安排")
        notice.due.size == 1 -> Text("今天到期", DueReminder.FALLBACK_TITLE)
        else -> Text("今天到期", "有幾件待辦今天到期")
    }

    companion object {
        const val EXTRA_TODO_ID = "com.toptomcruise.missy.v2.extra.TODO_ID"
        const val EXTRA_OPEN_HOME = "com.toptomcruise.missy.v2.extra.OPEN_HOME"
        const val EXTRA_BRAND_ID = "com.toptomcruise.missy.v2.extra.BRAND_ID"
        const val EXTRA_DEAL_ID = "com.toptomcruise.missy.v2.extra.DEAL_ID"
        const val EXTRA_MEETING_PREP_KEY = "com.toptomcruise.missy.v2.extra.MEETING_PREP_KEY"
        private const val EXTRA_ONLY = "com.toptomcruise.missy.v2.extra.ONLY_TODO"

        /** 非公開入口：manifest 的 exported=false activity-alias，公開的 MainActivity 不認這些 extra。 */
        const val NOTIFICATION_ENTRY = "com.toptomcruise.missy.v2.NotificationEntry"
        private const val CHANNEL_ID = "due_reminder"
        private const val CHANNEL_MAIL_REPLY = "mail_reply"
        private const val CHANNEL_WATCH = "watch_for_me"
        private const val CHANNEL_MEETING_PREP = "meeting_prep"
        private const val TAG_PREFIX = "morning:"

        fun tagOf(day: String): String = "$TAG_PREFIX$day"
        private fun idOf(day: String): Int = tagOf(day).hashCode()
    }
}
