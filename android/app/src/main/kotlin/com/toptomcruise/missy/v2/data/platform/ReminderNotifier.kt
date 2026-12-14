package com.toptomcruise.missy.v2.data.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier

/**
 * 期限提醒：一則通知對一件待辦。短主題是模型寫的 reminder_title，程式只 trim，不保證內容；
 * 系統設定「隱藏敏感通知」時，鎖定畫面只顯示通用句，解鎖後才顯示短主題。點通知帶 todo_id 開 App。
 *
 * tag 固定為 todo_id＋日期：同一個（待辦, 期限日）重跑只會換掉原本那一則，不會多一則。
 */
class ReminderNotifier(private val context: Context) : DueReminderNotifier {
    override fun notify(item: DueReminderItem) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "今天到期", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "待辦期限當天早上提醒一次"
                setShowBadge(true)
            },
        )
        val open = PendingIntent.getActivity(
            context,
            notificationId(item),
            Intent()
                .setClassName(context, NOTIFICATION_ENTRY)
                // 完整（待辦, 期限日）當 data：同一天兩張卡的 32 位元 hash 碰撞時才不會互相覆寫。
                .setData(Uri.Builder().scheme("missy").authority("due").appendPath(item.todoId).appendPath(item.dueDate).build())
                .putExtra(EXTRA_TODO_ID, item.todoId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val icon = android.R.drawable.ic_dialog_info
        // 鎖定畫面若設定隱藏敏感內容，Android 只會顯示這一版：不含模型寫的短主題。
        val publicVersion = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("今天到期")
            .setContentText(com.toptomcruise.missy.v2.data.domain.DueReminder.FALLBACK_TITLE)
            .setStyle(Notification.BigTextStyle().bigText(com.toptomcruise.missy.v2.data.domain.DueReminder.FALLBACK_TITLE))
            .setContentIntent(open)
            .build()
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle("今天到期")
            .setContentText(item.title)
            .setStyle(Notification.BigTextStyle().bigText(item.title))
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            // 同一個 tag 重貼（例如崩潰後重跑）不該再震動／響鈴一次。
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()
        manager.notify(tagOf(item), notificationId(item), notification)
    }

    override fun cancel(todoId: String, dueDate: String) {
        context.getSystemService(NotificationManager::class.java)?.cancel(tagOf(todoId, dueDate), notificationId(todoId, dueDate))
    }

    /** 換帳號或登出：通知列上這一支手機的到期提醒一次收掉；tag 由 todo_id 組成，不逐一追。 */
    fun cancelAll() {
        context.getSystemService(NotificationManager::class.java)?.cancelAll()
    }

    companion object {
        const val EXTRA_TODO_ID = "com.toptomcruise.missy.v2.extra.TODO_ID"

        /** 非公開入口：manifest 的 exported=false activity-alias，公開的 MainActivity 不認這個 extra。 */
        const val NOTIFICATION_ENTRY = "com.toptomcruise.missy.v2.NotificationEntry"
        private const val CHANNEL_ID = "due_reminder"

        fun tagOf(item: DueReminderItem): String = tagOf(item.todoId, item.dueDate)
        fun tagOf(todoId: String, dueDate: String): String = "due:$todoId:$dueDate"
        fun notificationId(item: DueReminderItem): Int = notificationId(item.todoId, item.dueDate)
        fun notificationId(todoId: String, dueDate: String): Int = tagOf(todoId, dueDate).hashCode()
    }
}
