package com.toptomcruise.missy.v2.data.account

import android.content.SharedPreferences
import java.io.File

/**
 * 舊檔只有一個租戶：讀它自己記的 workspace_id 決定歸屬，不猜。
 * 任何一張有 workspace 的表都算；讀不到就往外丟，由呼叫端決定「還不知道」，不要吞成「沒有主人」。
 * 舊版沒有那張表（no such table）算它空著，不是讀不到。
 */
internal fun legacyWorkspaceOf(file: File): String? =
    android.database.sqlite.SQLiteDatabase.openDatabase(
        file.path,
        null,
        android.database.sqlite.SQLiteDatabase.OPEN_READONLY,
        KeepCorruptFile,
    ).use { db ->
        WORKSPACE_TABLES.asSequence()
            .mapNotNull { table -> firstWorkspace(db, table) }
            .firstOrNull { it.isNotBlank() }
    }

/**
 * 讀不懂的檔不能刪：預設的錯誤處理器遇到壞檔會把檔刪掉重建成空的（那是別人的資料）。
 * 這裡什麼都不做，損壞的那次呼叫自己會丟錯，呼叫端記成「還不知道」或跳過。
 */
private object KeepCorruptFile : android.database.DatabaseErrorHandler {
    override fun onCorruption(db: android.database.sqlite.SQLiteDatabase) = Unit
}

