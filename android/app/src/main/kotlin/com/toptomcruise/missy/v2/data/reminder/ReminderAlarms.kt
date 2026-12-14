package com.toptomcruise.missy.v2.data.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

/**
 * 只留一個鬧鐘。用 setAndAllowWhileIdle：不申請 SCHEDULE_EXACT_ALARM，系統可能晚幾分鐘才叫，
 * 這是刻意的取捨（寧可慢一點，也不要多一個權限）。
 */
class ReminderAlarms(private val context: Context) : DueReminderAlarms {
    override fun scheduleAt(epochMs: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMs, pendingIntent())
    }

    override fun cancel() {
        context.getSystemService(AlarmManager::class.java)?.cancel(pendingIntent())
    }

    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, DueReminderReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private const val REQUEST_CODE = 7300
    }
}
