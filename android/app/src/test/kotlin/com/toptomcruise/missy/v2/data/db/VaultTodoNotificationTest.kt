package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.account.TestDatabaseDirs
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Properties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 待辦寫入後的通知只在最外層交易 commit 之後才發：DraftEditor 的 adopt／resolveCloudOnly／discard
 * 會在自己的交易裡呼叫 [Vault.saveTodo]，背景提醒重算若在 commit 前被叫醒，只讀得到舊期限，
 * 之後也不會再算一次。這裡用另一個執行緒讀同一個資料庫檔，模擬那一次重算。
 */
class VaultTodoNotificationTest {
    private val taipei = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock(Instant.parse("2026-12-13T22:00:00Z").toEpochMilli())

    @Test
    fun `外部交易裡的待辦寫入_背景提醒重算讀到的是commit後的新期限`() {
        Class.forName("org.sqlite.JDBC")
        val dir = TestDatabaseDirs.newDir("vault-notify-")
        val file = File(dir, "tx.db")
        val props = Properties().apply { setProperty("busy_timeout", "5000") }
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}?busy_timeout=10000", props)
        try {
            MissyDatabase.Schema.create(driver).value
            val vault = Vault(MissyDatabase(driver), clock, { taipei })
            val oldCard = todoCard {
                workspaceId = "ws_test"
                todoId = "todo_tx"
                draftId = "draft_tx"
                text = "測試交易可見性"
                state = TodoState.TODO_STATE_ADDED
                revision = 3
                due = todoDue {
                    state = TodoDueState.TODO_DUE_STATE_FIXED
                    dueDate = "2025-12-18"
                }
            }
            vault.saveTodo(oldCard)

            val newCard = oldCard.toBuilder()
                .setRevision(4)
                .setDue(todoDue { state = TodoDueState.TODO_DUE_STATE_FIXED; dueDate = "2025-12-19" })
                .build()

            // 通知的接收端就是 AccountData.requestReminderReschedule()：那一次重算換到 IO 執行緒讀 Vault，
            // 通知發出的那一刻就把讀到的期限記下來（讀完才讓寫入那一邊繼續，兩邊的順序才固定）。
            val seenByIo = AtomicReference<String?>()
            val ioDone = CountDownLatch(1)
            val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            vault.todosChangedListener = {
                ioScope.launch {
                    seenByIo.set(
                        vault.allTodos().firstOrNull { it.todoId == "todo_tx" }
                            ?.let { DueReminder.dueDateOf(it, taipei)?.toString() },
                    )
                    ioDone.countDown()
                }
                assertTrue(ioDone.await(3, TimeUnit.SECONDS), "背景提醒重算沒有被叫醒")
            }

            // DraftEditor 的 adopt／resolveCloudOnly／discard：在外層交易裡呼叫 Vault.saveTodo。
            vault.transaction { vault.saveTodo(newCard) }
            ioScope.cancel()

            assertEquals("2025-12-19", seenByIo.get(), "背景提醒重算必須讀到 commit 後的新期限")
        } finally {
            driver.close()
            TestDatabaseDirs.release(dir)
        }
    }
}
