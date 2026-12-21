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

    /** 待錄到點：能用精確鬧鐘就用，不能才退回 AllowWhileIdle（沿用 V0 做法）。 */
    fun scheduleArmedAt(epochMs: Long) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        if (runCatching { manager.canScheduleExactAlarms() }.getOrDefault(false)) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMs, armedPendingIntent())
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMs, armedPendingIntent())
    }
    fun cancelArmed() { context.getSystemService(AlarmManager::class.java)?.cancel(armedPendingIntent()) }
    private fun pendingIntent(): PendingIntent = PendingIntent.getBroadcast(context, REQUEST_CODE, Intent(context, DueReminderReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    private fun armedPendingIntent(): PendingIntent = PendingIntent.getBroadcast(context, REQUEST_CODE_ARMED, Intent(context, DueReminderReceiver::class.java).setAction(ACTION_ARMED_ALARM), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    companion object {
        private const val REQUEST_CODE = 7300; private const val REQUEST_CODE_ARMED = 7301
        const val ACTION_ARMED_ALARM = "com.toptomcruise.missy.v2.action.ARMED_ALARM"
    }
}
