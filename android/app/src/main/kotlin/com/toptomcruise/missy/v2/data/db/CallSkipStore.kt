package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.toptomcruise.missy.v2.data.judgement.CallIdentity
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import com.toptomcruise.missy.v2.data.judgement.SKIP_RULE_UNDO_PREFIX
import com.toptomcruise.missy.v2.data.judgement.SkipRule
import com.toptomcruise.missy.v2.data.judgement.SkipRuleAddResult
import com.toptomcruise.missy.v2.data.judgement.SkipRuleChange
import com.toptomcruise.missy.v2.data.judgement.SkippedCall
import com.toptomcruise.missy.v2.data.judgement.UNKNOWN_CALLER
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow

/**
 * 票 #339：略過清單、「以後都略過」與通話本機識別。跟著帳號的 Vault 走，換帳號看不到。
 * 票 #477：直接從略過卡設定、取消前後 4 秒復原、同名只留本機稱呼。號碼與稱呼只在手機上。
 * 需要跨表一起改的動作（判斷、標私人、救回）放在 [Vault]，由它開交易。
 */
class CallSkipStore internal constructor(private val q: VaultQueries) {

    private data class SkipUndo(
        val expiresAtMs: Long,
        val addedRuleId: String? = null,
        val removedRule: SkipRule? = null,
    )

    private val undoLock = Any()
    private val undos = LinkedHashMap<String, SkipUndo>()
    private var undoSeq = 0L

    private fun purgeUndos(nowMs: Long) {
        synchronized(undoLock) {
            val iterator = undos.entries.iterator()
            while (iterator.hasNext()) {
                if (nowMs > iterator.next().value.expiresAtMs) iterator.remove()
            }
        }
    }

    fun identity(recordingId: String): CallIdentity? =
        q.selectCallIdentity(recordingId).executeAsOneOrNull()?.let {
            CallIdentity(it.recording_id, sourceOf(it.source), it.phone_norm, it.name, it.direction)
        }

    /** 同一通只寫第一次：重送不覆寫。 */
    fun saveIdentityIfAbsent(identity: CallIdentity) {
        q.insertCallIdentityIfAbsent(
            recording_id = identity.recordingId,
            source = identity.source.name,
            phone_norm = identity.phoneNorm,
            name = identity.name,
            direction = identity.direction,
        )
    }

    internal fun deleteIdentity(recordingId: String) {
        q.deleteCallIdentity(recordingId)
    }

    fun skipped(recordingId: String): SkippedCall? =
        q.selectSkippedCall(recordingId).executeAsOneOrNull()?.toSkipped()

    fun allSkipped(): List<SkippedCall> = q.selectAllSkippedCalls().executeAsList().map { it.toSkipped() }

    fun skippedFlow(): Flow<*> = q.selectAllSkippedCalls().asFlow().mapToList(Dispatchers.IO)

    /** 略過中而且沒有人要救回：處理流程一段都不送。 */
    fun isHeld(recordingId: String): Boolean =
        skipped(recordingId)?.let { it.rescueRequestedAtMs == null } == true

    fun isRescuing(recordingId: String): Boolean = skipped(recordingId)?.rescueRequestedAtMs != null

    internal fun skip(recordingId: String, atMs: Long) {
        q.insertSkippedCallIfAbsent(recordingId, atMs)
    }

    internal fun requestRescue(recordingId: String, atMs: Long) {
        q.requestSkippedCallRescue(rescue_requested_at = atMs, recording_id = recordingId)
    }

    /** 到期救不回來：回到一般的略過紀錄。 */
    fun cancelRescue(recordingId: String) {
        q.cancelSkippedCallRescue(recordingId)
    }

    /** 雲端回覆了，或復原「標成私人」：這一通離開略過清單。 */
    fun remove(recordingId: String) {
        q.deleteSkippedCall(recordingId)
    }

    fun rules(): List<SkipRule> {
        val rows = q.selectAllSkipRules().executeAsList().map {
            SkipRule(it.rule_id, sourceOf(it.source), it.phone_norm, it.name, it.created_at, it.local_alias)
        }
        // 舊版／草稿標私人留下的同名規則沒有本機稱呼：依建立順序補上 2、3…，只存在手機，重排也不變。
        val used = HashSet<String>()
        val aliases = HashMap<String, String>()
        rows.sortedWith(compareBy<SkipRule>({ it.createdAtMs }, { it.ruleId })).forEach { rule ->
            val name = rule.name
            if (name == null) {
                used += rule.displayLabel
                return@forEach
            }
            var alias = rule.localAlias
            var label = rule.displayLabel
            if (label in used) {
                var n = 2
                var candidate = alias?.let { "$it $n" } ?: "$n"
                while ("$name（$candidate）" in used) {
                    n++
                    candidate = alias?.let { "$it $n" } ?: "$n"
                }
                alias = candidate
                label = "$name（$alias）"
                aliases[rule.ruleId] = alias
            }
            used += label
        }
        aliases.forEach { (ruleId, alias) -> q.updateSkipRuleAlias(local_alias = alias, rule_id = ruleId) }
        if (aliases.isEmpty()) return rows
        return rows.map { rule -> aliases[rule.ruleId]?.let { rule.copy(localAlias = it) } ?: rule }
    }

    fun rulesFlow(): Flow<*> = q.selectAllSkipRules().asFlow().mapToList(Dispatchers.IO)

