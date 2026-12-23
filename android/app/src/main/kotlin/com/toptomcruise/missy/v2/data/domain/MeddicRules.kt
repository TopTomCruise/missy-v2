package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.FacetEvidenceStatus
import com.toptomcruise.missy.v2.PendingAnswerKind
import com.toptomcruise.missy.v2.PendingStatus
import java.time.LocalDate

/** 一格的狀態，名稱照 V0 `BrandMeddicCellState`；順序就是合併時誰蓋過誰。 */
enum class MeddicState { CONFIRMED, EVIDENCE, MANUAL, NEEDS_REVIEW, GAP }

/** 面向的固定順序（小蛇由尾到頭、六格由左到右）。 */
val MEDDIC_KEYS: List<String> = listOf("M", "E", "D1", "D2", "I", "C")

/** 某一場在某一格的內容。[title] 是那一場的名稱（沒有就空字串），[quotes] 是客戶原話。 */
data class MeddicSource(
    val draftId: String,
    val facetKey: String,
    val state: MeddicState,
    val atMs: Long,
    val date: LocalDate,
    val title: String = "",
    /** 會議、通話或 LINE 通話；換手機沒有本機錄音時是空字串。 */
    val kindLabel: String = "",
    val statement: String = "",
    val quotes: List<String> = emptyList(),
    val answer: String = "",
)

data class MeddicCell(val key: String, val state: MeddicState, val items: List<MeddicSource>)

/** 待查答好後算哪一種（票 #412）：右滑確認＝已確認；打字或沒記錄的舊資料＝你補的。 */
fun answeredState(answeredWith: PendingAnswerKind?): MeddicState =
    if (answeredWith == PendingAnswerKind.PENDING_ANSWER_KIND_CONFIRM) MeddicState.CONFIRMED else MeddicState.MANUAL

/** 一場草稿在一個面向上的狀態：草稿頁與商機頁共用這一套判斷。 */
fun facetState(
    status: FacetEvidenceStatus,
    hasPending: Boolean,
    pendingStatus: PendingStatus?,
    note: String = "",
    answeredWith: PendingAnswerKind? = null,
): MeddicState {
    if (hasPending) {
        return when (pendingStatus) {
            PendingStatus.PENDING_STATUS_ANSWERED -> answeredState(answeredWith)
            PendingStatus.PENDING_STATUS_NOT_DISCUSSED, PendingStatus.PENDING_STATUS_NEVER_ASK_AGAIN -> MeddicState.GAP
            else -> MeddicState.NEEDS_REVIEW
        }
    }
    return when {
        note.isNotEmpty() || status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_USER -> MeddicState.MANUAL
        status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_PENDING -> MeddicState.NEEDS_REVIEW
        status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_UNSPECIFIED -> MeddicState.GAP
        status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_CONFIRMED -> MeddicState.CONFIRMED
        else -> MeddicState.EVIDENCE
    }
}

/** 六格照固定順序；每格的來源新的在上，格子狀態取最站得住的那一筆。 */
fun meddicCells(sources: List<MeddicSource>): List<MeddicCell> = MEDDIC_KEYS.map { key ->
    val items = sources.filter { it.facetKey == key && it.state != MeddicState.GAP }
        .sortedWith(compareByDescending<MeddicSource> { it.atMs }.thenBy { it.draftId })
    MeddicCell(key, items.minOfOrNull { it.state } ?: MeddicState.GAP, items)
}
