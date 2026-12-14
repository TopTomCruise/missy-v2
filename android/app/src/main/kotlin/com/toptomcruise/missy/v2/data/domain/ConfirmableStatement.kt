package com.toptomcruise.missy.v2.data.domain

import com.toptomcruise.missy.v2.Draft
import com.toptomcruise.missy.v2.FacetEvidenceStatus

/**
 * A：一題「可確認的陳述」——使用者看得見、可以按「確認無誤」的那一句。
 *
 * 只用契約欄位判斷，不看字面：
 * 1. 先取連到這題、且帶 `source_ref`（有來源依據）的摘要重點；
 * 2. 沒有就取連到這題、狀態為 `EVIDENCE` 的 MEDDIC 依據。
 *
 * 狀態 `PENDING` 的依據（例：「量化目標待補」）、待查的 `reason`、問句本身都不是陳述，
 * 因此沒有可確認的陳述時回 null；畫面不自己從字面推。
 */
object ConfirmableStatement {
    fun of(draft: Draft, pendingId: String): String? {
        if (pendingId.isEmpty()) return null
        // 只有模型標成「完整陳述」的題目才能確認；舊草稿預設 false，只能補答。
        if (draft.pendingList.none { it.pendingId == pendingId && it.confirmable }) return null
        val point = draft.summary.pointsList.firstOrNull { it.pendingId == pendingId && it.hasSourceRef() && it.text.isNotBlank() }
        if (point != null) return point.text
        val evidence = draft.evidenceList.firstOrNull {
            it.pendingId == pendingId && it.status == FacetEvidenceStatus.FACET_EVIDENCE_STATUS_EVIDENCE && it.point.isNotBlank()
        }
        return evidence?.point
    }

    /** 每一題的可確認陳述；沒有陳述的題目不會出現在這張表（查不到就是 null）。 */
    fun of(draft: Draft): Map<String, String> {
        val statements = LinkedHashMap<String, String>()
        for (pending in draft.pendingList) {
            val statement = of(draft, pending.pendingId) ?: continue
            statements[pending.pendingId] = statement
        }
        return statements
    }
}
