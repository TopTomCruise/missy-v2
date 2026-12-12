package com.toptomcruise.missy.v2

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.toptomcruise.missy.v2.designsystem.MissyTheme
import com.toptomcruise.missy.v2.ui.T1App
import com.toptomcruise.missy.v2.ui.T1Presenter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** T1 的唯一入口；畫面只透過 T1Presenter 讀寫 MissyRepository。 */
class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var presenter: T1Presenter
    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) presenter.startRecording() else presenter.notice("沒有麥克風權限，無法錄音")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as MissyApp).container
        presenter = T1Presenter(container.repository, container.auth, applicationContext, scope)
        presenter.requestMicrophone = { microphone.launch(Manifest.permission.RECORD_AUDIO) }
        presenter.requestGoogleSignIn = {
            scope.launch {
                val failure = container.auth.signInWithGoogle(this@MainActivity)
                presenter.finishGoogleSignIn(failure)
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
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 通知本體只帶「草稿好了」；點進來開最新一份草稿，內容留在 App 裡才載入。
        presenter.openLatestDraft()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
