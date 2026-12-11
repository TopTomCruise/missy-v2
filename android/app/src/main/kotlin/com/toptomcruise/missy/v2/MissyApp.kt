package com.toptomcruise.missy.v2

import android.app.Application
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.upload.CleanupScheduler

class MissyApp : Application() {
    val container: AppContainer by lazy { AppContainer(this) }

    override fun onCreate() {
        super.onCreate()
        // 每日清理排一次；WorkManager 會保存排程，重開 App 不會疊出第二個。
        CleanupScheduler.enqueue(this)
    }
}
