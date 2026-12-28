package com.toptomcruise.missy.v2.data.push

import android.content.Context

/** 這台手機目前的 FCM 權杖：只存裝置層級，換帳號不變；真正綁定哪個帳號由雲端登記表決定。 */
class PushTokenStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun token(): String? = prefs.getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun save(token: String) {
        if (token.isBlank()) return
        prefs.edit().putString(KEY_TOKEN, token).commit()
    }

    private companion object {
        const val PREFS = "missy_push_token"
        const val KEY_TOKEN = "fcm_token"
    }
}
