package com.toptomcruise.missy.v2

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.ui.OnboardingController
import com.toptomcruise.missy.v2.ui.T1Presenter
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File

/**
 * [MainActivity] 重建（切深淺色、改字級、轉向）要留著的東西（票 #364）：presenter 帶著目前在哪一頁與打到一半的字；
 * 系統相機與 Google 同意畫面的結果也可能回到重建後的 Activity。Activity 真的結束才收掉。
 */
internal class MainSession(container: AppContainer, context: Context) : ViewModel() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 沒登入就沒有帳號那一組：畫面只顯示登入卡，presenter 不綁任何人的資料庫。 */
    val presenter = T1Presenter(container.account?.repository, container.auth, context, scope, container.clock)

    /** 票 #498：第一次打開。和 presenter 一起活著，轉向時示範生成不重來。 */
    val onboarding = OnboardingController(scope, presenter, container.clock)

    var pendingCardCameraFile: File? = null
    var gmailAuthContinuation: CancellableContinuation<Intent?>? = null

    override fun onCleared() {
        gmailAuthContinuation?.cancel()
        gmailAuthContinuation = null
        scope.cancel()
    }
}
