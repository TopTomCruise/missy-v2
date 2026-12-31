package com.toptomcruise.missy.v2

import android.app.Application
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.chat.ChatFiles
import com.toptomcruise.missy.v2.data.push.FirebasePushClient
import com.toptomcruise.missy.v2.data.upload.CleanupScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** MainActivity 向 Application 拿 [AppContainer] 的入口；測試的 Application 給假雲端那一個。 */
interface ContainerOwner {
    val container: AppContainer
}

class MissyApp : Application(), ContainerOwner {
    override val container: AppContainer by lazy { AppContainer(this) }
    private val startup = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // 每日清理排一次；WorkManager 會保存排程，重開 App 不會疊出第二個。
        CleanupScheduler.enqueue(this)
        val startedAtMs = System.currentTimeMillis()
        // App 每次啟動都重算提醒：程序被殺、鬧鐘被系統清掉，都以 Vault 現況補回。
        startup.launch {
            // 票 #527：上次留下、已滿一天的對話檔案，開起來就清。
            ChatFiles.sweep(filesDir, container.clock.nowMs())
            ChatFiles.sweepHalf(filesDir, cacheDir, startedAtMs)
            ChatFiles.sweepTemp(cacheDir, container.clock.nowMs())
            // 上次回執成功但補拉失敗的草稿，先自己補一次；沒登入就沒有那一組。
            runCatching { container.account?.draftEditor?.refreshPendingDrafts() }
            container.requestReminderReschedule()
            // 票 #487：已設定 Firebase 才取 FCM 權杖並登記到目前帳號；未設定就完全跳過。
            if (FirebasePushClient.initialize(this@MissyApp)) {
                runCatching { FirebasePushClient.currentToken(this@MissyApp) }.getOrNull()?.let(container::onPushToken)
            }
        }
    }
}
