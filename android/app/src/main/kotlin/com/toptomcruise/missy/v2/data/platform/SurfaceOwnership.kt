package com.toptomcruise.missy.v2.data.platform

import android.content.SharedPreferences

/**
 * 手機上的通知現在是誰的：程序被關掉也還在，啟動時才分得出「同一個帳號重開」與「換了人」。
 * 值：null（還沒記過，更新到這一版第一次啟動）、[SWITCHING]（切換到一半被殺掉）、
 * [NOBODY]（沒人登入），其餘是 workspace。
 */
class SurfaceOwnership(private val prefs: SharedPreferences) {
    fun read(): String? = prefs.getString(KEY, null)

    /** 收完了，記成新的主人（null＝沒人登入）。 */
    fun write(workspaceId: String?) {
        prefs.edit().putString(KEY, keyOf(workspaceId)).commit()
    }

    /** 收之前先記成切換中：中間被殺掉，下一次啟動會再收一次。 */
    fun markSwitching() {
        prefs.edit().putString(KEY, SWITCHING).commit()
    }

    companion object {
        const val SWITCHING = "-switching-"
        const val NOBODY = "-nobody-"

        /** 這個帳號在紀錄裡長什麼樣子（null＝沒人登入）。 */
        fun keyOf(workspaceId: String?): String = workspaceId ?: NOBODY

        private const val KEY = "owner"
    }
}
