package com.toptomcruise.missy.v2.data.deal

import com.toptomcruise.missy.v2.Deal
import com.toptomcruise.missy.v2.DealMeddicEvidence
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.DealSnapshot
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidence
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.LocalSourceRef
import com.toptomcruise.missy.v2.PendingQuestion
import com.toptomcruise.missy.v2.PendingStatus
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.PendingCard
import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.MeddicCell
import com.toptomcruise.missy.v2.data.domain.MeddicState
import com.toptomcruise.missy.v2.data.domain.meddicCells
import com.toptomcruise.missy.v2.data.draft.timestampFromEpochMillis
import com.toptomcruise.missy.v2.data.testVault
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

/** 票 #411：商機的 MEDDIC 來自本機草稿加雲端快照，哪些算、哪些不算。 */
class DealMeddicTest {
    private val zone = ZoneId.of("Asia/Taipei")
    private val now = ms("2026-12-20T04:00:00Z")
    private val clock = FixedClock(now)
    private lateinit var vault: Vault

    @BeforeEach
    fun setUp() {
        vault = testVault(clock)
    }

    private fun cells(dealId: String = DEAL): Map<String, MeddicCell> =
        meddicCells(dealMeddicSources(vault, dealId, zone)).associateBy { it.key }

    @Test
    fun 本機兩場_原話加待查算有依據_帶原話與日期() {
        vault.saveDraft(draft("rec_1", "2026-12-10T02:00:00Z", listOf(evidence("rec_1", "E", excerpt = "總部這邊就能簽"))))
        vault.saveDraft(
            draft("rec_2", "2026-12-15T02:00:00Z", listOf(pendingEvidence("rec_2", "E")))
                .toBuilder().addPending(pending("rec_2", PendingStatus.PENDING_STATUS_OPEN)).build(),
        )

        val cell = cells().getValue("E")

        assertEquals(MeddicState.EVIDENCE, cell.state)
        assertEquals(listOf("2026-12-15", "2026-12-10"), cell.items.map { it.date.toString() })
        assertEquals(listOf("總部這邊就能簽"), cell.items.last().quotes)
    }

    @Test
    fun 補答過的待查是你補的_帶你打的字() {
        val draft = draft("rec_1", "2026-12-10T02:00:00Z", listOf(pendingEvidence("rec_1", "M")))
        val answered = pending("rec_1", PendingStatus.PENDING_STATUS_ANSWERED)
        vault.saveDraft(
            draft.toBuilder().addPending(answered).build(),
            cards = mapOf(answered.pendingId to PendingCard(answered, "省下三成人工核對")),
        )

        val cell = cells().getValue("M")

        assertEquals(MeddicState.MANUAL, cell.state)
        assertEquals("省下三成人工核對", cell.items.single().answer)
    }

    @Test
    fun 換手機只有雲端快照_數字一樣() {
        snapshot(cloud("rec_1", "2026-12-10T02:00:00Z", evidence("rec_1", "E", excerpt = "總部這邊就能簽")))

        val cell = cells().getValue("E")

        assertEquals(MeddicState.EVIDENCE, cell.state)
        assertEquals("2026-12-10", cell.items.single().date.toString())
        assertEquals(listOf("總部這邊就能簽"), cell.items.single().quotes)
    }

    @Test
    fun 這支手機把會議改到別的商機_原商機不再算_新商機算() {
        snapshot(cloud("rec_1", "2026-12-10T02:00:00Z", evidence("rec_1", "E")))
        vault.saveDraft(draft("rec_1", "2026-12-10T02:00:00Z", listOf(evidence("rec_1", "E")), dealId = OTHER))

        assertEquals(MeddicState.GAP, cells(DEAL).getValue("E").state)
        assertEquals(MeddicState.EVIDENCE, cells(OTHER).getValue("E").state)
    }

    @Test
    fun 標成私人的錄音與刪掉的草稿都不算_雲端還帶著也一樣() {
        vault.saveDraft(draft("rec_1", "2026-12-10T02:00:00Z", listOf(evidence("rec_1", "E"))))
        snapshot(cloud("rec_1", "2026-12-10T02:00:00Z", evidence("rec_1", "E")))

        assertTrue(vault.beginPrivateDeletion("draft_rec_1", "token_1", now, now + 4_000))

        assertEquals(MeddicState.GAP, cells().getValue("E").state)
    }

