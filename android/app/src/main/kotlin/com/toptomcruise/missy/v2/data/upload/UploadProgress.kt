package com.toptomcruise.missy.v2.data.upload

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.work.ForegroundInfo

/**
 * 票 #486：上傳進度通知（加急工作的前景通知）。只寫段數，不放會議名稱、品牌或逐字稿。
 * 使用者不需要改電池設定；Android 依 WorkManager 的加急／前景規則讓上傳在背景跑完。
 */
object UploadProgress {
    const val CHANNEL_ID = "upload_progress"
    const val NOTIFICATION_ID = 4110
    const val KEY_DONE = "done"
    const val KEY_TOTAL = "total"

    fun foregroundInfo(context: Context, done: Int, total: Int): ForegroundInfo {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "錄音上傳", NotificationManager.IMPORTANCE_LOW).apply {
                description = "分段上傳進度，不含錄音內容"
                setShowBadge(false)
            },
        )
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("正在上傳錄音")
            .setContentText(if (total > 0) "第 $done／$total 段" else "準備上傳")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (total > 0) builder.setProgress(total, done.coerceIn(0, total), false)
        else builder.setProgress(0, 0, true)
        return ForegroundInfo(NOTIFICATION_ID, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }
}
