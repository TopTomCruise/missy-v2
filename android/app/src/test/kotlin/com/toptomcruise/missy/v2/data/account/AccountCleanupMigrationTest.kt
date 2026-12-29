package com.toptomcruise.missy.v2.data.account

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.platform.SurfaceOwnership
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.sql.DriverManager

/**
 * 清理會打開別的帳號（與沒有主人的舊檔）的資料庫；那些檔可能是第 1 版（沒有 due_reminder）。
 * 打開它們不能只把版本號寫成新版：那樣子那個帳號登回來時系統以為升過了，缺的表永遠補不上。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountCleanupMigrationTest : AccountSwitchTestBase() {
    /** 正式開檔（跟 AppContainer 的預設值一樣）。 */
    private fun realDatabase(name: String): MissyDatabase =
        MissyDatabase(AndroidSqliteDriver(MissyDatabase.Schema, context, name))

    /**
     * 做一份真的第 1 版：先用正式開檔建出最新版，再拿掉 due_reminder 並把版本號寫回 1，
     * 跟舊手機上那個檔一樣。順手留一筆真的資料，升級不能把它弄丟。
     */
    private fun seedVersion1(name: String, recordingId: String) {
        val driver = AndroidSqliteDriver(MissyDatabase.Schema, context, name)
        val database = MissyDatabase(driver)
        val started = clock.nowMs() - 1_000
        Vault(database, clock).saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_old",
                device_id = "device_test",
                meeting_id = "",
                brand_id = "brand_1",
                started_at = started,
                ended_at = started + 1_000,
                duration_ms = 1_000,
                segment_count = 0,
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        driver.close()

        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite:${context.getDatabasePath(name).absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("DROP TABLE due_reminder")
                // 15.sqm 才加的兩欄。
                statement.execute("ALTER TABLE deal DROP COLUMN stage")
                statement.execute("ALTER TABLE deal DROP COLUMN stage_history_json")
                // 16.sqm 才加的兩欄。
                statement.execute("ALTER TABLE deal DROP COLUMN notes_revision")
                statement.execute("ALTER TABLE deal DROP COLUMN last_note_on")
                statement.execute("ALTER TABLE deleted_draft DROP COLUMN cloud_state")
                statement.execute("ALTER TABLE deleted_draft DROP COLUMN deletion_kind")
                listOf(
                    "prefill_state",
                    "brand_auto_prefilled",
                    "suggested_name",
                    "suggested_options",
                    "candidate_contact_ids",
                    "contact_initial_name",
                    "contact_initial_hash",
                ).forEach { column ->
                    statement.execute("ALTER TABLE local_call_match DROP COLUMN $column")
                }
                // 那個版本佇列表還叫 mutation（票 #112 之後才改名），先倒回去再跑正式遷移。
                statement.execute("DROP TABLE IF EXISTS legacy_write")
                statement.execute(com.toptomcruise.missy.v2.data.LEGACY_MUTATION_TABLE_SQL)
                statement.execute("PRAGMA user_version = 1")
            }
        }
    }

    /** 那個帳號登回來、用正式開檔方式打開：due_reminder 讀寫得到，原本的資料也還在。 */
    private fun assertMigrated(name: String, recordingId: String) {
        val driver = AndroidSqliteDriver(MissyDatabase.Schema, context, name)
        try {
            val database = MissyDatabase(driver)
            database.vaultQueries.insertDueReminder(
                todo_id = "todo_after",
                due_date = "2025-12-20",
                state = "PENDING",
                updated_at = 0,
            )
            assertEquals(
                "due_reminder 要讀寫得到（只寫版本號不升級的話這張表不存在）",
                listOf("todo_after"),
                database.vaultQueries.selectDueReminders().executeAsList().map { it.todo_id },
            )
            assertEquals(
                "原本的資料不能因為升級不見",
                listOf(recordingId),
                database.vaultQueries.selectAllRecordingSessions().executeAsList().map { it.recording_id },
            )
        } finally {
            driver.close()
        }
    }

    /**
     * 清理打開別的帳號的舊版資料庫：照正式步驟升完再清；之後那個帳號登回來一切正常。
     * 沒有主人的舊版 `missy.db` 走同一條路。
     */
    @Test
    fun 清理打開舊版資料庫時會照正式步驟升級不會只寫版本號() {
        val dbDir = context.getDatabasePath("x").parentFile!!
        seedVersion1("old_v1.db", "rec_owned_old")
        seedVersion1("missy.db", "rec_ownerless_old")

        val prefs = context.getSharedPreferences("missy_accounts_cleanup_migration", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("db:ws_old", "old_v1.db").commit()

        val app = AppContainer(
            context = context,
            session = TestSession(null),
            accountFiles = AccountDatabases(prefs, dbDir, ::legacyWorkspaceOf),
            scheduleFlush = {},
            wakeSync = {},
            clock = appClock,
            zone = { appZone },
            surfaceOwnership = SurfaceOwnership(surfacePrefs),
        )
        try {
            app.accounts.cleanupExpired(clock.nowMs())
        } finally {
            runBlocking { app.scope.coroutineContext[kotlinx.coroutines.Job]?.cancel() }
        }

        assertMigrated("old_v1.db", "rec_owned_old")
        assertMigrated("missy.db", "rec_ownerless_old")
    }
}
