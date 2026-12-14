package com.toptomcruise.missy.v2

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.platform.DraftNotifier
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.ui.DraftTab
import com.toptomcruise.missy.v2.ui.T1App
import com.toptomcruise.missy.v2.ui.T1Presenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** T1 的唯一入口；畫面只透過 T1Presenter 讀寫 MissyRepository。 */
class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var container: AppContainer
    private lateinit var presenter: T1Presenter
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) presenter.startRecording() else presenter.notice("沒有麥克風權限，無法錄音")
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        presenter.finishNotificationPermission()
        // 剛剛給了通知權限：重算一次；之前時間已過的提醒不會補響（已標 SKIPPED）。
        container.requestReminderReschedule()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        container = (application as MissyApp).container
        presenter = T1Presenter(container.repository, container.auth, applicationContext, scope)
        presenter.requestMicrophone = { microphone.launch(Manifest.permission.RECORD_AUDIO) }
        presenter.requestGoogleSignIn = {
            scope.launch {
                val failure = container.auth.signInWithGoogle(this@MainActivity)
                presenter.finishGoogleSignIn(failure)
            }
        }
        // 第一次要錄音時才問通知權限；拒絕也照常錄，草稿卡仍在首頁。
        presenter.requestNotifications = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                presenter.finishNotificationPermission()
            }
        }
        setContent {
            MissyTheme {
                T1App(
                    presenter = presenter,
                    onOpenSettings = {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null),
                            ),
                        )
                    },
                )
            }
        }
        openDraftFromNotification(intent)
        openTodoFromNotification(intent)
        // App 啟動：排程以 Vault 現況為準（背景執行，不擋畫面）。
        container.requestReminderReschedule()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 通知只帶 draftId；點進來就開那一份，不退回「最新草稿」。
        openDraftFromNotification(intent)
        openTodoFromNotification(intent)
    }

    private fun openDraftFromNotification(intent: Intent?) {
        val draftId = intent?.getStringExtra(DraftNotifier.EXTRA_DRAFT_ID) ?: return
        intent.removeExtra(DraftNotifier.EXTRA_DRAFT_ID)
        presenter.openDraftById(draftId, DraftTab.Summary)
    }

    /** 期限提醒帶 todo_id：只認非公開的 activity-alias 入口；公開的 MainActivity 直接忽略這個 extra。 */
    private fun openTodoFromNotification(intent: Intent?) {
        val todoId = notificationTodoId(intent) ?: return
        intent?.removeExtra(ReminderNotifier.EXTRA_TODO_ID)
        scope.launch {
            val draftId = withContext(Dispatchers.IO) { container.vault.todoDraftId(todoId) } ?: return@launch
            presenter.openDraftById(draftId, DraftTab.Todo)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

/** 只有從 exported=false 的通知入口進來才讀 todo_id；外部直接開 MainActivity 帶 extra 也不生效。 */
internal fun notificationTodoId(intent: Intent?): String? {
    if (intent?.component?.className != ReminderNotifier.NOTIFICATION_ENTRY) return null
    return intent.getStringExtra(ReminderNotifier.EXTRA_TODO_ID)
}
