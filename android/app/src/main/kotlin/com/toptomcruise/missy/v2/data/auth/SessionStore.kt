package com.toptomcruise.missy.v2.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/**
 * session token 只存在這台手機：EncryptedSharedPreferences（Keystore 包住的金鑰）比自組
 * EncryptedFile 少一條出錯路徑。沒有 token 就沒有雲端呼叫，登出即整個清掉。
 */
class SessionStore(context: Context) : SessionIdentity {
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        FILE_NAME,
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun token(): String? = prefs.getString(KEY_TOKEN, null)

    override fun workspaceId(): String? = prefs.getString(KEY_WORKSPACE, null)

    /** 只有這支手機有原音；換手機時 E4 靠這個 id 判斷（local_source.proto）。 */
    override fun deviceId(): String {
        prefs.getString(KEY_DEVICE, null)?.let { return it }
        val generated = "device_record_" + UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_DEVICE, generated).apply()
        return generated
    }

    fun save(token: String, workspaceId: String?) {
        prefs.edit().putString(KEY_TOKEN, token).apply {
            if (workspaceId != null) putString(KEY_WORKSPACE, workspaceId)
        }.apply()
    }

    fun clear() {
        val device = deviceId()
        prefs.edit().clear().putString(KEY_DEVICE, device).apply()
    }

    private companion object {
        const val FILE_NAME = "missy_session"
        const val KEY_TOKEN = "session_token"
        const val KEY_WORKSPACE = "workspace_id"
        const val KEY_DEVICE = "device_id"
    }
}
