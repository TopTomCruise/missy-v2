package com.toptomcruise.missy.v2

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.auth.GmailAuthorization
import com.toptomcruise.missy.v2.data.platform.ArmedNotifier
import com.toptomcruise.missy.v2.data.platform.DraftNotifier
import com.toptomcruise.missy.v2.data.platform.ReminderNotifier
import com.toptomcruise.missy.v2.data.state.refreshBrandDeals
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.ocr.CardOcrFiles
import com.toptomcruise.missy.v2.ui.DraftTab
import com.toptomcruise.missy.v2.ui.HomeTopRequest
import com.toptomcruise.missy.v2.ui.LocalHomeTopRequest
import com.toptomcruise.missy.v2.ui.T1AccountHost
import com.toptomcruise.missy.v2.ui.T1Presenter
import com.toptomcruise.missy.v2.ui.T1Screen
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import kotlin.coroutines.resume

/** T1 的唯一入口；畫面只透過 T1Presenter 讀寫 MissyRepository。 */
class MainActivity : ComponentActivity() {
    private val session: MainSession by viewModels {
        viewModelFactory { initializer { MainSession((application as ContainerOwner).container, applicationContext) } }
    }
    private lateinit var container: AppContainer
    private lateinit var presenter: T1Presenter
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        presenter.finishMicrophonePermission(granted)
    }
    /** 票 #185：只要求 READ_CALENDAR；結果回來一律重新檢查系統權限再決定 C11/C12。 */
    private val calendarPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        presenter.finishCalendarPermission(granted)
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        presenter.finishNotificationPermission()
        // 剛剛給了通知權限：重算一次；之前時間已過的提醒不會補響（已標 SKIPPED）。
        container.requestReminderReschedule()
    }
    private val armedMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        presenter.finishArmedPermission()
    }
    private val armedNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        presenter.finishArmedPermission()
    }
    /** 票 #192：名片掃描的系統相機／選照片結果（暫存檔記在 [MainSession]）。 */
    private val cardCameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        presenter.finishCardCameraPermission(granted)
    }
    private val takePictureResult = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val file = session.pendingCardCameraFile
        session.pendingCardCameraFile = null
        if (!success) file?.let(CardOcrFiles::delete)
        presenter.finishCardCameraCapture(success, if (success) file?.absolutePath else null)
    }
    private val cardPhotoPicker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        presenter.finishCardPhotoPick(uri)
    }
    /** Google 同意畫面（StartIntentSenderForResult）回來；只有這趟等待中的授權收得到。 */
    private val gmailAuthorizationResult = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val continuation = session.gmailAuthContinuation
        session.gmailAuthContinuation = null
        if (continuation != null && continuation.isActive) continuation.resume(result.data)
    }

    /** 票 #527：對話裡的拍照、選照片、用說的。 */
    private val chatFiles = ChatFileLaunchers(this) { presenter.chatFilePlatform }
    private val homeTop = HomeTopRequest()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        container = (application as ContainerOwner).container
        // 重建畫面拿到的是同一個 presenter：停在原頁、打到一半的字還在（票 #364）。
        presenter = session.presenter
        val scope = session.scope
        presenter.requestMicrophone = { microphone.launch(Manifest.permission.RECORD_AUDIO) }
        presenter.requestCalendarPermission = { calendarPermission.launch(Manifest.permission.READ_CALENDAR) }
        presenter.requestArmedMicrophone = { armedMicrophone.launch(Manifest.permission.RECORD_AUDIO) }
        presenter.requestArmedNotifications = { armedNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
        presenter.requestCardCamera = {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCardCamera()
            } else {
                cardCameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
        presenter.requestCardPhotoPicker = {
            runCatching { cardPhotoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                .onFailure { presenter.finishCardPhotoPick(null) }
        }
        chatFiles.connect()
        presenter.openCardCameraSettings = {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
        presenter.requestGoogleSignIn = {
            scope.launch {
                val failure = container.auth.signInWithGoogle(this@MainActivity)
                presenter.finishGoogleSignIn(failure)
            }
        }
        // 只有使用者按「連接 Gmail／重新連接」才會走到這裡；登入時不要求 Gmail 權限。
        presenter.requestGmailAuthorization = {
            scope.launch {
                val outcome = GmailAuthorization().serverAuthCode(
                    activity = this@MainActivity,
                    webClientId = BuildConfig.GOOGLE_WEB_CLIENT_ID,
                ) { pendingIntent ->
                    suspendCancellableCoroutine { continuation ->
                        session.gmailAuthContinuation = continuation
                        continuation.invokeOnCancellation {
                            if (session.gmailAuthContinuation === continuation) session.gmailAuthContinuation = null
                        }
                        runCatching {
                            gmailAuthorizationResult.launch(
                                IntentSenderRequest.Builder(pendingIntent.intentSender).build(),
                            )
                        }.onFailure {
                            if (session.gmailAuthContinuation === continuation) session.gmailAuthContinuation = null
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                }
                presenter.finishGmailAuthorization(outcome)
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
                CompositionLocalProvider(LocalHomeTopRequest provides homeTop) {
                    T1AccountHost(container.accounts, presenter, session.onboarding) {
                        startActivity(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", packageName, null),
                            ),
                        )
                    }
                }
            }
        }
        openDraftFromNotification(intent)
        openTodoFromNotification(intent)
        openDealFromNotification(intent)
        openArmedFromNotification(intent)
        openHomeFromNotification(intent)
        openMeetingPrepFromNotification(intent)
        // App 啟動：排程以 Vault 現況為準（背景執行，不擋畫面）。
        container.requestReminderReschedule()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 通知只帶 draftId；點進來就開那一份，不退回「最新草稿」。
        openDraftFromNotification(intent)
        openTodoFromNotification(intent)
        openDealFromNotification(intent)
        openArmedFromNotification(intent)
        openHomeFromNotification(intent)
        openMeetingPrepFromNotification(intent)
    }

    override fun onStart() {
        super.onStart()
        presenter.setForeground(true)
    }

    override fun onResume() {
        super.onResume()
        // 從系統設定開好通知回來：首頁那張「通知沒開」要跟著收掉。
        presenter.refreshNotificationPermission()
        // 票 #185：行事曆權限可能在系統設定被撤銷或重新允許；回到前景一律重查。
        presenter.refreshCalendarPermission()
        // 票 #183：回到前景（含從助手返回）重查助手狀態，不因頁面重查多送補送。
        presenter.refreshCallHelper()
        // 票 #257：被系統殺掉後重開，先成功重讀行事曆才恢復待錄待命與排程。
        presenter.refreshArmedOnForeground()
        // 票 #192：從系統設定開好相機權限回來，直接繼續拍照。
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            presenter.resumeCardCameraAfterSettings()
        }
    }

    private fun launchCardCamera() {
        val file = runCatching { CardOcrFiles.createTempCardFile(this) }.getOrNull()
        if (file == null) {
            presenter.finishCardCameraCapture(false, null)
            return
        }
        session.pendingCardCameraFile?.let(CardOcrFiles::delete)
        session.pendingCardCameraFile = file
        runCatching { takePictureResult.launch(CardOcrFiles.uriFor(this, file)) }.onFailure {
            CardOcrFiles.delete(file)
            session.pendingCardCameraFile = null
            presenter.finishCardCameraCapture(false, null)
        }
    }

    private fun openDraftFromNotification(intent: Intent?) {
        val draftId = intent?.getStringExtra(DraftNotifier.EXTRA_DRAFT_ID) ?: return
        intent.removeExtra(DraftNotifier.EXTRA_DRAFT_ID)
        presenter.openDraftFromNotification(draftId, DraftTab.Summary)
    }

    /** 期限提醒帶 todo_id：只認非公開的 activity-alias 入口；公開的 MainActivity 直接忽略這個 extra。 */
    private fun openTodoFromNotification(intent: Intent?) {
        val todoId = notificationTodoId(intent) ?: return
        intent?.removeExtra(ReminderNotifier.EXTRA_TODO_ID)
        // 只開那一件；讀不到（前一個帳號的通知、已經不在）由 presenter 提示，正在錄音時留在錄音頁。
        presenter.openTodoFromNotification(todoId)
    }

    /** 客戶回信通知帶 brand_id／deal_id：只認非公開的 activity-alias 入口；正在錄音時留在錄音頁。 */
    private fun openDealFromNotification(intent: Intent?) {
        val (brandId, dealId) = notificationMailDeal(intent) ?: return
        intent?.removeExtra(ReminderNotifier.EXTRA_BRAND_ID)
        intent?.removeExtra(ReminderNotifier.EXTRA_DEAL_ID)
        if (presenter.ui.value.screen == T1Screen.Recording) return
        presenter.closeMissy()
        presenter.openDealOf(brandId, dealId)
        container.account?.let { account ->
            container.scope.launch(Dispatchers.IO) { runCatching { account.repository.refreshBrandDeals(brandId) } }
        }
    }

    /** 早上那一則回首頁看「今天先追」與今天到期的：收起對話面板、捲回最上面；正在錄音時留在錄音頁。 */
    private fun openHomeFromNotification(intent: Intent?) {
        if (!notificationOpensHome(intent)) return
        intent?.removeExtra(ReminderNotifier.EXTRA_OPEN_HOME)
        if (presenter.ui.value.screen == T1Screen.Recording) return
        presenter.closeMissy()
        presenter.backHome()
        homeTop.pending = true
    }

    /** 會前提醒只經不公開的通知入口打開會前準備；冷啟動先等行事曆初始化完成；正在錄音時留在錄音頁。 */
    private fun openMeetingPrepFromNotification(intent: Intent?) {
        val key = notificationMeetingPrepKey(intent) ?: return
        intent?.removeExtra(ReminderNotifier.EXTRA_MEETING_PREP_KEY)
        if (presenter.ui.value.screen == T1Screen.Recording) return
        presenter.closeMissy()
        val coordinator = container.account?.repository?.calendarCoordinator
        if (coordinator == null || coordinator.homeState().snapshot != null) {
            presenter.openMeetingPrep(key)
            return
        }
        container.scope.launch(Dispatchers.Main.immediate) {
            coordinator.awaitInitialized(5_000L)
            if (presenter.ui.value.screen == T1Screen.Recording) return@launch
            presenter.openMeetingPrep(key)
        }
    }

    /** 未錄通知只經不公開的通知入口開待錄頁；外部直接開 MainActivity 帶 extra 不生效。 */
    private fun openArmedFromNotification(intent: Intent?) {
        if (!notificationOpensArmed(intent)) return
        intent?.removeExtra(ArmedNotifier.EXTRA_OPEN_ARMED)
        presenter.openArmedFromNotification()
    }

    override fun onStop() {
        super.onStop()
        // 回桌面、鎖螢幕、滑掉才算離開 App；切深淺色等重建畫面不算（票 #364）。
        if (!isChangingConfigurations) presenter.leaveApp()
        presenter.setForeground(false)
    }
}

/** 只有從 exported=false 的通知入口進來才讀 todo_id；外部直接開 MainActivity 帶 extra 也不生效。 */
internal fun notificationTodoId(intent: Intent?): String? {
    if (intent?.component?.className != ReminderNotifier.NOTIFICATION_ENTRY) return null
    return intent.getStringExtra(ReminderNotifier.EXTRA_TODO_ID)
}

internal fun notificationMailDeal(intent: Intent?): Pair<String, String>? {
    if (intent?.component?.className != ReminderNotifier.NOTIFICATION_ENTRY) return null
    val brandId = intent.getStringExtra(ReminderNotifier.EXTRA_BRAND_ID)?.takeIf { it.isNotBlank() } ?: return null
    val dealId = intent.getStringExtra(ReminderNotifier.EXTRA_DEAL_ID)?.takeIf { it.isNotBlank() } ?: return null
    return brandId to dealId
}

internal fun notificationOpensHome(intent: Intent?): Boolean =
    intent?.component?.className == ReminderNotifier.NOTIFICATION_ENTRY && intent.getBooleanExtra(ReminderNotifier.EXTRA_OPEN_HOME, false)

internal fun notificationOpensArmed(intent: Intent?): Boolean =
    intent?.component?.className == ReminderNotifier.NOTIFICATION_ENTRY && intent.getBooleanExtra(ArmedNotifier.EXTRA_OPEN_ARMED, false)

internal fun notificationMeetingPrepKey(intent: Intent?): String? {
    if (intent?.component?.className != ReminderNotifier.NOTIFICATION_ENTRY) return null
    return intent.getStringExtra(ReminderNotifier.EXTRA_MEETING_PREP_KEY)?.takeIf { it.isNotBlank() }
}
