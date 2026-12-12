package com.toptomcruise.missy.v2.data.platform

import kotlinx.coroutines.flow.Flow

/**
 * 畫面只需要「現在有沒有網路」；正式路徑由 [Connectivity] 提供。
 * 抽成介面讓資料層旅程測試能固定連線狀態，不必依賴 Robolectric 的網路 shadow。
 */
interface NetworkMonitor {
    val online: Flow<Boolean>
    fun isOnlineNow(): Boolean
}