    @Test
    fun 兩邊都有時取版本新的那一份() {
        val local = draft("rec_1", "2026-12-10T02:00:00Z", listOf(pendingEvidence("rec_1", "M")))
            .toBuilder().addPending(pending("rec_1", PendingStatus.PENDING_STATUS_OPEN)).build()
        vault.saveDraft(local)
        // 另一支手機已經補答：快照的那一題版本比較新。
        snapshot(
            cloud("rec_1", "2026-12-10T02:00:00Z", pendingEvidence("rec_1", "M")).toBuilder()
                .setPending(pending("rec_1", PendingStatus.PENDING_STATUS_ANSWERED, revision = 2))
                .setAnswer("另一支手機打的")
                .build(),
        )

        val cell = cells().getValue("M")

        assertEquals(MeddicState.MANUAL, cell.state)
        assertEquals("另一支手機打的", cell.items.single().answer)
    }

    @Test
    fun 另一支手機右滑確認的_這支照快照寫已確認() {
        snapshot(
            cloud("rec_1", "2026-12-10T02:00:00Z", pendingEvidence("rec_1", "M")).toBuilder()
                .setPending(
                    pending("rec_1", PendingStatus.PENDING_STATUS_ANSWERED, revision = 2).toBuilder()
                        .setAnsweredWith(PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM),
                )
                .setAnswer("預算由總部決定")
                .build(),
        )

        assertEquals(MeddicState.CONFIRMED, cells().getValue("M").state)
    }

    @Test
    fun 還沒開過會_六格都是缺口() {
        assertTrue(cells().values.all { it.state == MeddicState.GAP })
    }

    private fun evidence(recordingId: String, key: String, excerpt: String = ""): FacetEvidence {
        val builder = FacetEvidence.newBuilder()
            .setEvidenceId("ev_${recordingId}_$key")
            .setDraftId("draft_$recordingId")
            .setFacetKey(key)
            .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)
            .setPoint("重點 $key")
            .setRevision(1)
        if (excerpt.isNotEmpty()) builder.addSourceRefs(LocalSourceRef.newBuilder().setRecordingId(recordingId).setExcerpt(excerpt))
        return builder.build()
    }

    private fun pendingEvidence(recordingId: String, key: String): FacetEvidence = evidence(recordingId, key).toBuilder()
        .setStatus(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING)
        .setPendingId("pending_$recordingId")
        .build()

    private fun pending(recordingId: String, status: PendingStatus, revision: Long = 1): PendingQuestion =
        PendingQuestion.newBuilder()
            .setWorkspaceId("ws_test")
            .setPendingId("pending_$recordingId")
            .setDraftId("draft_$recordingId")
            .setStatus(status)
            .setRevision(revision)
            .build()

    private fun draft(recordingId: String, at: String, evidence: List<FacetEvidence>, dealId: String = DEAL): Draft =
        Draft.newBuilder()
            .setWorkspaceId("ws_test")
            .setDraftId("draft_$recordingId")
            .setRecordingId(recordingId)
            .setBrandId("brand_qinghe")
            .setDealId(dealId)
            .setRevision(1)
            .setOccurredAt(timestampFromEpochMillis(ms(at)))
            .addAllEvidence(evidence)
            .build()

    private fun cloud(recordingId: String, at: String, evidence: FacetEvidence): DealMeddicEvidence =
        DealMeddicEvidence.newBuilder()
            .setEvidence(evidence)
            .setRecordingId(recordingId)
            .setOccurredAt(timestampFromEpochMillis(ms(at)))
            .build()

    private fun snapshot(vararg meddic: DealMeddicEvidence) {
        vault.saveDealSnapshot(
            DealSnapshot.newBuilder()
                .setWorkspaceId("ws_test")
                .setDeal(Deal.newBuilder().setWorkspaceId("ws_test").setDealId(DEAL).setBrandId("brand_qinghe").setRevision(1))
                .addAllMeddic(meddic.toList())
                .build(),
        )
    }

    private fun ms(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private companion object {
        const val DEAL = "deal_wudian"
        const val OTHER = "deal_pos"
    }
}
