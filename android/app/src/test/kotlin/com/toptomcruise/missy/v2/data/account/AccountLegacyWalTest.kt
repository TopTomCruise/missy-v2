package com.toptomcruise.missy.v2.data.account

import android.app.Application
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.summary
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * 更新 App 時舊版通常是被系統強制關掉的，會留下還沒併回主檔的 `-wal`。
 * 舊檔要用唯讀方式讀，而且至少要讀得到只存在 `-wal` 裡的最新內容（主人就在那裡）。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class AccountLegacyWalTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val dir: File = java.nio.file.Files.createTempDirectory("missy-accounts-wal").toFile()
    private var writer: JdbcSqliteDriver? = null

    @After
    fun removeDatabase() {
        runCatching { writer?.close() }
        // Windows 上檔案控制代碼晚一點才放掉：先關連線，再重試刪除；真的刪不掉就讓測試紅。
        repeat(40) {
            if (!dir.exists() || dir.deleteRecursively()) return
            Thread.sleep(50)
        }
        org.junit.Assert.fail("暫存資料夾刪不掉：$dir")
    }

    @Test
    fun 舊檔的內容還在wal裡時也讀得到主人與最新的那一筆() {
        Class.forName("org.sqlite.JDBC")
        val file = File(dir, "missy.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        writer = driver
        driver.execute(null, "PRAGMA journal_mode=WAL", 0)
        // 模擬「被系統殺掉」：不要自動併回主檔，最新內容只留在 -wal。
        driver.execute(null, "PRAGMA wal_autocheckpoint=0", 0)
        MissyDatabase.Schema.create(driver).value

        val vault = Vault(MissyDatabase(driver), FixedClock(1_766_000_000_000L))
        vault.saveDraft(
            Draft.newBuilder()
                .setWorkspaceId("ws_jia")
                .setDraftId("draft_only_in_wal")
                .setRecordingId("rec_wal")
                .setRevision(1)
                .setSummary(summary { conclusion = "只存在 -wal 的草稿" })
                .build(),
        )

        val wal = File(file.path + "-wal")
        assertTrue("-wal 應該存在且不是空的", wal.isFile && wal.length() > 0)

        // 唯讀開舊檔：主人要讀得到（那筆 draft 只在 -wal 裡，讀到它就證明讀到 WAL）。
        assertEquals("ws_jia", legacyWorkspaceOf(file))

        // 最新的內容也讀得到（不是只有主檔裡那幾頁）。
        SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            db.rawQuery("SELECT draft_id FROM draft WHERE draft_id = 'draft_only_in_wal'", null).use { cursor ->
                assertTrue("只看主檔會讀不到這一筆", cursor.moveToFirst())
                assertEquals("draft_only_in_wal", cursor.getString(0))
            }
        }
        assertNotNull("檔案還在", file.takeIf { it.isFile })

        // 測完把 WAL 併回主檔再關線（Windows 上 -wal/-shm 沒收掉就刪不掉資料夾）。
        driver.execute(null, "PRAGMA wal_checkpoint(TRUNCATE)", 0)
        driver.close()
        writer = null
    }
}
