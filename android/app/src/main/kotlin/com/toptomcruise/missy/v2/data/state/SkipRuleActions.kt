package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.bumpRevision
import com.toptomcruise.missy.v2.data.judgement.SkipRuleAddResult
import com.toptomcruise.missy.v2.data.judgement.SkipRuleChange
import com.toptomcruise.missy.v2.designsystem.MissySnackbarTiming

/** 票 #477：從略過卡直接設定以後都略過的結果；全部只在本機完成，不救回、不上傳。 */
sealed interface SkipRuleAddOutcome {
    data class Added(val ruleId: String, val label: String, val token: String) : SkipRuleAddOutcome
    data class Already(val label: String) : SkipRuleAddOutcome
    data class LabelTaken(val label: String) : SkipRuleAddOutcome
    data object Ineligible : SkipRuleAddOutcome
}

/**
 * 票 #477：未到期或只剩紀錄的合格對象都能直接設定；已存聯絡人、不能核實身分的來源不收。
 * 寫入只動本機 skip_rule，不動略過紀錄、錄音、判斷或草稿，也不觸發上傳。
 */
internal fun MissyRepository.addSkipRuleFromSkippedCall(recordingId: String, alias: String = ""): SkipRuleAddOutcome {
    if (vault.callSkips.skipped(recordingId) == null) return SkipRuleAddOutcome.Ineligible
    val identity = vault.callIdentityFromLocalRows(recordingId)
    if (!identity.canBeRule || vault.isSavedContact(identity)) return SkipRuleAddOutcome.Ineligible
    val now = clock.nowMs()
    val expiresAt = now + MissySnackbarTiming.UNDOABLE_MILLIS
    return when (val result = vault.callSkips.addRuleFromSkipped(identity, now, expiresAt, alias)) {
        is SkipRuleAddResult.Added -> {
            homeRevision.bumpRevision()
            SkipRuleAddOutcome.Added(result.change.ruleId, result.change.label, result.change.token)
        }
        is SkipRuleAddResult.Already -> SkipRuleAddOutcome.Already(result.label)
        is SkipRuleAddResult.LabelTaken -> SkipRuleAddOutcome.LabelTaken(result.label)
        SkipRuleAddResult.Ineligible -> SkipRuleAddOutcome.Ineligible
    }
}

/** 票 #477：取消前由畫面再確認；4 秒內可用回傳 token 把規則原樣放回。 */
internal fun MissyRepository.cancelSkipRule(ruleId: String): SkipRuleChange? {
    val now = clock.nowMs()
    val change = vault.callSkips.cancelRule(ruleId, now, now + MissySnackbarTiming.UNDOABLE_MILLIS) ?: return null
    homeRevision.bumpRevision()
    return change
}

internal fun MissyRepository.undoSkipRule(token: String): Boolean {
    val restored = vault.callSkips.undo(token, clock.nowMs())
    homeRevision.bumpRevision()
    return restored
}
