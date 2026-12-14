package com.toptomcruise.missy.v2.data.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.toptomcruise.missy.v2.MissyApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 鬧鐘響了：重算一次（用 Vault 當下資料核對），該響的響、該收的收，再排下一個。 */
class DueReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runReminders(context)
    }
}

/**
 * 開機、改時間、改時區、App 更新都會把原本的鬧鐘清掉或讓它失去意義，這裡一律重算。
 * （App 啟動與 Vault 待辦變動由 Application／AppContainer 觸發。）
 */
class DueReminderRescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            -> runReminders(context)
            else -> Unit
        }
    }
}

private fun BroadcastReceiver.runReminders(context: Context) {
    val pending = goAsync()
    val app = context.applicationContext as MissyApp
    CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        try {
            // 只有目前登入那一組有提醒要算；沒登入就沒事可做，換了帳號也不會動到別人的。
            app.container.account?.rescheduleNow()
        } finally {
            pending.finish()
        }
    }
}
