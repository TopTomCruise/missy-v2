package com.toptomcruise.missy.v2.ui

import androidx.activity.ComponentActivity

/**
 * 只有 Compose 測試與預覽用：不建資料層、不連網，讓單一狀態可以在 412dp × 100%／130% 下被點亮。
 * 沒有 launcher intent，正式 App 不會開到這個 Activity。
 */
class T1TestHostActivity : ComponentActivity()
