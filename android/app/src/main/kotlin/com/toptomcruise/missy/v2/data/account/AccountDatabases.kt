package com.toptomcruise.missy.v2.data.account

import android.content.SharedPreferences
import java.io.File

/** 舊檔只有一個租戶：讀它自己記的 workspace_id 決定歸屬，不猜。 */
internal fun legacyWorkspaceOf(file: File): String? =
    android.database.sqlite.SQLiteDatabase.openDatabase(
        file.path,
        null,
        android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
    ).use { db ->
        db.rawQuery("SELECT workspace_id FROM recording_session ORDER BY started_at DESC LIMIT 1", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }

/**
 * 哪個帳號用哪一個資料庫檔：這份對照表只存在這台手機，換帳號就是換檔，不是換檔裡的 workspace。
 *
 * 舊版整個程式只有一個 `missy.db`。更新後第一次開：整組歸給「目前登入的帳號」；
 * 目前沒登入就歸給舊檔 `recording_session.workspace_id` 那個帳號，之後才有人開資料庫。
 * 舊檔同時混到兩個帳號的情形不處理（只有開發機這樣用過）。讀不出自己的帳號時，
 * 舊檔留在原地不動，新帳號各用新檔。
 */
class AccountDatabases(
    private val prefs: SharedPreferences,
    databaseDir: File,
    private val readLegacyWorkspace: (File) -> String?,
) {
    private val legacy = File(databaseDir, LEGACY_FILE)

    /** 先寫對照表再開檔：半途被殺掉，重開也只會是完整的一個帳號。 */
    fun attributeLegacy(currentWorkspace: String?) {
        if (!legacy.isFile || ownerOf(LEGACY_FILE) != null) return
        val owner = currentWorkspace ?: runCatching { readLegacyWorkspace(legacy) }.getOrNull() ?: return
        prefs.edit().putString(key(owner), LEGACY_FILE).commit()
    }

    /** 這個帳號的檔名；第一次看到就配一個新檔，之後固定，換回來還是同一份。 */
    fun fileFor(workspaceId: String): String {
        prefs.getString(key(workspaceId), null)?.let { return it }
        val name = newFile(workspaceId)
        prefs.edit().putString(key(workspaceId), name).commit()
        return name
    }

    fun ownerOf(fileName: String): String? = prefs.all.entries
        .firstOrNull { it.value == fileName }
        ?.key
        ?.takeIf { it.startsWith(PREFIX) }
        ?.removePrefix(PREFIX)

    private fun key(workspaceId: String): String = PREFIX + workspaceId

    /** 檔名只用 workspace 的安全字元；不同於原字串時補一個短雜湊，兩個帳號不會撞到同一個檔。 */
    private fun newFile(workspaceId: String): String {
        val safe = workspaceId.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("")
        val tail = if (safe == workspaceId) "" else "_" + workspaceId.hashCode().toUInt().toString(16)
        return "missy_$safe$tail.db"
    }

    private companion object {
        const val LEGACY_FILE = "missy.db"
        const val PREFIX = "db:"
    }
}
