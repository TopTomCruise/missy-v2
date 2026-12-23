package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.PendingStatus
import net.jqwik.api.Arbitraries
import net.jqwik.api.Arbitrary
import net.jqwik.api.Combinators
import net.jqwik.api.ForAll
import net.jqwik.api.Property
import net.jqwik.api.Provide
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import com.toptomcruise.missy.v2.PendingAnswerKind

/** 票 #411：同一個商機每一場的 MEDDIC 合成六格。狀況照票上的表寫死，通則用固定種子轟炸。 */
class MeddicRulesTest {
    private val documented = setOf(MeddicState.CONFIRMED, MeddicState.EVIDENCE, MeddicState.MANUAL)

    private fun source(draft: String, key: String, state: MeddicState, at: Long = 0) = MeddicSource(
        draftId = draft,
        facetKey = key,
        state = state,
        atMs = at,
        date = LocalDate.parse("2026-12-10"),
    )

    private fun cell(sources: List<MeddicSource>, key: String) = meddicCells(sources).first { it.key == key }

    @Test
    fun `還沒開過會_六格都是缺口`() {
        val cells = meddicCells(emptyList())

        assertEquals(listOf("M", "E", "D1", "D2", "I", "C"), cells.map { it.key })
        assertTrue(cells.all { it.state == MeddicState.GAP && it.items.isEmpty() })
    }

    @Test
    fun `一場有原話另一場還待查_算有依據_不因後面那場退回`() {
        val cells = listOf(source("d1", "E", MeddicState.EVIDENCE, at = 1), source("d2", "E", MeddicState.NEEDS_REVIEW, at = 2))

        assertEquals(MeddicState.EVIDENCE, cell(cells, "E").state)
        // 新的在前。
        assertEquals(listOf("d2", "d1"), cell(cells, "E").items.map { it.draftId })
    }

    @Test
    fun `右滑確認答的待查是已確認_打字答的是你補的_沒記錄的舊資料照舊當你補的`() {
        fun answered(with: PendingAnswerKind?) = facetState(
            FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING,
            hasPending = true,
            pendingStatus = PendingStatus.PENDING_STATUS_ANSWERED,
            answeredWith = with,
        )

        assertEquals(MeddicState.CONFIRMED, answered(PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM))
        assertEquals(MeddicState.MANUAL, answered(PendingAnswerKind.PENDING_ANSWER_KIND_TEXT))
        assertEquals(MeddicState.MANUAL, answered(PendingAnswerKind.PENDING_ANSWER_KIND_UNSPECIFIED))
        assertEquals(MeddicState.MANUAL, answered(null))
    }

    @Test
    fun `有原話蓋過你補的_你補的蓋過待確認_缺口不算來源`() {
        assertEquals(
            MeddicState.EVIDENCE,
            cell(listOf(source("d1", "M", MeddicState.MANUAL), source("d2", "M", MeddicState.EVIDENCE)), "M").state,
        )
        assertEquals(
            MeddicState.MANUAL,
            cell(listOf(source("d1", "M", MeddicState.NEEDS_REVIEW), source("d2", "M", MeddicState.MANUAL)), "M").state,
        )
        val gap = cell(listOf(source("d1", "M", MeddicState.GAP)), "M")
        assertEquals(MeddicState.GAP to 0, gap.state to gap.items.size)
    }

    @Test
    fun `每一場的狀態照草稿頁同一套判斷`() {
        val evidence = FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE
        val pending = FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING

        assertEquals(MeddicState.EVIDENCE, facetState(evidence, hasPending = false, pendingStatus = null))
        assertEquals(MeddicState.CONFIRMED, facetState(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED, false, null))
        assertEquals(MeddicState.MANUAL, facetState(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_USER, false, null))
        assertEquals(MeddicState.GAP, facetState(FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED, false, null))
        assertEquals(MeddicState.NEEDS_REVIEW, facetState(pending, true, PendingStatus.PENDING_STATUS_OPEN))
        // 找不到那一題也當待查。
        assertEquals(MeddicState.NEEDS_REVIEW, facetState(pending, true, null))
        assertEquals(MeddicState.MANUAL, facetState(pending, true, PendingStatus.PENDING_STATUS_ANSWERED))
        // 只是結束這一題，沒有多出依據。
        assertEquals(MeddicState.GAP, facetState(pending, true, PendingStatus.PENDING_STATUS_NOT_DISCUSSED))
        assertEquals(MeddicState.GAP, facetState(pending, true, PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN))
    }

    @Provide
    fun meetings(): Arbitrary<List<MeddicSource>> = Combinators.combine(
        Arbitraries.integers().between(1, 6),
        Arbitraries.of("M", "E", "D1", "D2", "I", "C"),
        Arbitraries.of(MeddicState.entries),
        Arbitraries.longs().between(0, 5),
    ).`as` { draft, key, state, at -> source("d$draft", key, state, at) }.list().ofMaxSize(20)

    @Property(seed = "411001", tries = 500)
    fun `多加一場_有依據的格子不會變少`(@ForAll("meetings") before: List<MeddicSource>, @ForAll("meetings") extra: List<MeddicSource>) {
        fun covered(sources: List<MeddicSource>) = meddicCells(sources).filter { it.state in documented }.map { it.key }.toSet()

        assertTrue(covered(before + extra).containsAll(covered(before)))
    }

    @Property(seed = "411002", tries = 500)
    fun `六格順序與草稿順序無關`(@ForAll("meetings") sources: List<MeddicSource>, @ForAll pick: Long) {
        val shuffled = sources.shuffled(kotlin.random.Random(pick))

        assertEquals(
            meddicCells(sources).map { Triple(it.key, it.state, it.items.map { item -> item.draftId to item.atMs }) },
            meddicCells(shuffled).map { Triple(it.key, it.state, it.items.map { item -> item.draftId to item.atMs }) },
        )
    }
}
