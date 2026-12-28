package com.toptomcruise.missy.v2.data.platform

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.toptomcruise.missy.v2.MainActivity

/**
 * D0：草稿完成只發一則不含內容的通知（「會後草稿好了」），品牌、人名、金額都不進通知。
 * 權限被拒就不發，草稿仍在首頁卡（不影響主流程）。
 */
class DraftNotifier(private val context: Context) {
    private val notified = mutableSetOf<String>()

    @Synchronized
    fun notifyDraftReady(draftId: String, recordingId: String, workspaceId: String = "") {
        if (draftId.isBlank()) return
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // 同一場草稿只通知一次：重複的 FCM 門鈴、重跑的工作或重貼都不能再響一次；不同帳號分開算。
        if (!notified.add("$workspaceId:$draftId")) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "會後草稿", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "草稿完成時通知，不含會議內容"
                setShowBadge(true)
            },
        )
        val open = PendingIntent.getActivity(
            context,
            draftId.hashCode(),
            Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_DRAFT_ID, draftId)
                .putExtra(EXTRA_RECORDING_ID, recordingId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = android.app.Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("會後草稿好了")
            .setContentText("點這裡查看")
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    /** 換帳號或登出：上一個帳號的草稿通知收掉（通知不帶內容，收掉不影響任何資料）。 */
    fun cancel() {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    companion object {
        const val EXTRA_DRAFT_ID = "com.toptomcruise.missy.v2.extra.DRAFT_ID"
        const val EXTRA_RECORDING_ID = "com.toptomcruise.missy.v2.extra.RECORDING_ID"
        private const val CHANNEL_ID = "draft_ready"
        private const val NOTIFICATION_ID = 4102
    }
}
