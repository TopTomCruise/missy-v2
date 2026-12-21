package com.toptomcruise.missy.v2.data.platform
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.toptomcruise.missy.v2.MainActivity
import com.toptomcruise.missy.v2.MissyApp
import com.toptomcruise.missy.v2.data.armed.ArmedUnrecordedReason
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
/** 待錄常駐通知與「未自動錄音／這次沒有錄音」通知；只留在這支手機。 */
class ArmedNotifier(private val context: Context) : com.toptomcruise.missy.v2.data.armed.ArmedNotifier {
    override fun skipped(occurrenceKey: String, title: String, startClock: String) =
        post("armed_skip:$occurrenceKey", ID_SKIPPED, "未自動錄音", "${title.ifBlank { "行程" }}\u00A0·\u00A0另一場錄音進行中", false)
    override fun unrecorded(occurrenceKey: String, title: String, startClock: String, reason: ArmedUnrecordedReason) {
        val name = title.ifBlank { "行程" }
        val body = when (reason) {
            ArmedUnrecordedReason.READ_FAILED -> "$name $startClock 開始了，但行事曆沒有重新讀到；不用舊資料開錄。"
            ArmedUnrecordedReason.LATE -> "$name $startClock 開始了，已經超過開始 ${numberWithUnit(2, "分鐘")}，沒有開錄。"
            ArmedUnrecordedReason.RESTRICTED -> "$name $startClock 開始了，但手機目前不允許背景開麥克風，沒有繞過權限；待錄已關閉。"
        }
        post("armed_unrecorded:$occurrenceKey", ID_UNRECORDED, "這次沒有錄音", body, true)
    }
    private fun post(tag: String, id: Int, title: String, text: String, openArmed: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        ensureChannel(manager)
        val intent = if (openArmed) Intent().setClassName(context, ReminderNotifier.NOTIFICATION_ENTRY).putExtra(EXTRA_OPEN_ARMED, true)
        else Intent(context, MainActivity::class.java)
        val open = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(context, CHANNEL_ALERT).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(title)
            .setContentText(text).setStyle(Notification.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build()
        manager.notify(tag, id, n)
    }
    companion object {
        const val CHANNEL_STANDBY = "armed_standby"; const val CHANNEL_ALERT = "armed_alert"
        const val ID_SKIPPED = 4201; const val ID_UNRECORDED = 4202; const val ACTION_DISARM = "com.toptomcruise.missy.v2.action.ARMED_DISARM"
        const val EXTRA_OPEN_ARMED = "com.toptomcruise.missy.v2.extra.OPEN_ARMED"
        fun ensureChannel(manager: NotificationManager) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL_STANDBY, "待錄", NotificationManager.IMPORTANCE_LOW).apply { description = "待錄中"; setShowBadge(false) })
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ALERT, "待錄通知", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "未自動錄音與這次沒有錄音"; setShowBadge(true) })
        }
        fun standbyNotification(context: Context): Notification {
            context.getSystemService(NotificationManager::class.java)?.let(::ensureChannel)
            val open = PendingIntent.getActivity(context, 4100, Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val disarm = PendingIntent.getBroadcast(context, 4101, Intent(context, ArmedDisarmReceiver::class.java).setAction(ACTION_DISARM), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            return Notification.Builder(context, CHANNEL_STANDBY).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("待錄中")
                .setContentText("今天勾選的行程開始時會自動錄音").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null, "停用待錄", disarm).build()).build()
        }
    }
}
class ArmedDisarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync(); val app = context.applicationContext as MissyApp
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try { app.container.account?.repository?.disableArmed() } finally { pending.finish() }
        }
    }
}
