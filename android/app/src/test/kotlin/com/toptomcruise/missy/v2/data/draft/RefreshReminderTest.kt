package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.todoAction
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.ReceiptStatus
import com.toptomcruise.missy.v2.TodoAction
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.db.MissyDatabase
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.net.ProtoJson
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import com.toptomcruise.missy.v2.data.time.Clock
import com.toptomcruise.missy.v2.todoCard
import com.toptomcruise.missy.v2.todoDue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 主線補拉的「讀、決定、寫在同一個交易」遇上提醒：補拉存檔前後的使用者動作不能讓卡與鬧鐘分家。
 * 四列對應 merge-18b 新增情境；時間固定在 Asia/Taipei 的 07:30。
 */
class RefreshReminderTest {
    private val clock = HookClock()
    private val vault = testVault(clock, ZONE)
    private val api = TodoCloud()
    private val editor = DraftEditor(vault, api, clock, {}, timezone = { "Asia/Taipei" }) { "cm_race_${counter++}" }
    private val notifier = RecordingNotifier()
    private val alarms = RecordingAlarms()
    private var counter = 0

    @Test
    fun `補拉存檔前按完成：卡片完成，不響，只送一次`(): Unit = runBlocking {
        val due = LocalDate.of(2026, 12, 14)
        clock.now = at(due, LocalTime.of(6, 30))
        seed(due)
        editor.markRefreshNeeded(DRAFT_ID)
        clock.beforeNextRead = {
            editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_COMPLETE)
        }
        assertTrue(editor.refreshIfMarkedAndIdle(DRAFT_ID))
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(TODO_ID)!!.state)
        assertEquals(1, vault.legacyWrites().count { it.entityId == TODO_ID })

        clock.now = at(due, LocalTime.of(7, 30))
        coordinator(vault).run()
        assertEquals(emptyList<String>(), notifier.delivered, "完成的卡不能響")

        // COMPLETE 的 4 秒窗過了才送；送達後 Worker 的補拉不能再把卡翻回未完成。
        clock.now += UndoWindow.WINDOW_MS
        val result = sender().drain()
        assertEquals(1, result.sent)
        assertEquals(1, api.receivedIds.size)
        assertEquals(TodoState.TODO_STATE_DONE, vault.todo(TODO_ID)!!.state)
        assertTrue(vault.legacyWrites().isEmpty())
        // 送達後 Worker 補拉也不能把已完成的卡翻回來，所以再跑一次鬧鐘仍不響。
        clock.now += 1_000
        coordinator(vault).run()
        assertEquals(emptyList<String>(), notifier.delivered, "送達後補拉不能讓完成的卡再響")
    }

    @Test
    fun `補拉存檔前改期限：使用者的修改留著，鬧鐘先照舊卡再照新期限`(): Unit = runBlocking {
        val due = LocalDate.of(2026, 12, 14)
        val next = LocalDate.of(2026, 12, 15)
        clock.now = at(due, LocalTime.of(6, 30))
        seed(due)
        editor.markRefreshNeeded(DRAFT_ID)
        clock.beforeNextRead = {
            editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = next.toString())
        }
        assertTrue(editor.refreshIfMarkedAndIdle(DRAFT_ID))
        assertEquals(due.toString(), vault.todo(TODO_ID)!!.due.dueDate)
        assertEquals(1, vault.legacyWrites().count { it.entityId == TODO_ID })
        assertTrue(editor.needsRefresh(DRAFT_ID))

        // 回線前：鬧鐘只能照手機留下來的舊卡。
        clock.now = at(due, LocalTime.of(7, 30))
        coordinator(vault).run()
        assertEquals(listOf(TODO_ID), notifier.delivered)

        // 送出回覆後雲端才改期限；舊日期已響過，新日期要重新排。
        clock.now += 5_000
        assertEquals(1, sender().drain().sent)
        assertEquals(next.toString(), vault.todo(TODO_ID)!!.due.dueDate)
        clock.now = at(next, LocalTime.of(7, 30))
        coordinator(vault).run()
        assertEquals(listOf(TODO_ID, TODO_ID), notifier.delivered)
    }

    @Test
    fun `雲端漏給有修改沒送完的待辦：卡和鬧鐘都留著`(): Unit = runBlocking {
        val due = LocalDate.of(2026, 12, 14)
        clock.now = at(due, LocalTime.of(6, 30))
        seed(due)
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "2026-12-15")
        editor.markRefreshNeeded(DRAFT_ID)
        api.draft = Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId(DRAFT_ID)
            .setRecordingId("rec_race")
            .setRevision(1)
            .build()

        editor.refresh(DRAFT_ID)

        assertNotNull(vault.todo(TODO_ID), "雲端漏給還有修改的卡，卡不能消失")
        assertEquals(due.toString(), vault.todo(TODO_ID)!!.due.dueDate)
        assertTrue(vault.dueReminders().any { it.todoId == TODO_ID && it.dueDate == due.toString() })
        assertTrue(editor.needsRefresh(DRAFT_ID))

        clock.now = at(due, LocalTime.of(7, 30))
        coordinator(vault).run()
        assertEquals(listOf(TODO_ID), notifier.delivered)
    }

    @Test
    fun `網路拉到一半被關掉：重開 Worker 補到新期限才響`(): Unit = runBlocking {
        val old = LocalDate.of(2026, 12, 14)
        val next = LocalDate.of(2026, 12, 15)
        clock.now = at(old, LocalTime.of(6, 30))
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val firstVault = Vault(MissyDatabase(driver), clock, { ZONE })
        firstVault.saveDraft(draft(old))
        val firstEditor = DraftEditor(firstVault, api, clock, {})
        firstEditor.markRefreshNeeded(DRAFT_ID)
        api.failNextGet = true
        assertThrows(IOException::class.java) { runBlocking { firstEditor.refresh(DRAFT_ID) } }
        assertEquals("1", firstVault.setting("draft_needs_refresh:$DRAFT_ID"), "GET 途中被關掉，記號要留著")

        // 重開 App：新的 Vault／Editor 讀同一個資料庫，Worker 照記號補拉。
        val reopenedVault = Vault(MissyDatabase(driver), clock, { ZONE })
        val reopened = DraftEditor(reopenedVault, api, clock, {})
        api.draft = draft(next)
        assertTrue(reopened.refreshPendingDrafts())
        assertEquals(next.toString(), reopenedVault.todo(TODO_ID)!!.due.dueDate)

        clock.now = at(old, LocalTime.of(7, 30))
        coordinator(reopenedVault).run()
        assertEquals(emptyList<String>(), notifier.delivered, "舊期限已取消，不能補響")
        clock.now = at(next, LocalTime.of(7, 30))
        coordinator(reopenedVault).run()
        assertEquals(listOf(TODO_ID), notifier.delivered)
    }

    @Test
    fun `補拉存檔失敗：卡片與提醒資格一起回滾，記號留著`(): Unit = runBlocking {
        val old = LocalDate.of(2026, 12, 14)
        val next = LocalDate.of(2026, 12, 15)
        clock.now = at(old, LocalTime.of(6, 30))
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        MissyDatabase.Schema.create(driver).value
        val store = Vault(MissyDatabase(driver), clock, { ZONE })
        val localEditor = DraftEditor(store, api, clock, {})
        store.saveDraft(draft(old))
        api.draft = draft(next)
        localEditor.markRefreshNeeded(DRAFT_ID)
        driver.execute(
            null,
            "CREATE TRIGGER fail_due BEFORE INSERT ON due_reminder " +
                "BEGIN SELECT RAISE(ABORT, 'boom'); END;",
            0,
        )

        assertThrows(Exception::class.java) { runBlocking { localEditor.refresh(DRAFT_ID) } }

        assertEquals(old.toString(), store.todo(TODO_ID)!!.due.dueDate, "卡片要跟提醒資格一起回滾")
        assertEquals(listOf(old.toString()), store.dueReminders().map { it.dueDate })
        assertEquals("1", store.setting("draft_needs_refresh:$DRAFT_ID"), "存檔失敗，記號要留著")

        driver.execute(null, "DROP TRIGGER fail_due", 0)
        assertTrue(localEditor.refreshIfNeeded(DRAFT_ID))
        assertEquals(next.toString(), store.todo(TODO_ID)!!.due.dueDate)
        assertEquals(listOf(next.toString()), store.dueReminders().map { it.dueDate })
    }

    private fun seed(due: LocalDate) {
        vault.saveDraft(draft(due))
        api.draft = draft(due)
    }

    private fun draft(due: LocalDate): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(DRAFT_ID)
        .setRecordingId("rec_race")
        .setRevision(1)
        .addTodos(
            todoCard {
                workspaceId = "ws_test"
                draftId = DRAFT_ID
                todoId = TODO_ID
                text = "整理欄位"
                state = TodoState.TODO_STATE_ADDED
                revision = 1
                this.due = todoDue {
                    state = TodoDueState.TODO_DUE_STATE_FIXED
                    source = TodoDueSource.TODO_DUE_SOURCE_AGENT
                    dueDate = due.toString()
                }
            },
        )
        .build()

    private fun sender() = LegacyWriteDrain(
        vault = vault,
        api = api,
        clock = clock,
        onReceipt = editor::applyReceipt,
        onRejected = editor::onMutationRejected,
        onUnknown = editor::onUnknown,
    )

    private fun coordinator(store: Vault) = DueReminderCoordinator(
        vault = store,
        notifier = notifier,
        alarms = alarms,
        clock = clock
,
        zone = { ZONE },
        notificationsAllowed = { true },
    )

    private fun at(date: LocalDate, time: LocalTime): Long =
        ZonedDateTime.of(date, time, ZONE).toInstant().toEpochMilli()

    /** 在補拉存檔讀時鐘的那一刻插入使用者動作；只觸發一次。 */
    private class HookClock(var now: Long = 0) : Clock {
        var beforeNextRead: (() -> Unit)? = null

        override fun nowMs(): Long {
            val once = beforeNextRead
            beforeNextRead = null
            once?.invoke()
            return now
        }
    }

    private class RecordingNotifier : DueReminderNotifier {
        val delivered = mutableListOf<String>()
        override fun notify(item: DueReminderItem) {
            delivered += item.todoId
        }

        override fun cancel(todoId: String, dueDate: String) = Unit
    }

    private class RecordingAlarms : DueReminderAlarms {
        var scheduled: Long? = null
        override fun scheduleAt(epochMs: Long) {
            scheduled = epochMs
        }

        override fun cancel() {
            scheduled = null
        }
    }

    /** FakeCloudApi 不會把待辦動作寫回草稿；補拉要看到真的雲端結果，所以在測試端補上。 */
    private class TodoCloud(private val base: FakeCloudApi = FakeCloudApi()) : CloudApi by base {
        var failNextGet = false
        var draft: Draft?
            get() = base.draft
            set(value) { base.draft = value }
        val receivedIds: List<String> get() = base.receivedIds

        override suspend fun getDraft(draftId: String): Draft {
            if (failNextGet) {
                failNextGet = false
                throw IOException("拉到一半被關掉")
            }
            return base.getDraft(draftId)
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt {
            val receipt = base.sendMutation(mutation)
            if (receipt.status == ReceiptStatus.RECEIPT_STATUS_APPLIED && mutation.route == MutationRoute.TODO_ACTION) {
                applyTodo(mutation, receipt)
            }
            return receipt
        }

        private fun applyTodo(mutation: PendingMutation, receipt: Receipt) {
            val current = base.draft ?: return
            val index = current.todosList.indexOfFirst { it.todoId == mutation.entityId }
            if (index < 0) return
            val action = TodoAction.newBuilder().also { ProtoJson.parseInto(mutation.bodyJson, it) }.build()
            val card = current.getTodos(index).toBuilder().apply {
                when (action.kind) {
                    TodoActionKind.TODO_ACTION_KIND_COMPLETE -> {
                        state = TodoState.TODO_STATE_DONE
                        clearSnoozedUntil()
                    }
                    TodoActionKind.TODO_ACTION_KIND_SNOOZE -> {
                        state = TodoState.TODO_STATE_SNOOZED
                        if (action.hasSnoozeUntil()) {
                            snoozedUntil = action.snoozeUntil
                        }
                    }
                    TodoActionKind.TODO_ACTION_KIND_ADD -> {
                        state = TodoState.TODO_STATE_ADDED
                        clearSnoozedUntil()
                    }
                    TodoActionKind.TODO_ACTION_KIND_REMOVE -> state = TodoState.TODO_STATE_DISMISSED
                    TodoActionKind.TODO_ACTION_KIND_REPLY -> {
                        due = due.toBuilder()
                            .setState(TodoDueState.TODO_DUE_STATE_FIXED)
                            .setSource(TodoDueSource.TODO_DUE_SOURCE_AGENT_FROM_USER_REPLY)
                            .setDueDate(action.replyText)
                            .build()
                        clearSnoozedUntil()
                    }
                    else -> return
                }
                revision = receipt.revision
            }.build()
            base.draft = current.toBuilder().setTodos(index, card).build()
        }
    }

    private companion object {
        const val DRAFT_ID = "draft_race"
        const val TODO_ID = "t_race"
        val ZONE: ZoneId = ZoneId.of("Asia/Taipei")
    }
}
