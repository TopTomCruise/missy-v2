package com.toptomcruise.missy.v2.data.auth

/**
 * 資料層只需要工作區與這台手機的裝置 id；正式路徑由 [SessionStore] 提供。
 * 抽成介面讓 JVM/Robolectric 旅程測試可以用記憶體實作，不必碰 Android Keystore。
 */
interface SessionIdentity {
    fun workspaceId(): String?
    fun deviceId(): String
}
