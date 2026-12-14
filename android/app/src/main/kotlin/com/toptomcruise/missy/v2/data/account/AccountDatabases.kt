package com.toptomcruise.missy.v2.data.account

import android.content.SharedPreferences
import java.io.File

/**
 * 舊檔只有一個租戶：讀它自己記的 workspace_id 決定歸屬，不猜。
 * 任何一張有 workspace 的表都算；錄音那張沒有列（只有草稿、用詞），就往下看草稿與品牌事實。
 */
internal fun legacyWorkspaceOf(file: File): String? =
    android.database.sqlite.SQLiteDatabase.openDatabase(
        file.path,
        null,
        android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
    ).use { db ->
        WORKSPACE_TABLES.asSequence()
            .mapNotNull { table -> runCatching { firstWorkspace(db, table) }.getOrNull() }
            .firstOrNull { it.isNotBlank() }
    }

private fun firstWorkspace(db: android.database.sqlite.SQLiteDatabase, table: String): String? =
    db.rawQuery("SELECT workspace_id FROM $table WHERE workspace_id <> '' LIMIT 1", null).use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
    }

/** 舊檔裡可能記著主人的表；順序固定，讀到第一個有值的就停。 */
private val WORKSPACE_TABLES = listOf("recording_session", "draft", "brand_fact")

/**
 * 哪個帳號用哪一個資料庫檔：這份對照表只存在這台手機，換帳號就是換檔，不是換檔裡的 workspace。
 *
 * 舊版整個程式只有一個 `missy.db`。更新後第一次開判一次主人，判完就寫進對照表，之後永遠不改：
 * 目前登入的帳號 → 舊檔裡任何一張表記的 workspace → 都沒有就記成「沒有主人」，誰登入都用新檔。
 * 舊檔不刪、不搬；判斷在任何人開資料庫之前完成，半途被殺掉也只是重判一次。
 */
class AccountDatabases(
    private val prefs: SharedPreferences,
    databaseDir: File,
    private val readLegacyWorkspace: (File) -> String?,
) {
    private val legacy = File(databaseDir, LEGACY_FILE)

    /**
     * 判一次舊檔的主人是誰，寫下來就不再改。已經判過（有主人、或判定沒有主人）就直接結束，
     * 晚到的帳號不會把別人的舊檔搶走，也不會把自己的對照表蓋成舊檔。
     */
    @Synchronized
    fun attributeLegacy(currentWorkspace: String?) {
        if (prefs.contains(KEY_LEGACY_OWNER)) return
        if (!legacy.isFile) return
        val owner = currentWorkspace?.takeIf { it.isNotBlank() }
            ?: runCatching { readLegacyWorkspace(legacy) }.getOrNull()?.takeIf { it.isNotBlank() }
        val edit = prefs.edit().putString(KEY_LEGACY_OWNER, owner ?: NO_OWNER)
        // 已經有自己檔案的帳號不能被改成舊檔：對照表一旦寫下就固定。
        if (owner != null && !prefs.contains(key(owner))) edit.putString(key(owner), LEGACY_FILE)
        edit.commit()
    }

    /** 這個帳號的檔名；第一次看到就配一個新檔，之後固定，換回來還是同一份。 */
    fun fileFor(workspaceId: String): String {
        prefs.getString(key(workspaceId), null)?.let { return it }
        val name = newFile(workspaceId)
        prefs.edit().putString(key(workspaceId), name).commit()
        return name
    }

    fun ownerOf(fileName: String): String? {
        if (fileName == LEGACY_FILE) {
            return prefs.getString(KEY_LEGACY_OWNER, null)?.takeIf { it != NO_OWNER }
        }
        return prefs.all.entries
            .firstOrNull { it.value == fileName }
            ?.key
            ?.takeIf { it.startsWith(PREFIX) }
            ?.removePrefix(PREFIX)
    }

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

        /** 舊檔歸屬只判一次：值是 workspace，或 [NO_OWNER]（誰登入都用新檔）。 */
        const val KEY_LEGACY_OWNER = "legacy_owner"
        const val NO_OWNER = "none"
    }
}
