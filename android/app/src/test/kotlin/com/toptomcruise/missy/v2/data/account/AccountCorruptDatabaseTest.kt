package com.toptomcruise.missy.v2.data.account

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.toptomcruise.missy.v2.data.AppContainer
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Recording_segment
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.platform.SurfaceOwnership
import com.toptomcruise.missy.v2.data.upload.ProcessingCoordinator
import com.toptomcruise.missy.v2.data.upload.RetentionCleanup
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.io.RandomAccessFile
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * 讀不懂的資料庫檔：清理與判舊檔主人時都不能刪、不能重建。
 * 一律用正式路徑（[AndroidSqliteDriver]、framework 的 openDatabase）與可寫入的壞檔；
 * 系統預設的錯誤處理器遇到壞檔會把檔刪掉重建，那是別人帳號的資料。
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = TestWorkApp::class)
class AccountCorruptDatabaseTest : AccountSwitchTestBase() {
    private val fortyDays: Long = 40L * 24 * 60 * 60 * 1000

    /** 正式路徑開檔（[AndroidSqliteDriver]），跟 AppContainer 的預設值一樣。 */
    private fun realDatabase(name: String): OpenedDatabase {
        val driver = AndroidSqliteDriver(MissyDatabase.Schema, context, name)
        return OpenedDatabase(MissyDatabase(driver)) { driver.close() }
    }

