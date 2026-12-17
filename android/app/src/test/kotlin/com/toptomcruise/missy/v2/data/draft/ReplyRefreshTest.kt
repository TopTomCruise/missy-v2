package com.toptomcruise.missy.v2.data.draft

import com.toptomcruise.missy.v2.data.todoAction
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.Receipt
import com.toptomcruise.missy.v2.TodoActionKind
import com.toptomcruise.missy.v2.TodoDueSource
import com.toptomcruise.missy.v2.TodoDueState
import com.toptomcruise.missy.v2.TodoState
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.ReferenceCloud
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.data.domain.DueReminderItem
import com.toptomcruise.missy.v2.data.net.CloudApi
import com.toptomcruise.missy.v2.data.reminder.DueReminderAlarms
import com.toptomcruise.missy.v2.data.reminder.DueReminderCoordinator
import com.toptomcruise.missy.v2.data.reminder.DueReminderNotifier
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 回覆期限的回執只需要一次補拉；回執成功後 GET 被關掉，佇列那一筆就是記號。
 * 有別的卡已留補拉記號時，送達後仍要把整份稿補到、最後清記號。
 */
class ReplyRefreshTest {
    private val day = LocalDate.of(2026, 12, 14)
    private val next = LocalDate.of(2026, 12, 15)
    private val zone: ZoneId = ZoneId.of("Asia/Taipei")
    private val clock = FixedClock()
    private val cloud = CountingCloud()
    private val vault = testVault(clock, zone)
    private val editor = DraftEditor(vault, cloud, clock, {}, timezone = { "Asia/Taipei" }) { "cm_reply_${counter++}" }
    private var counter = 0

    private fun seed() {
        cloud.reference.todoState = TodoState.TODO_STATE_ADDED
        cloud.reference.todoDueSource = TodoDueSource.TODO_DUE_SOURCE_AGENT
        cloud.reference.todoDueDate = day.toString()
        cloud.reference.replyDueDate = next.toString()
        vault.saveDraft(cloud.reference.serverDraft())
        clock.now = at(day, LocalTime.of(6, 30))
    }

    @Test
    fun `正常回覆期限送達：GET 一次、期限更新、佇列空、沒有記號`(): Unit = runBlocking {
        seed()
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "Friday")

        assertEquals(1, sender().drain().sent)

        assertEquals(1, cloud.getDraftCalls, "回覆成功只需要一次整稿 GET")
        assertEquals(next.toString(), vault.todo(TODO_ID)!!.due.dueDate)
        assertTrue(vault.legacyWrites().isEmpty())
        assertFalse(editor.needsRefresh(DRAFT_ID), "成功後不該留下補拉記號")
    }

    @Test
    fun `送達後 GET 被關掉：重開同 id 重送，期限與鬧鐘照新日期`(): Unit = runBlocking {
        seed()
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "Friday")
        cloud.reference.failGetDraft = true

        sender().drain()

        assertEquals(LegacyWriteStatus.PENDING, vault.legacyWrites().single().status)
        assertEquals(4L, cloud.reference.todoRevision, "雲端只套用一次")
        val oldId = vault.legacyWrites().single().clientMutationId

        // App 重開：換一個 Editor／Sender，同一筆 PENDING 原 id 重送。
        val reopened = DraftEditor(vault, cloud, clock, {})
        val reopenedSender = LegacyWriteDrain(
            vault = vault,
            api = cloud,
            clock = clock,
            onReceipt = reopened::applyReceipt,
            onRejected = reopened::onMutationRejected,
            onUnknown = reopened::onUnknown,
        )
        cloud.reference.failGetDraft = false
        reopenedSender.drain()

        assertTrue(vault.legacyWrite(oldId) == null, "同 id 重送成功後才能刪列")
        assertEquals(next.toString(), vault.todo(TODO_ID)!!.due.dueDate)
        assertEquals(4L, cloud.reference.todoRevision, "重送不能讓雲端再套用一次")
        assertTrue(vault.dueReminders().any { it.dueDate == next.toString() })
        assertFalse(reopened.needsRefresh(DRAFT_ID))

        clock.now = at(next, LocalTime.of(7, 30))
        val notifier = RecordingNotifier()
        DueReminderCoordinator(
            vault = vault,
            notifier = notifier,
            alarms = object : DueReminderAlarms {
                override fun scheduleAt(epochMs: Long) = Unit
                override fun cancel() = Unit
            },
            clock = clock,
            zone = { zone },
            notificationsAllowed = { true },
        ).run()
        assertEquals(listOf(TODO_ID), notifier.delivered)
    }

    @Test
    fun `送達前別張卡已有記號：那張卡仍補到，記號最後清掉`(): Unit = runBlocking {
        seed()
        cloud.otherSubject = "別處改的主旨"
        editor.markRefreshNeeded(DRAFT_ID)
        editor.todoAction(TODO_ID, TodoActionKind.TODO_ACTION_KIND_REPLY, replyText = "Friday")

        assertEquals(1, sender().drain().sent)

        assertEquals(next.toString(), vault.todo(TODO_ID)!!.due.dueDate)
        assertEquals("別處改的主旨", vault.letter(cloud.reference.letterId)!!.subject)
        assertFalse(editor.needsRefresh(DRAFT_ID), "其他卡的補拉完成後要清記號")
        assertTrue(cloud.getDraftCalls >= 2, "回執一次、其他卡再補一次")
    }

    private fun sender() = LegacyWriteDrain(
        vault = vault,
        api = cloud,
        clock = clock,
        onReceipt = editor::applyReceipt,
        onRejected = editor::onMutationRejected,
        onUnknown = editor::onUnknown,
    )

    private fun at(date: LocalDate, time: LocalTime): Long =
        ZonedDateTime.of(date, time, zone).toInstant().toEpochMilli()

    private class RecordingNotifier : DueReminderNotifier {
        val delivered = mutableListOf<String>()
        override fun notify(item: DueReminderItem) {
            delivered += item.todoId
        }

        override fun cancel(todoId: String, dueDate: String) = Unit
    }

    /** 包一層計數與「別張卡已更新」的補拉回應；其餘照 ReferenceCloud。 */
    private class CountingCloud(val reference: ReferenceCloud = ReferenceCloud()) : CloudApi by reference {
        var getDraftCalls = 0
        var otherSubject: String? = null

        override suspend fun getDraft(draftId: String): Draft {
            getDraftCalls++
            val draft = reference.getDraft(draftId)
            return otherSubject?.let { subject ->
                draft.toBuilder()
                    .setLetters(0, draft.getLetters(0).toBuilder().setSubject(subject).build())
                    .build()
            } ?: draft
        }

        override suspend fun sendMutation(mutation: PendingMutation): Receipt = reference.sendMutation(mutation)
    }

    private companion object {
        const val DRAFT_ID = "draft_reference"
        const val TODO_ID = "todo_reference"
    }
}
