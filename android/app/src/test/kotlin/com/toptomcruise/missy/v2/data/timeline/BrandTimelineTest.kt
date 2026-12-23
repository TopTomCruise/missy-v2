package com.toptomcruise.missy.v2.data.timeline

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealNote
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.DealUpdateItem
import com.toptomcruise.missy.v2.DealUpdateSuggestion
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.db.Recording_session
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 票 #396：往來節點的來源、排法與「上次聯絡」。 */
class BrandTimelineTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = ms("2026-12-20T04:00:00Z") // 12月20日 12:00
    private val today = LocalDate.parse("2026-12-20")
    private val clock = FixedClock(now)
    private lateinit var vault: Vault

    @BeforeEach
    fun setUp() {
        vault = testVault(clock)
    }

    @Test
    fun 新的在上_今天在最上面_相隔幾天寫在兩個節點之間() {
        val spine = timelineSpine(
            listOf(item("2026-12-10", 1), item("2026-12-17", 2), item("2026-12-17", 3)),
            today,
        )

        assertEquals(listOf(null, 3L, 2L, 1L), spine.map { it.item?.atMs })
        assertEquals(listOf(3L, null, 7L, null), spine.map { it.gapDaysBelow })
    }

    @Test
    fun 沒有任何往來就沒有今天節點() {
        assertEquals(emptyList<SpineEntry>(), timelineSpine(emptyList(), today))
    }

    @Test
    fun 會議_紀錄_更新狀況都在對的日期_更新狀況帶套用幾項() {
        meeting("rec_1", "2026-12-15T02:00:00Z", transcript = true)
        snapshot(
            notes = listOf(note("note_1", "寄了樣品", "2026-12-18")),
            updates = listOf(update("upd_1", "2026-12-19T23:30:00Z", items = 2)),
        )

        val items = dealTimeline(vault, DEAL, now, zone).sortedByDescending { it.date }

        assertEquals(listOf(TimelineKind.UPDATE, TimelineKind.NOTE, TimelineKind.MEETING), items.map { it.kind })
        // 台北時間已經是 20 日。
        assertEquals(listOf("2026-12-20", "2026-12-18", "2026-12-15"), items.map { it.date.toString() })
        assertEquals(2, items[0].updateCount)
        assertEquals("寄了樣品", items[1].title)
        assertTrue(items[2].hasTranscript)
    }

    @Test
    fun 逐字稿過了三十天_節點還在_不再寫有逐字稿() {
        meeting("rec_old", "2026-11-01T02:00:00Z", transcript = true)

        val items = dealTimeline(vault, DEAL, now, zone)

        assertEquals(listOf("2026-11-01"), items.map { it.date.toString() })
        assertEquals(listOf(false), items.map { it.hasTranscript })
    }

    @Test
    fun 略過的錄音與手動標成私人的不出現() {
        meeting("rec_work", "2026-12-15T02:00:00Z")
        meeting("rec_skipped", "2026-12-16T02:00:00Z")
        meeting("rec_private", "2026-12-17T02:00:00Z")
        vault.callSkips.skip("rec_skipped", now)
        vault.setCallJudgementManualPrivate("rec_private", now)

        assertEquals(listOf("draft_rec_work"), dealTimeline(vault, DEAL, now, zone).map { it.draftId })
    }

    @Test
    fun 判成私人但使用者救回來的通話照列() {
        meeting("rec_rescued", "2026-12-15T02:00:00Z")
        vault.recordCallJudgementIfAbsent("rec_rescued", CallJudgementOutcome.PERSONAL, now)

        assertEquals(listOf("draft_rec_rescued"), dealTimeline(vault, DEAL, now, zone).map { it.draftId })
    }

    @Test
    fun 通話寫對方名字_算通話不算會議() {
        meeting("rec_call", "2026-12-15T02:00:00Z")
        vault.insertCallLabelIfAbsent("rec_call", "IN", "王小明")

        val item = dealTimeline(vault, DEAL, now, zone).single()

        assertEquals(TimelineKind.CALL, item.kind)
        assertEquals("王小明", item.title)
    }

    @Test
    fun 改選到別的商機_節點跟著搬過去() {
        meeting("rec_1", "2026-12-15T02:00:00Z")
        meeting("rec_1", "2026-12-15T02:00:00Z", dealId = "deal_other")

        assertEquals(emptyList<TimelineItem>(), dealTimeline(vault, DEAL, now, zone))
        assertEquals(listOf("draft_rec_1"), dealTimeline(vault, "deal_other", now, zone).map { it.draftId })
    }

    @Test
    fun 換手機沒有錄音_日期用雲端帶的開始時間() {
        vault.saveDraft(draft("rec_cloud", DEAL).toBuilder().setOccurredAt(timestampFromEpochMillis(ms("2026-12-05T02:00:00Z"))).build())

        val item = dealTimeline(vault, DEAL, now, zone).single()

        assertEquals("2026-12-05", item.date.toString())
        assertEquals(false, item.hasTranscript)
    }

    @Test
    fun 上次聯絡取會議與手動紀錄最新的一天_更新狀況不算() {
        meeting("rec_1", "2026-12-10T02:00:00Z")
        vault.saveDeal(deal().toBuilder().setLastNoteOn("2026-12-12").build())
        snapshot(updates = listOf(update("upd_1", "2026-12-19T02:00:00Z", items = 1)))

        assertEquals(mapOf(BRAND to LocalDate.parse("2026-12-12")), brandLastContact(vault, now, zone))
    }

    @Test
    fun 比今天晚的日期不算聯絡過() {
        vault.saveDeal(deal().toBuilder().setLastNoteOn("2026-12-21").build())

        assertEquals(emptyMap<String, LocalDate>(), brandLastContact(vault, now, zone))
    }

    private fun item(date: String, at: Long) = TimelineItem(TimelineKind.NOTE, LocalDate.parse(date), at)

    private fun deal(): Deal = Deal.newBuilder()
        .setWorkspaceId("ws_test").setDealId(DEAL).setBrandId(BRAND).setShortName("五店擴點").setRevision(1)
        .build()

    private fun draft(recordingId: String, dealId: String): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId("draft_$recordingId")
        .setRecordingId(recordingId)
        .setBrandId(BRAND)
        .setDealId(dealId)
        .setRevision(1)
        .build()

    private fun meeting(recordingId: String, startedAt: String, dealId: String = DEAL, transcript: Boolean = false) {
        val started = ms(startedAt)
        vault.saveSession(
            Recording_session(
                recording_id = recordingId,
                workspace_id = "ws_test",
                device_id = "device_test",
                meeting_id = "",
                brand_id = BRAND,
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
        if (transcript) vault.appendTranscriptLine(recordingId, 0, 0, "A", 0, 1_000, "你好")
        vault.saveDraft(draft(recordingId, dealId))
    }

    private fun note(id: String, text: String, date: String): DealNote = DealNote.newBuilder()
        .setNoteId(id).setDealId(DEAL).setText(text).setOccurredOn(date).setRevision(1)
        .setCreatedAt(timestampFromEpochMillis(ms("${date}T01:00:00Z")))
        .build()

    private fun update(id: String, at: String, items: Int): DealUpdateSuggestion = DealUpdateSuggestion.newBuilder()
        .setSuggestionId(id).setDealId(DEAL)
        .setCreatedAt(timestampFromEpochMillis(ms(at)))
        .addAllItems(List(items) { DealUpdateItem.getDefaultInstance() })
        .build()

    private fun snapshot(notes: List<DealNote> = emptyList(), updates: List<DealUpdateSuggestion> = emptyList()) {
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder().setWorkspaceId("ws_test").setDeal(deal())
                .addAllNotes(notes).addAllAppliedUpdates(updates).build(),
        )
    }

    private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private companion object {
        const val DEAL = "deal_wudian"
        const val BRAND = "brand_qinghe"
    }
}