    /** 真的資料庫、真的資料：一場 40 天前（已滿保留期）的錄音，一段逐字稿。 */
    private fun seedExpired(name: String, recordingId: String): File {
        val opened = realDatabase(name)
        val vault = Vault(opened.database, clock)
        val audio = File(context.filesDir, "recordings/$recordingId/00000.wav").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(16))
        }
        val started = clock.nowMs() - fortyDays
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_old",
                device_id = "device_test",
                meeting_id = "",
                brand_id = "brand_1",
                started_at = started,
                ended_at = started + 60_000,
                duration_ms = 60_000,
                segment_count = 1,
                consent_version = 3,
                audio_expires_at = Retention.audioExpiresAt(started),
                transcript_expires_at = Retention.transcriptExpiresAt(started),
                interrupted_at = null,
            ),
        )
        vault.saveSegment(
            Recording_segment(
                recording_id = recordingId,
                idx = 0,
                start_ms = 0,
                end_ms = 60_000,
                file_path = audio.absolutePath,
                local_digest = "sha256:$recordingId",
                state = ProcessingCoordinator.PHASE_TRANSCRIBED,
                attempts = 1,
                failure = null,
                transcribed_at = started,
                audio_removed = 0,
            ),
        )
        vault.appendTranscriptLine(recordingId, 0, 0, "講者 1", 0, 1_000, "四十天前的那一段")
        opened.close()
        return audio
    }

    /** 檔頭就壞掉：不是 SQLite 檔（SQLITE_NOTADB，系統預設處理器會直接刪檔）。 */
    private fun breakHeader(file: File) {
        RandomAccessFile(file, "rw").use { raf ->
            raf.seek(0)
            raf.write(ByteArray(16) { 0x7F })
        }
    }

    /**
     * 檔頭正常、裝 recording_session 的那一頁壞掉：開檔會過，讀到那一頁才發現。
     * 頁碼從 sqlite_master 問出來，不是猜的。
     */
    private fun breakSessionsPage(file: File) {
        val page = sessionRootPage(file)
        // 頁大小記在檔頭第 16～17 bytes（big-endian；值 1 代表 65536）。
        val header = file.readBytes()
        val raw = ((header[16].toInt() and 0xFF) shl 8) or (header[17].toInt() and 0xFF)
        val pageSize = if (raw == 1) 65536L else raw.toLong()
        assertTrue("測試前提：recording_session 不能跟 schema 同一頁（page=$page）", page > 1)

        RandomAccessFile(file, "rw").use { raf ->
            raf.seek((page - 1) * pageSize)
            raf.write(ByteArray(pageSize.toInt()) { 0x5A })
        }
    }

    private fun sessionRootPage(file: File): Long {
        Class.forName("org.sqlite.JDBC")
        DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT rootpage FROM sqlite_master WHERE name = 'recording_session'").use { rows ->
                    assertTrue("測試前提：找得到 recording_session", rows.next())
                    return rows.getLong(1)
                }
            }
        }
    }

    /** 壞檔真的壞到讀不出來（不然這條測試等於沒驗）：quick_check 要報出問題。 */
    private fun assertCorrupt(file: File) {
        assertTrue("測試前提：$file 要在", file.isFile)
        val reported = mutableListOf<String>()
        try {
            Class.forName("org.sqlite.JDBC")
            DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").use { connection ->
                connection.createStatement().use { statement ->
                    statement.executeQuery("PRAGMA quick_check").use { rows ->
                        while (rows.next()) reported += rows.getString(1)
                    }
                }
            }
        } catch (error: Exception) {
            reported += "無法讀取：${error.message}"
        }
        assertTrue("測試前提：$file 要壞掉（quick_check：$reported）", reported.any { it.contains("***") || it.startsWith("無法讀取") })
    }

    private fun bytesOf(file: File): ByteArray = file.readBytes()

    /**
     * 清理：壞檔一個位元組都不能動（不能被刪掉重建成空的），其他帳號照清。
     * 走正式 `AndroidSqliteDriver`：預設的 onCorruption 會把壞檔刪掉。
     */
    @Test
    fun 清理遇到壞檔一個位元組都不動其他帳號照清() {
        val dbDir = context.getDatabasePath("x").parentFile!!
        val fineAudio = seedExpired("fine.db", "rec_fine")
        val healthy = File(dbDir, "fine.db")

        val brokenHeader = File(dbDir, "broken_header.db").apply {
            healthy.copyTo(this, overwrite = true)
            breakHeader(this)
        }
        val brokenMiddle = File(dbDir, "broken_middle.db").apply {
            healthy.copyTo(this, overwrite = true)
            breakSessionsPage(this)
        }
        assertCorrupt(brokenHeader)
        assertCorrupt(brokenMiddle)
        val headerBefore = bytesOf(brokenHeader)
        val middleBefore = bytesOf(brokenMiddle)

        val prefs = context.getSharedPreferences("missy_accounts_corrupt", Context.MODE_PRIVATE)
        prefs.edit()
            .clear()
            .putString("db:ws_old", "fine.db")
            .putString("db:ws_broken_header", "broken_header.db")
            .putString("db:ws_broken_middle", "broken_middle.db")
            .commit()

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

        assertArrayEquals("檔頭壞掉的檔內容不能變（不能被刪掉重建成空資料庫）", headerBefore, bytesOf(brokenHeader))
        assertArrayEquals("中間頁壞掉的檔內容不能變", middleBefore, bytesOf(brokenMiddle))
        assertTrue("檔頭壞掉的檔還在", brokenHeader.isFile)
        assertTrue("中間頁壞掉的檔還在", brokenMiddle.isFile)

        // 其他帳號照清：原音、逐字稿都清掉，清理時間有寫下去。
        assertFalse("滿 40 天的原音要刪", fineAudio.isFile)
        val vault = Vault(realDatabase("fine.db").database, clock)
        assertTrue("滿 40 天的逐字稿要刪", vault.transcriptLines("rec_fine").isEmpty())
        assertEquals("清理時間要寫進資料庫", clock.nowMs().toString(), vault.setting(RetentionCleanup.KEY_LAST_CLEANUP))
    }

    /**
     * 判舊檔主人：壞檔不能被刪，也不能被記成「沒有主人」（那會把原主人的資料關在門外）。
     * 走正式路徑（framework 的 openDatabase，沒有給錯誤處理器時預設會刪檔）。
     */
    @Test
    fun 判舊檔主人時壞檔不動也不會被記成沒有主人() {
        // 先用一份好的確認這條路真的讀得到主人（不然下面「讀不到」等於沒驗）。
        val good = database("missy.db")
        val started = clock.nowMs() - 1_000
        Vault(good, clock).saveSession(
            Recording_session(
                recording_id = "rec_legacy",
                workspace_id = "ws_legacy",
                device_id = "device_test",
                meeting_id = "",
                brand_id = "",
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
        val legacy = File(databaseDir, "missy.db")
        assertEquals("好檔讀得到主人", "ws_legacy", legacyWorkspaceOf(legacy))
        // 每種壞法都從同一份好檔開始（前一輪會把 missy.db 蓋成壞的）。
        val pristine = File(databaseDir, "pristine.db")
        legacy.copyTo(pristine, overwrite = true)

        for ((kind, name) in listOf("header" to "legacy_header.db", "middle" to "legacy_middle.db")) {
            val copy = File(databaseDir, name).apply { pristine.copyTo(this, overwrite = true) }
            if (kind == "header") breakHeader(copy) else breakSessionsPage(copy)
            assertCorrupt(copy)
            val before = bytesOf(copy)

            val files = AccountDatabases(accountPrefs, databaseDir, ::legacyWorkspaceOf)
            copy.copyTo(legacy, overwrite = true)
            files.attributeLegacy(null)

            assertArrayEquals("$kind：壞檔內容不能變（預設的錯誤處理器會刪檔）", before, bytesOf(File(databaseDir, "missy.db")))
            assertEquals(
                "$kind：讀不到不是沒有主人，要記成還不知道",
                "unknown",
                accountPrefs.getString("legacy_owner", null),
            )
            assertNull("$kind：不能配給任何帳號", files.ownerOf("missy.db"))
        }
    }
}
