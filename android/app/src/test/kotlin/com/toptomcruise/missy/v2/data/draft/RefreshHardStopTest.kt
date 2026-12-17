package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.todoAction
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.DueReminder
import com.toptomcruise.missy.v2.data.net.CloudApi
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine

/**
 * 正式測試：回覆送出、回執已落地、補拉整稿途中程序被關掉，重開後同一筆只生效一次。
 * 資料庫用檔案（重開是同一個檔），雲端用 ReferenceCloud 的冪等回執。
 */
class RefreshHardStopTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val day = LocalDate.parse("2026-12-14")
    private val clock = FixedClock(DueReminder.reminderAtMs(day, zone) - 3_600_000)
    private val cloud = ReferenceCloud().apply {
        todoState = TodoState.TODO_STATE_ADDED
        todoDueDate = day.toString()
        replyDueDate = day.plusDays(1).toString()
    }

    @Test
    fun `重試抓整稿途中程序被關掉重開後同一筆只生效一次`() {
        Class.forName("org.sqlite.JDBC")
        val file = Files.createTempFile("hard-stop", ".db").toFile()
        file.deleteOnExit()
        val url = "jdbc:sqlite:" + file.absolutePath
        var hungOnGetDraft = false
        var firstRunFinished = false
        val hungApi = object : CloudApi by cloud {
            override suspend fun getDraft(draftId: String): Draft = suspendCoroutine { hungOnGetDraft = true }
        }
        val queuedId = JdbcSqliteDriver(url).use { driver ->
            MissyDatabase.Schema.create(driver).value
            val vault = Vault(MissyDatabase(driver), clock, { zone })
            vault.saveDraft(cloud.serverDraft())
            val editor = DraftEditor(vault, hungApi, clock, {})
            val id = editor.todoAction(cloud.todoId, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "tomorrow")!!
            val sender = LegacyWriteDrain(vault, hungApi, clock, editor::applyReceipt, editor::onMutationRejected)
            val job: suspend () -> Unit = {
                sender.drain()
                Unit
            }
            job.startCoroutine(Continuation(EmptyCoroutineContext) { firstRunFinished = true; it.getOrThrow() })

            assertTrue(hungOnGetDraft, "第二次抓整稿要停在半路")
            assertFalse(firstRunFinished, "程序被關掉，第一次不能跑完")
            assertNotNull(vault.receipt(id), "回執要先落地")
            assertEquals(day.toString(), vault.todo(cloud.todoId)!!.due.dueDate, "補拉沒回來，卡片還是舊期限")
            id
        }

        JdbcSqliteDriver(url).use { driver ->
            val vault = Vault(MissyDatabase(driver), clock, { zone })
            val editor = DraftEditor(vault, cloud, clock, {})
            assertEquals(LegacyWriteStatus.PENDING, vault.legacyWrite(queuedId)!!.status, "重開後只有原本那一筆")
            assertEquals(1, cloud.appliedIds.count { it == queuedId }, "關掉前雲端只套用一次")

            val sender = LegacyWriteDrain(vault, cloud, clock, editor::applyReceipt, editor::onMutationRejected)
            val flushed = runBlocking { sender.drain() }
            assertEquals(1, flushed.sent)
            assertEquals(listOf(queuedId, queuedId), cloud.attempts.map { it.clientMutationId }, "同一個 id 重送，不是新的一筆")
            assertEquals(1, cloud.appliedIds.count { it == queuedId }, "重送沒有讓同一筆再生效一次")
            assertEquals(day.plusDays(1).toString(), vault.todo(cloud.todoId)!!.due.dueDate, "重開後補到新期限")
            assertTrue(vault.legacyWrites().isEmpty(), "做完就沒有待決")
            assertFalse(editor.needsRefresh(cloud.draftId))

            // 新期限還沒到的那一天，提醒照新期限排；舊期限不會補響。
            val plan = DueReminder.plan(vault.allTodos(), vault.dueReminders(), DueReminder.reminderAtMs(day, zone), zone)
            assertTrue(plan.fire.isEmpty())
            assertEquals(DueReminder.reminderAtMs(day.plusDays(1), zone), plan.nextAtMs)
        }
    }
}
