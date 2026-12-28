package com.toptomcruise.missy.v2.data.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.util.UUID

/**
 * session token 只存在這台手機：EncryptedSharedPreferences（Keystore 包住的金鑰）比自組
 * EncryptedFile 少一條出錯路徑。沒有 token 就沒有雲端呼叫，登出即整個清掉。
 *
 * token 與 workspace 寫在同一個 key：一次讀就是一對，不會讀到換帳號換到一半的組合。
 * 舊版把兩個值分開存；第一次讀到舊格式就搬成一個 key，之後那兩個舊 key 不再存在。
 */
class SessionStore internal constructor(
    private val prefs: SharedPreferences,
) : SessionAccess {
    constructor(context: Context) : this(
        EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        ),
    )

    override fun session(): SessionPair? {
        prefs.getString(KEY_SESSION, null)?.let { return decode(it) }
        // 舊版：token 與 workspace 各一個 key；有缺就不算登入（沒有租戶可錄音）。
        val token = prefs.getString(LEGACY_TOKEN, null) ?: return null
        val workspace = prefs.getString(LEGACY_WORKSPACE, null) ?: return null
        return SessionPair(token, workspace).also { migrate(it) }
    }

    /** 只有這支手機有原音；換手機時 E4 靠這個 id 判斷（local_source.proto）。 */
    override fun deviceId(): String {
        prefs.getString(KEY_DEVICE, null)?.let { return it }
        val generated = "device_record_" + UUID.randomUUID().toString().replace("-", "")
        prefs.edit().putString(KEY_DEVICE, generated).apply()
        return generated
    }

    override fun save(session: SessionPair) {
        // 先落盤再換組：半途被殺掉，重開也只會是完整的一個帳號。
        // 換了登入（延長、換帳號）就不再有過期的問題：舊的記號一起清掉。
        prefs.edit()
            .putString(KEY_SESSION, encode(session))
            .remove(KEY_EXPIRED)
            .remove(LEGACY_TOKEN)
            .remove(LEGACY_WORKSPACE)
            .commit()
    }

    /** 過期只是記號：登入、資料、錄音與背景工作全部留在手機上。 */
    override fun markExpired() {
        prefs.edit().putBoolean(KEY_EXPIRED, true).commit()
    }

    override fun expired(): Boolean = prefs.getBoolean(KEY_EXPIRED, false)

    override fun clear() {
        val device = deviceId()
        val pending = prefs.all.entries.filter {
            it.key.startsWith(PENDING_PUSH_REVOKE_PREFIX) || it.key.startsWith(PUSH_REVOKE_CRED_PREFIX) || it.key.startsWith(PENDING_PUSH_CRED_PREFIX)
        }
        val edit = prefs.edit().clear().putString(KEY_DEVICE, device)
        for (entry in pending) {
            val value = entry.value
            if (value is String && value.isNotBlank()) edit.putString(entry.key, value)
        }
        edit.commit()
    }

    private fun prefixed(prefix: String): Map<String, String> = prefs.all.entries
        .filter { it.key.startsWith(prefix) }
        .mapNotNull { entry ->
            val token = entry.value as? String
            if (token == null || token.isBlank()) null else entry.key.removePrefix(prefix) to token
        }
        .toMap()

    override fun pendingPushRevocations(): Map<String, String> = prefixed(PENDING_PUSH_REVOKE_PREFIX)

    override fun savePendingPushRevocation(workspaceId: String, token: String) {
        if (workspaceId.isBlank() || token.isBlank()) return
        prefs.edit().putString(PENDING_PUSH_REVOKE_PREFIX + workspaceId, token).commit()
    }

    override fun clearPendingPushRevocation(workspaceId: String, token: String) {
        val key = PENDING_PUSH_REVOKE_PREFIX + workspaceId
        if (prefs.getString(key, null) == token) prefs.edit().remove(key).commit()
    }

    override fun pushRevokeCredentials(): Map<String, String> = prefixed(PUSH_REVOKE_CRED_PREFIX)

    override fun savePushRevokeCredential(workspaceId: String, credential: String) {
        if (workspaceId.isBlank() || credential.isBlank()) return
        prefs.edit().putString(PUSH_REVOKE_CRED_PREFIX + workspaceId, credential).commit()
    }

    override fun clearPushRevokeCredential(workspaceId: String, credential: String) {
        val key = PUSH_REVOKE_CRED_PREFIX + workspaceId
        if (prefs.getString(key, null) == credential) prefs.edit().remove(key).commit()
    }

    override fun pendingPushRevokeCredentials(): Map<String, String> = prefixed(PENDING_PUSH_CRED_PREFIX)

    override fun savePendingPushRevokeCredential(workspaceId: String, credential: String) {
        if (workspaceId.isBlank() || credential.isBlank()) return
        prefs.edit().putString(PENDING_PUSH_CRED_PREFIX + workspaceId, credential).commit()
    }

    override fun clearPendingPushRevokeCredential(workspaceId: String, credential: String) {
        val key = PENDING_PUSH_CRED_PREFIX + workspaceId
        if (prefs.getString(key, null) == credential) prefs.edit().remove(key).commit()
    }

    private fun migrate(session: SessionPair) = save(session)

    private fun encode(session: SessionPair): String = session.workspaceId + SEPARATOR + session.token

    private fun decode(raw: String): SessionPair? {
        val split = raw.indexOf(SEPARATOR)
        if (split <= 0) return null
        val token = raw.substring(split + 1)
        if (token.isEmpty()) return null
        return SessionPair(token = token, workspaceId = raw.substring(0, split))
    }

    private companion object {
        const val FILE_NAME = "missy_session"
        const val KEY_SESSION = "session_pair"
        const val KEY_DEVICE = "device_id"
        /** 只是一個「這個登入過期了」的記號，配著上面那一對存；不存任何新東西。 */
        const val KEY_EXPIRED = "session_expired"
        const val LEGACY_TOKEN = "session_token"
        const val LEGACY_WORKSPACE = "workspace_id"
        /** workspace 只用 `ws_` 開頭的安全字元；token 是英數與符號，不會有換行。 */
        const val SEPARATOR = '\n'
        const val PENDING_PUSH_REVOKE_PREFIX = "push_revoke:"
        const val PUSH_REVOKE_CRED_PREFIX = "push_revoke_cred:"
        const val PENDING_PUSH_CRED_PREFIX = "push_revoke_pending_cred:"
    }
}