private fun firstWorkspace(db: android.database.sqlite.SQLiteDatabase, table: String): String? =
    try {
        db.rawQuery("SELECT workspace_id FROM $table WHERE workspace_id <> '' LIMIT 1", null).use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (missing: android.database.sqlite.SQLiteException) {
        if (missing.message?.contains("no such table") == true) null else throw missing
    }

/**
 * 舊檔裡可能記著主人的表（順序固定，讀到第一個有值的就停）。
 * 只要表上有 workspace_id 就要列進來；[AccountDatabasesSchemaTest] 對著資料庫結構檢查，漏一張會紅。
 */
internal val WORKSPACE_TABLES = listOf(
    "recording_session",
    "draft",
    "brand_fact",
    "pending_question",
    "draft_deal",
    "deal",
    "deal_snapshot",
)

/**
 * 哪個帳號用哪一個資料庫檔：這份對照表只存在這台手機，換帳號就是換檔，不是換檔裡的 workspace。
 *
 * 舊版整個程式只有一個 `missy.db`。更新後第一次開判主人，結果只有三種，判完寫下來：
 * - 有主人：更新當下有人登入就是他；沒人登入就看舊檔裡任何一張表記的 workspace。永遠不改。
 * - 沒有主人：每一張有 workspace_id 的表都成功讀完而且都是空的。永遠不改。
 * - 還不知道：開檔或查詢出錯。記下來，之後只看舊檔內容（不再看當下誰登入），
 *   啟動時與替還沒有檔案的帳號配檔之前各再試一次；還是讀不到就用新檔，這是刻意接受的限制。
 *
 * 已經配好檔案的帳號不會被改成舊檔；舊檔不刪、不搬。
 */
class AccountDatabases(
    private val prefs: SharedPreferences,
    private val databaseDir: File,
    private val readLegacyWorkspace: (File) -> String?,
) {
    private val legacy = File(databaseDir, LEGACY_FILE)

    /**
     * 判舊檔的主人是誰；判成有主人或沒有主人就固定下來。
     * [currentWorkspace] 只在「第一次判斷」能用：之後（包括上次記成還不知道）只看舊檔內容。
     */
    @Synchronized
    fun attributeLegacy(currentWorkspace: String?) {
        when (legacyState()) {
            LegacyState.OWNER, LegacyState.NONE -> return
            LegacyState.UNKNOWN -> decide(null)
            LegacyState.UNJUDGED -> decide(currentWorkspace)
        }
    }

    private fun decide(currentWorkspace: String?) {
        if (!legacy.isFile) {
            record(NONE)
            return
        }
        if (currentWorkspace != null) {
            assign(currentWorkspace)
            return
        }
        val owner = try {
            readLegacyWorkspace(legacy)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            // 讀不到不是「沒有主人」：記成還不知道，之後再試，不要把原主人的資料關在門外。
            record(UNKNOWN)
            return
        }
        if (owner != null) assign(owner) else record(NONE)
    }

    /** 這個帳號的檔名；第一次看到就配一個新檔，之後固定，換回來還是同一份。 */
    @Synchronized
    fun fileFor(workspaceId: String): String {
        prefs.getString(key(workspaceId), null)?.let { return it }
        // 替還沒有檔案的帳號配檔之前，再試一次舊檔是誰的（只看內容）。
        if (legacyState() == LegacyState.UNKNOWN) attributeLegacy(null)
        prefs.getString(key(workspaceId), null)?.let { return it }
        val name = newFile(workspaceId)
        prefs.edit().putString(key(workspaceId), name).commit()
        return name
    }

    fun ownerOf(fileName: String): String? {
        if (fileName == LEGACY_FILE) {
            return prefs.getString(KEY_LEGACY_OWNER, null)?.takeIf { it != NONE && it != UNKNOWN }
        }
        return prefs.all.entries
            .firstOrNull { it.value == fileName }
            ?.key
            ?.takeIf { it.startsWith(PREFIX) }
            ?.removePrefix(PREFIX)
    }

    /**
     * 這支手機上的每一個資料庫檔（含沒有主人與還不知道主人的舊檔）；只列檔名，不開檔。
     * 清理走這一份，跟現在誰登入無關。
     */
    @Synchronized
    fun allFiles(): List<String> {
        val named = prefs.all.entries.filter { it.key.startsWith(PREFIX) }.map { it.value as String }
        val legacyPresent = if (legacy.isFile) listOf(LEGACY_FILE) else emptyList()
        return (named + legacyPresent).distinct().filter { File(databaseDir, it).isFile }
    }

    private fun legacyState(): LegacyState {
        if (!prefs.contains(KEY_LEGACY_OWNER)) return LegacyState.UNJUDGED
        return when (prefs.getString(KEY_LEGACY_OWNER, null)) {
            NONE -> LegacyState.NONE
            UNKNOWN -> LegacyState.UNKNOWN
            null -> LegacyState.UNJUDGED
            else -> LegacyState.OWNER
        }
    }

    /** 判成有主人：主人與「他用舊檔」一起寫下去，半途被殺也只會是完整的一組。 */
    private fun assign(workspaceId: String) {
        val edit = prefs.edit().putString(KEY_LEGACY_OWNER, workspaceId)
        // 已經有自己檔案的帳號不能被改成舊檔：對照表一旦寫下就固定。
        if (!prefs.contains(key(workspaceId))) edit.putString(key(workspaceId), LEGACY_FILE)
        edit.commit()
    }

    private fun record(state: String) {
        prefs.edit().putString(KEY_LEGACY_OWNER, state).commit()
    }

    private fun key(workspaceId: String): String = PREFIX + workspaceId

    /** 檔名只用 workspace 的安全字元；不同於原字串時補一個短雜湊，兩個帳號不會撞到同一個檔。 */
    private fun newFile(workspaceId: String): String {
        val safe = workspaceId.map { if (it.isLetterOrDigit()) it else '_' }.joinToString("")
        val tail = if (safe == workspaceId) "" else "_" + workspaceId.hashCode().toUInt().toString(16)
        return "missy_$safe$tail.db"
    }

    private enum class LegacyState { UNJUDGED, OWNER, NONE, UNKNOWN }

    private companion object {
        const val LEGACY_FILE = "missy.db"
        const val PREFIX = "db:"

        /** 舊檔誰的：workspace、[NONE]（讀完都是空的）、[UNKNOWN]（讀不到，之後再試）。 */
        const val KEY_LEGACY_OWNER = "legacy_owner"
        const val NONE = "none"
        const val UNKNOWN = "unknown"
    }
}