    /**
     * 把這一通的對象加入以後都略過；認不出對象、或已經有規則涵蓋就不加。
     * 回傳這次新增的規則 id，給 4 秒復原一起拿掉。
     */
    internal fun addRuleFor(identity: CallIdentity, atMs: Long, localAlias: String? = null): String? {
        val existing = rules()
        if (!identity.canBeRule || existing.any { it.matches(identity) }) return null
        val name = identity.name
        var alias = localAlias?.trim()?.takeIf { it.isNotEmpty() }
        if (name != null) {
            val label = alias?.let { "$name（$it）" } ?: name
            if (existing.any { it.displayLabel == label }) {
                var n = 2
                var candidate = alias?.let { "$it $n" } ?: "$n"
                while (existing.any { it.displayLabel == "$name（$candidate）" }) {
                    n++
                    candidate = alias?.let { "$it $n" } ?: "$n"
                }
                alias = candidate
            }
        }
        val ruleId = "skip_${identity.recordingId}_$atMs"
        q.insertSkipRule(
            rule_id = ruleId,
            source = identity.source.name,
            phone_norm = identity.phoneNorm,
            name = name,
            created_at = atMs,
            local_alias = if (name != null) alias else null,
        )
        return ruleId
    }

    /**
     * 票 #477：從略過卡直接設定（只在本機，不救回、不上傳、不等雲端）。同一對象已有規則不新增；
     * 同名對象用只有本機看得到的稱呼分辨；回傳的 token 可在 4 秒內撤掉這次新增的規則。
     */
    internal fun addRuleFromSkipped(
        identity: CallIdentity,
        atMs: Long,
        expiresAtMs: Long,
        localAlias: String? = null,
    ): SkipRuleAddResult {
        if (!identity.canBeRule) return SkipRuleAddResult.Ineligible
        purgeUndos(atMs)
        val alias = localAlias?.trim()?.takeIf { it.isNotEmpty() }
        val label = if (identity.name != null) alias?.let { "${identity.name}（$it）" } ?: identity.name!! else identity.phoneNorm ?: UNKNOWN_CALLER
        val outcome = q.transactionWithResult {
            val existing = rules()
            existing.firstOrNull { it.matches(identity) }?.let { return@transactionWithResult SkipRuleAddResult.Already(it.displayLabel) }
            if (existing.any { it.displayLabel == label }) return@transactionWithResult SkipRuleAddResult.LabelTaken(label)
            val ruleId = "skip_${identity.recordingId}_$atMs"
            q.insertSkipRule(
                rule_id = ruleId,
                source = identity.source.name,
                phone_norm = identity.phoneNorm,
                name = identity.name,
                created_at = atMs,
                local_alias = if (identity.name != null) alias else null,
            )
            SkipRuleAddResult.Added(SkipRuleChange(ruleId, label, ""))
        }
        if (outcome !is SkipRuleAddResult.Added) return outcome
        val token = synchronized(undoLock) {
            val next = SKIP_RULE_UNDO_PREFIX + "${++undoSeq}_${identity.recordingId}"
            undos[next] = SkipUndo(expiresAtMs, addedRuleId = outcome.change.ruleId)
            next
        }
        return SkipRuleAddResult.Added(outcome.change.copy(token = token))
    }

    /** 票 #477：取消規則先由畫面確認；4 秒內可把規則原樣放回，只動選中的那一條。 */
    internal fun cancelRule(ruleId: String, atMs: Long, expiresAtMs: Long): SkipRuleChange? {
        purgeUndos(atMs)
        val removed: SkipRule = q.transactionWithResult<SkipRule?> {
            val rule = rules().firstOrNull { it.ruleId == ruleId } ?: return@transactionWithResult null
            q.deleteSkipRule(ruleId)
            rule
        } ?: return null
        val token = synchronized(undoLock) {
            val next = SKIP_RULE_UNDO_PREFIX + "${++undoSeq}_$ruleId"
            undos[next] = SkipUndo(expiresAtMs, removedRule = removed)
            next
        }
        return SkipRuleChange(removed.ruleId, removed.displayLabel, token)
    }

    /** 票 #477：4 秒內撤掉新增的規則，或把取消的規則放回原樣；超過 4 秒或已用過回 false。 */
    internal fun undo(token: String, nowMs: Long): Boolean {
        val entry = synchronized(undoLock) {
            purgeUndosLocked(nowMs)
            undos.remove(token)
        } ?: return false
        if (nowMs > entry.expiresAtMs) return false
        q.transaction {
            entry.addedRuleId?.let { q.deleteSkipRule(it) }
            entry.removedRule?.let { rule ->
                if (rules().none { it.ruleId == rule.ruleId || it.sameKey(rule) }) {
                    q.insertSkipRule(
                        rule_id = rule.ruleId,
                        source = rule.source.name,
                        phone_norm = rule.phoneNorm,
                        name = rule.name,
                        created_at = rule.createdAtMs,
                        local_alias = rule.localAlias,
                    )
                }
            }
        }
        return true
    }

    private fun purgeUndosLocked(nowMs: Long) {
        val iterator = undos.entries.iterator()
        while (iterator.hasNext()) {
            if (nowMs > iterator.next().value.expiresAtMs) iterator.remove()
        }
    }

    fun removeRule(ruleId: String) {
        q.deleteSkipRule(ruleId)
    }

    private fun Skipped_call.toSkipped() = SkippedCall(recording_id, skipped_at, rescue_requested_at)

    private fun sourceOf(raw: String): CallSourceKind =
        CallSourceKind.entries.firstOrNull { it.name == raw } ?: CallSourceKind.UNKNOWN
}
