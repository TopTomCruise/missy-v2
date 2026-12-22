package com.toptomcruise.missy.v2.data.db

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.toptomcruise.missy.v2.data.judgement.CallIdentity
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import com.toptomcruise.missy.v2.data.judgement.SkipRule
import com.toptomcruise.missy.v2.data.judgement.SkippedCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow

/**
 * 票 #339：略過清單、「以後都略過」與通話本機識別。跟著帳號的 Vault 走，換帳號看不到。
 * 需要跨表一起改的動作（判斷、標私人、救回）放在 [Vault]，由它開交易。
 */
class CallSkipStore internal constructor(private val q: VaultQueries) {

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

    fun rules(): List<SkipRule> = q.selectAllSkipRules().executeAsList().map {
        SkipRule(it.rule_id, sourceOf(it.source), it.phone_norm, it.name, it.created_at)
    }

    fun rulesFlow(): Flow<*> = q.selectAllSkipRules().asFlow().mapToList(Dispatchers.IO)

    /**
     * 把這一通的對象加入以後都略過；認不出對象、或已經有規則涵蓋就不加。
     * 回傳這次新增的規則 id，給 4 秒復原一起拿掉。
     */
    internal fun addRuleFor(identity: CallIdentity, atMs: Long): String? {
        if (!identity.canBeRule || rules().any { it.matches(identity) }) return null
        val ruleId = "skip_${identity.recordingId}_$atMs"
        q.insertSkipRule(
            rule_id = ruleId,
            source = identity.source.name,
            phone_norm = identity.phoneNorm,
            name = identity.name,
            created_at = atMs,
        )
        return ruleId
    }

    fun removeRule(ruleId: String) {
        q.deleteSkipRule(ruleId)
    }

    private fun Skipped_call.toSkipped() = SkippedCall(recording_id, skipped_at, rescue_requested_at)

    private fun sourceOf(raw: String): CallSourceKind =
        CallSourceKind.entries.firstOrNull { it.name == raw } ?: CallSourceKind.UNKNOWN
}
