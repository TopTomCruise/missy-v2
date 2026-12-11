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
    fun notifyDraftReady() {
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "會後草稿", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "草稿完成時通知，不含會議內容"
                setShowBadge(true)
            },
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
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

    private companion object {
        const val CHANNEL_ID = "draft_ready"
        const val NOTIFICATION_ID = 4102
    }
}
