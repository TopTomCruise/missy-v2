package com.toptomcruise.missy.v2.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import com.toptomcruise.missy.v2.data.account.Accounts

/**
 * 畫面的外框：跟著目前帳號那一組換。換帳號時 [key] 把整個 composition 丟掉，
 * 上一組留在 Compose 裡的畫面狀態（含系統保存的）不會跟著過來；presenter 也改綁新的一組。
 * 沒登入時 binding 為 null，畫面只顯示登入卡，不會讀到任何人的資料庫。
 */
@Composable
internal fun T1AccountHost(
    accounts: Accounts,
    presenter: T1Presenter,
    /** 票 #498：第一次打開的問卷與示範；null（只有舊測試）就直接進平常的畫面。 */
    onboarding: OnboardingController? = null,
    onOpenSettings: () -> Unit = {},
) {
    val account by accounts.current.collectAsState()
    val bound by presenter.boundWorkspace.collectAsState()
    LaunchedEffect(account) { presenter.bind(account?.repository) }
    key(account?.workspaceId) {
        // 畫面的帳號與 presenter 綁的帳號還沒對上：這一幀什麼都不畫，不留上一個帳號的內容。
        if (bound == account?.workspaceId) {
            // 票 #498：第一次打開的問卷與示範包在平常的畫面外面。
            if (onboarding == null) {
                T1App(presenter = presenter, onOpenSettings = onOpenSettings)
            } else {
                OnboardingHost(onboarding, presenter, account?.repository, onOpenSettings) {
                    T1App(presenter = presenter, onOpenSettings = onOpenSettings)
                }
            }
        }
    }
}
