package com.toptomcruise.missy.v2.data.domain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class HomeDraftFeedTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = ZonedDateTime.of(2026, 12, 13, 13, 50, 0, 0, zone).toInstant().toEpochMilli()

    private fun draft(
        id: String,
        startedAtMs: Long,
        read: Boolean = false,
        pending: Int = 0,
        todos: Int = 0,
        letters: Int = 0,
        snoozedUntilMs: Long? = null,
    ) = HomeDraft(
        draftId = id,
        recordingId = "rec_$id",
        startedAtMs = startedAtMs,
        conclusion = "結論 $id",
        pendingOpen = pending,
        todoOpen = todos,
        letterCount = letters,
        read = read,
        snoozedUntilMs = snoozedUntilMs,
    )

    @Test
    fun handledNeedsReadAndNoOpenQuestionOrUndecidedTodo() {
        assertFalse(HomeDraftRules.handled(draft("a", now, read = false, pending = 0, todos = 0)))
        assertFalse(HomeDraftRules.handled(draft("b", now, read = true, pending = 1, todos = 0)))
        assertFalse(HomeDraftRules.handled(draft("c", now, read = true, pending = 0, todos = 2)))
        // 信稿不擋處理完，這一版還不能寄。
        assertTrue(HomeDraftRules.handled(draft("d", now, read = true, pending = 0, todos = 0, letters = 3)))
    }

    @Test
    fun bucketsPutEveryDraftExactlyOnce() {
        val earlier = now - 2L * 24 * 60 * 60_000
        val drafts = listOf(
            draft("active", now, read = true, pending = 1, letters = 1),
            draft("snoozed", now - 60_000, snoozedUntilMs = now + 60_000),
            draft("today-done", now - 120_000, read = true, letters = 2),
            draft("earlier-done", earlier, read = true),
            draft("expired-snooze", now - 180_000, snoozedUntilMs = now - 1),
        )
        val buckets = HomeDraftRules.buckets(drafts, now, zone)
        assertEquals(listOf("active", "expired-snooze"), buckets.active.map { it.draftId })
        assertEquals(listOf("snoozed"), buckets.snoozed.map { it.draftId })
        assertEquals(listOf("today-done"), buckets.handledToday.map { it.draftId })
        assertEquals(listOf("earlier-done"), buckets.handledEarlier.map { it.draftId })
        assertEquals(5, buckets.allDraftIds.size)
        assertEquals(drafts.map { it.draftId }.toSet(), buckets.allDraftIds.toSet())
    }

    @Test
    fun handledWinsOverSnoozeSoItStillHasAReceipt() {
        val buckets = HomeDraftRules.buckets(
            listOf(draft("done", now, read = true, snoozedUntilMs = now + 60_000)),
            now,
            zone,
        )
        assertTrue(buckets.snoozed.isEmpty())
        assertEquals(listOf("done"), buckets.handledToday.map { it.draftId })
    }

    @Test
    fun newDraftComesFirst() {
        val buckets = HomeDraftRules.buckets(
            listOf(draft("old", now - 60_000), draft("new", now)),
            now,
            zone,
        )
        assertEquals(listOf("new", "old"), buckets.active.map { it.draftId })
    }

    @Test
    fun snoozeBeforeFivePmReturnsTodayAtFive() {
        val before = ZonedDateTime.of(2026, 12, 13, 13, 50, 0, 0, zone).toInstant().toEpochMilli()
        val wake = HomeDraftRules.snoozeUntilMs(before, zone)
        assertEquals(ZonedDateTime.of(2026, 12, 13, 17, 0, 0, 0, zone).toInstant().toEpochMilli(), wake)
    }

    @Test
    fun snoozeAtOrAfterFivePmReturnsTomorrowNine() {
        val at = ZonedDateTime.of(2026, 12, 13, 17, 0, 0, 0, zone).toInstant().toEpochMilli()
        val wake = HomeDraftRules.snoozeUntilMs(at, zone)
        assertEquals(ZonedDateTime.of(2026, 12, 14, 9, 0, 0, 0, zone).toInstant().toEpochMilli(), wake)
    }
}
