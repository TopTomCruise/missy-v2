package com.toptomcruise.missy.v2.data.handoff

import android.content.SharedPreferences

/**
 * 一份交接屬於第一次收下它的帳號（票 #181）。這份紀錄必須跨帳號共用（裝置層），
 * 不能放進任一個帳號的金庫：換到乙之後重送，乙的金庫看不到甲的收據，
 * 若只查自己那本就會替乙再建一場、蓋掉甲的檔案。
 */
interface HandoffOwnership {
    fun ownerOf(handoffId: String): String?

    /** 只有還沒有人認領時才寫入；回 true 表示這一份現在屬於 [workspaceId]。 */
    fun claim(handoffId: String, workspaceId: String): Boolean
}

/** 正式路徑：裝置上的一個小型 SharedPreferences（跨帳號、重開 App 仍在）。 */
class StoredHandoffOwnership(private val prefs: SharedPreferences) : HandoffOwnership {
    override fun ownerOf(handoffId: String): String? = prefs.getString(key(handoffId), null)

    override fun claim(handoffId: String, workspaceId: String): Boolean = synchronized(this) {
        val owner = ownerOf(handoffId)
        if (owner != null) return owner == workspaceId
        prefs.edit().putString(key(handoffId), workspaceId).commit()
    }

    private fun key(handoffId: String) = "owner:$handoffId"
}
