package com.toptomcruise.missy.v2.data

import android.app.Application
import android.os.Looper
import com.toptomcruise.missy.v2.data.db.Vault
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 共用測試資料庫入口的行為要跟手機一樣（票 #319）。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TestDatabaseThreadsTest {
    @Test
    fun `別的執行緒的交易要排隊_背景吞掉的資料庫例外要讓測試紅`() {
        val database = testDatabase()
        val vault = Vault(database, FixedClock(), { ZoneId.of("Asia/Taipei") })
        val firstInside = CountDownLatch(1)
        val release = CountDownLatch(1)

        val first = thread {
            database.transaction {
                vault.setSetting("first", "1")
                firstInside.countDown()
                release.await(10, TimeUnit.SECONDS)
                rollback()
            }
        }
        assertTrue(firstInside.await(5, TimeUnit.SECONDS))
        val second = thread { database.transaction { vault.setSetting("second", "2") } }
        second.join(500)
        assertTrue("第一條交易還沒結束，第二條要排隊", second.isAlive)
        release.countDown()
        first.join(5_000)
        second.join(5_000)

        assertNull("第一條回滾", vault.setting("first"))
        assertEquals("第二條不能跟著第一條一起被回滾", "2", vault.setting("second"))

        // 正式程式的背景工作常包 runCatching；例外照樣要冒到這條測試上。
        thread { runCatching { database.executeSqlForTest("DELETE FROM no_such_table") } }.join(5_000)
        val failure = assertThrows(AssertionError::class.java) { shadowOf(Looper.getMainLooper()).idle() }
        assertTrue(failure.message, failure.message.orEmpty().contains("no_such_table"))
    }
}
