package com.toptomcruise.missy.v2.data.account

import android.os.Looper
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.testFileDriver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.time.ZoneId
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 檔案型測試資料庫的排隊方式要跟手機的 AndroidSqliteDriver 一樣（票 #469）：
 * 整個庫共用一條連線，借出去就鎖住、還回來才放行。
 * 舊寫法每個執行緒各開一條 JdbcSqliteDriver 連線，兩條 DEFERRED 交易同時讀再升級寫時
 * 會繞過 busy_timeout 直接丟 SQLITE_BUSY。
 */
class AccountFileDatabaseThreadsTest : AccountSwitchTestBase() {
    @Test
    fun 檔案型資料庫別的執行緒交易要排隊_不會撞出SQLITE_BUSY() {
        val database = database("queue.db")
        val vault = Vault(database, clock) { ZoneId.of("Asia/Taipei") }
        val firstInside = CountDownLatch(1)
        val release = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()

        val first = thread {
            runCatching {
                database.transaction {
                    vault.setSetting("first", "1")
                    firstInside.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    rollback()
                }
            }.onFailure(errors::add)
        }
        assertTrue(firstInside.await(5, TimeUnit.SECONDS))

        val second = thread {
            runCatching {
                database.transaction {
                    vault.setSetting("second", "2")
                }
            }.onFailure(errors::add)
        }
        second.join(500)
        val secondWasStillWaiting = second.isAlive
        release.countDown()
        first.join(15_000)
        second.join(15_000)

        assertTrue("背景執行緒不應出現資料庫錯誤：$errors", errors.isEmpty())
        assertTrue("第一條交易還沒結束，第二條要排隊", secondWasStillWaiting)
        assertNull("第一條回滾", vault.setting("first"))
        assertEquals("第二條不能跟著第一條一起被回滾", "2", vault.setting("second"))
    }

    @Test
    fun 檔案型資料庫多執行緒同時讀後寫不出現SQLITE_BUSY() {
        val database = database("concurrent.db")
        val vault = Vault(database, clock) { ZoneId.of("Asia/Taipei") }
        vault.setSetting("counter", "0")
        val threads = 4
        val perThread = 25
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()

        val workers = (0 until threads).map { id ->
            thread(name = "db-worker-$id") {
                ready.countDown()
                go.await(5, TimeUnit.SECONDS)
                repeat(perThread) {
                    runCatching {
                        database.transaction {
                            val current = vault.setting("counter")?.toInt() ?: 0
                            vault.setSetting("counter", (current + 1).toString())
                        }
                    }.onFailure(errors::add)
                }
            }
        }
        assertTrue(ready.await(5, TimeUnit.SECONDS))
        go.countDown()
        workers.forEach { it.join(30_000) }

        assertTrue("不應出現 SQLITE_BUSY 或其他錯誤：${errors.take(3)}", errors.isEmpty())
        assertEquals((threads * perThread).toString(), vault.setting("counter"))
    }

    @Test
    fun 檔案型資料庫背景寫入關閉重開後讀得到_吞掉的例外也會冒出() {
        val file = File(databaseDir, "reopen.db")
        val first = testFileDriver(file)
        try {
            MissyDatabase.Schema.create(first).value
            val vault = Vault(MissyDatabase(first), clock) { ZoneId.of("Asia/Taipei") }
            thread { vault.setSetting("saved", "yes") }.join(5_000)
            thread { runCatching { first.execute(null, "DELETE FROM no_such_table", 0) } }.join(5_000)
            val failure = assertThrows(AssertionError::class.java) { shadowOf(Looper.getMainLooper()).idle() }
            assertTrue(failure.message, failure.message.orEmpty().contains("no_such_table"))
        } finally {
            first.close()
        }

        val second = testFileDriver(file)
        try {
            val vault = Vault(MissyDatabase(second), clock) { ZoneId.of("Asia/Taipei") }
            assertEquals("yes", vault.setting("saved"))
        } finally {
            second.close()
        }
    }

    @Test
    fun 檔案型資料庫背景交易進行中呼叫close會等做完不會抽走stmt() {
        val file = File(databaseDir, "close-wait.db")
        val driver = testFileDriver(file)
        MissyDatabase.Schema.create(driver).value
        val database = MissyDatabase(driver)
        val vault = Vault(database, clock) { ZoneId.of("Asia/Taipei") }
        val inside = CountDownLatch(1)
        val errors = ConcurrentLinkedQueue<Throwable>()

        val writer = thread {
            runCatching {
                database.transaction {
                    inside.countDown()
                    Thread.sleep(300)
                    vault.setSetting("committed", "before-close")
                }
            }.onFailure(errors::add)
        }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        driver.close()
        writer.join(10_000)

        assertTrue("close 不應把進行中的交易抽走：$errors", errors.isEmpty())
        val reopened = testFileDriver(file)
        try {
            val reopenedVault = Vault(MissyDatabase(reopened), clock) { ZoneId.of("Asia/Taipei") }
            assertEquals("before-close", reopenedVault.setting("committed"))
        } finally {
            reopened.close()
        }
    }

    @Test
    fun 背景開庫後同一條背景執行緒吞掉SQL錯誤仍須報到主線() {
        val file = File(databaseDir, "background.db")
        val worker = java.util.concurrent.FutureTask {
            testFileDriver(file).use { driver ->
                runCatching { driver.execute(null, "DELETE FROM no_such_table", 0) }.exceptionOrNull()
            }
        }
        thread { worker.run() }
        assertTrue(worker.get(10, TimeUnit.SECONDS) is java.sql.SQLException)
        val failure = assertThrows(AssertionError::class.java) { shadowOf(Looper.getMainLooper()).idle() }
        assertTrue(failure.cause is java.sql.SQLException)
    }
}
