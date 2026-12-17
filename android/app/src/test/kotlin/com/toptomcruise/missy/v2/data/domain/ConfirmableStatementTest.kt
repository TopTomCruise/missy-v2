package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.data.confirmPending
import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.data.FakeCloudApi
import com.toptomcruise.missy.v2.data.FixedClock
import com.toptomcruise.missy.v2.data.draft.DraftEditor
import com.toptomcruise.missy.v2.data.testVault
import com.toptomcruise.missy.v2.facetEvidence
import com.toptomcruise.missy.v2.localSourceRef
import com.toptomcruise.missy.v2.pendingQuestion
import com.toptomcruise.missy.v2.summary
import com.toptomcruise.missy.v2.summaryPoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A：一題的可確認陳述只從契約欄位推——
 * 連到這題且有 `source_ref` 的摘要重點，或連到這題且狀態 EVIDENCE 的 MEDDIC 依據。
 * PENDING 依據、reason、問句、沒有來源的重點都不是陳述。
 */
class ConfirmableStatementTest {
    @Test
    fun `有來源依據的摘要重點優先`() {
        val draft = draft(
            points = listOf(point("預算由總部核准，但沒說是誰", PENDING, withSource = true)),
            evidence = listOf(evidence("總部就能簽，但沒說是誰", PENDING, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)),
        )
        assertEquals("預算由總部核准，但沒說是誰", ConfirmableStatement.of(draft, PENDING))
    }

    @Test
    fun `沒有來源依據的摘要重點不能當事實`() {
        val draft = draft(points = listOf(point("下週三再對一次匯入欄位", PENDING, withSource = false)))
        assertNull(ConfirmableStatement.of(draft, PENDING))
    }

    @Test
    fun `沒有來源的重點會退回有來源的 EVIDENCE 依據`() {
        val draft = draft(
            points = listOf(point("沒有依據的重點", PENDING, withSource = false)),
            evidence = listOf(evidence("會議室就能簽", PENDING, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)),
        )
        assertEquals("會議室就能簽", ConfirmableStatement.of(draft, PENDING))
    }

    @Test
    fun `PENDING 狀態的 MEDDIC 依據不是陳述`() {
        val draft = draft(evidence = listOf(evidence("量化目標待補", PENDING, FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING)))
        assertNull(ConfirmableStatement.of(draft, PENDING))
    }

    @Test
    fun `別題的摘要與依據不算這一題`() {
        val draft = draft(
            points = listOf(point("別題的重點", "pending_other", withSource = true)),
            evidence = listOf(evidence("別題的依據", "pending_other", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE)),
        )
        assertNull(ConfirmableStatement.of(draft, PENDING))
    }

    @Test
    fun `reason 與問句本身不會變成事實`() {
        val draft = draft(confirmable = false)
        assertNull(ConfirmableStatement.of(draft, PENDING))
        assertTrue(ConfirmableStatement.of(draft).isEmpty())
    }

    @Test
    fun `模型標成不可確認的問句，即使有來源也不能確認`() {
        val draft = draft(
            points = listOf(point("預算是誰核准的？", PENDING, withSource = true)),
            confirmable = false,
        )
        assertNull(ConfirmableStatement.of(draft, PENDING))
    }

    @Test
    fun `整份草稿只列出真的能確認的題目`() {
        val draft = draft(
            points = listOf(point("預算由總部核准", PENDING, withSource = true)),
            evidence = listOf(evidence("量化目標待補", "pending_quant", FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING)),
        ).toBuilder()
            .addPending(pending { pendingId = "pending_quant"; questionKey = "quant_target"; confirmable = false })
            .build()
        assertEquals(mapOf(PENDING to "預算由總部核准"), ConfirmableStatement.of(draft))
    }

    @Test
    fun `確認無誤只送得出陳述的那一題`() {
        val clock = FixedClock()
        val vault = testVault(clock)
        var counter = 0
        val editor = DraftEditor(vault, FakeCloudApi(), clock, {}) { "cm_stmt_${counter++}" }
        val draft = draft(
            points = listOf(point("預算由總部核准", PENDING, withSource = true)),
        ).toBuilder()
            .setState(com.toptomcruise.missy.v2.DraftState.DRAFT_STATE_READY)
            .addPending(pending { pendingId = "pending_quant"; questionKey = "quant_target"; confirmable = false })
            .build()
        vault.saveDraft(draft)

        val id = editor.confirmPending(PENDING)
        assertEquals("cm_stmt_0", id)
        // 連網送出：要送的事實只存在記憶體裡的這一筆，資料庫從頭到尾沒被改過。
        val action = requireNotNull(editor.onlinePendingAnswer(id!!))
        assertEquals("預算由總部核准", action.text)
        assertEquals(com.toptomcruise.missy.v2.PendingStatus.PENDING_STATUS_OPEN.name, vault.pendingRow(PENDING)!!.status)
        // 沒有可確認的陳述：不假裝補好，連動作都收不下來。
        assertNull(editor.confirmPending("pending_quant"))
        assertEquals(com.toptomcruise.missy.v2.PendingStatus.PENDING_STATUS_OPEN.name, vault.pendingRow("pending_quant")!!.status)
        assertTrue(vault.legacyWrites().isEmpty())
    }

    private fun pending(block: com.toptomcruise.missy.v2.PendingQuestionKt.Dsl.() -> Unit) = pendingQuestion {
        workspaceId = "ws_test"
        draftId = DRAFT_ID
        reason = "沒有提到是誰"
        status = com.toptomcruise.missy.v2.PendingStatus.PENDING_STATUS_OPEN
        revision = 2
        confirmable = true
        block()
    }

    private fun point(text: String, pendingId: String, withSource: Boolean) = summaryPoint {
        this.text = text
        this.pendingId = pendingId
        if (withSource) {
            sourceRef = localSourceRef {
                deviceId = "device_test"
                recordingId = "rec_test"
                startMs = 258_000
                endMs = 266_000
                excerpt = "總部這邊就能簽"
            }
        }
    }

    private fun evidence(text: String, pendingId: String, status: FacetEvidenceStatus) = facetEvidence {
        workspaceId = "ws_test"
        evidenceId = "evidence_$pendingId"
        draftId = DRAFT_ID
        facetKey = "E"
        this.status = status
        point = text
        this.pendingId = pendingId
        revision = 1
    }

    private fun draft(
        points: List<com.toptomcruise.missy.v2.SummaryPoint> = emptyList(),
        evidence: List<com.toptomcruise.missy.v2.FacetEvidence> = emptyList(),
        confirmable: Boolean = true,
    ): Draft = Draft.newBuilder()
        .setWorkspaceId("ws_test")
        .setDraftId(DRAFT_ID)
        .setRecordingId("rec_test")
        .setRevision(1)
        .setSummary(summary { points.forEach { this.points.add(it) } })
        .addAllEvidence(evidence)
        .addPending(pending { pendingId = PENDING; questionKey = "budget_owner"; this.confirmable = confirmable })
        .build()

    private companion object {
        const val DRAFT_ID = "draft_statement"
        const val PENDING = "pending_budget_owner"
    }
}
