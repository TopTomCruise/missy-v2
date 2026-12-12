package com.toptomcruise.missy.v2

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Debug 專用的本機登入入口：模擬器沒有 Google Play 服務，靠 adb 指定 ws_dev_ workspace
 * 呼叫既有的 AuthRepository.signInDev，成功後清掉 task 回首頁。
 *
 * adb shell am start -n com.toptomcruise.missy.v2/.DebugLoginActivity --es workspace ws_dev_qinghe
 *
 * 這個檔案只在 src/debug，release manifest 與 release code 都不會有它。
 */
class DebugLoginActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = TextView(this).apply {
            textSize = 16f
            gravity = Gravity.CENTER
        }
        setContentView(status)
        val workspace = intent.getStringExtra(EXTRA_WORKSPACE) ?: DEFAULT_WORKSPACE
        if (!workspace.startsWith(DEV_PREFIX)) {
            status.text = "workspace 必須以 $DEV_PREFIX 開頭"
            return
        }
        status.text = "正在用本機 workspace 登入…"
        scope.launch {
            try {
                AuthRepositoryHolder.container(this@DebugLoginActivity).auth.signInDev(workspace)
                startActivity(
                    Intent(this@DebugLoginActivity, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    },
                )
                finish()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                status.text = "本機登入失敗，確認 local 雲端與 adb reverse"
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val EXTRA_WORKSPACE = "workspace"
        const val DEFAULT_WORKSPACE = "ws_dev_qinghe"
        const val DEV_PREFIX = "ws_dev_"
    }
}

/** 只在 debug source set 出現的取得 container 小工具；避免把 Activity 存進任何長命物件。 */
private object AuthRepositoryHolder {
    fun container(activity: Activity) = (activity.application as MissyApp).container
}
