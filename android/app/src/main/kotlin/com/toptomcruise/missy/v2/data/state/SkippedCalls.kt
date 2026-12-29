package com.toptomcruise.missy.v2.data.state

import com.toptomcruise.missy.v2.data.db.Vault
import com.toptomcruise.missy.v2.data.domain.Retention
import com.toptomcruise.missy.v2.data.judgement.CallJudgementOutcome
import com.toptomcruise.missy.v2.data.judgement.CallJudgementRecord
import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import java.time.Instant
import java.time.ZoneId

/** 略過清單一張卡的錄音狀態。 */
enum class SkippedAudio { KEPT, TODAY, EXPIRED }

/** 票 #477：一般略過卡照實顯示原因；缺值不猜。 */
enum class SkipReason { SHORT, MODEL_PRIVATE, UNKNOWN }

/** 票 #339：略過清單只投影來源、身分、時間、長度與錄音期限；不帶摘要或逐字稿。 */
data class SkippedCallUi(
    val recordingId: String,
    val source: CallSourceKind,
    val name: String?,
    val startedAtMs: Long,
    val durationMs: Long,
    val audioExpiresAtMs: Long,
    val audio: SkippedAudio,
    /** 使用者按了「這是業務通話」，雲端還沒回覆。 */
    val rescuing: Boolean,
    val phone: String? = null,
    val reason: SkipReason = SkipReason.UNKNOWN,
    /** 已存成聯絡人：短通話仍略過，但不能加入以後都略過。 */
    val savedContact: Boolean = false,
    /** 電話整碼或來源＋完整名稱才能成為規則。 */
    val canBeRule: Boolean = true,
)

/** 票 #350：[phone] 只在沒有名稱時帶出，給使用者分辨是哪一個；只顯示在這支手機，不寫日誌。 */
data class SkipRuleUi(
    val ruleId: String,
    val source: CallSourceKind,
    val name: String?,
    val phone: String? = null,
    val createdAtMs: Long = 0,
    /** 票 #477：同名對象只有本機看得到的稱呼。 */
    val localAlias: String? = null,
)

data class SkippedCallsUi(
    val calls: List<SkippedCallUi> = emptyList(),
    val rules: List<SkipRuleUi> = emptyList(),
    val nowMs: Long = 0,
    val online: Boolean = true,
) {
    /** 首頁「略過 N 通」只算還救得回來、非短通話、而且沒被固定略過規則隱藏的一般略過。 */
    val rescuableCount: Int get() = calls.count { it.audio != SkippedAudio.EXPIRED && it.reason != SkipReason.SHORT }
}

/** 「這是私人通話？」提示；不含號碼。 */
data class PrivateCallPromptUi(
    val draftId: String,
    val source: CallSourceKind,
    val name: String?,
    val startedAtMs: Long,
    val durationMs: Long,
    /** 已存聯絡人一律不能略過。 */
    val savedContact: Boolean,
    /** 沒有號碼也沒有名稱就不能勾「以後都略過這個人」。 */
    val canBeRule: Boolean,
)

fun privateCallPrompt(vault: Vault, draftId: String): PrivateCallPromptUi? {
    val recordingId = vault.draftRow(draftId)?.recording_id ?: return null
    val session = vault.session(recordingId) ?: return null
    val identity = vault.callIdentityFromLocalRows(recordingId)
    return PrivateCallPromptUi(
        draftId = draftId,
        source = identity.source,
        name = identity.name,
        startedAtMs = session.started_at,
        durationMs = session.duration_ms,
        savedContact = vault.isSavedContact(identity),
        canBeRule = identity.canBeRule,
    )
}

private fun skipReason(record: CallJudgementRecord?): SkipReason = when (record?.result) {
    CallJudgementOutcome.TOO_SHORT -> SkipReason.SHORT
    CallJudgementOutcome.PERSONAL -> SkipReason.MODEL_PRIVATE
    else -> SkipReason.UNKNOWN
}

/**
 * 略過清單的唯一投影。滿 30 天（逐字稿保留期）的紀錄不再列出；
 * 原音過期或已清掉的只剩紀錄。票 #477：被以後都略過規則涵蓋的舊卡（含短通話）整張不進投影。
 */
fun skippedCalls(vault: Vault, nowMs: Long, zone: ZoneId, online: Boolean): SkippedCallsUi {
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val ruleRows = vault.callSkips.rules()
    val calls = vault.callSkips.allSkipped().mapNotNull { row ->
        val session = vault.session(row.recordingId) ?: return@mapNotNull null
        if (Retention.isExpired(session.transcript_expires_at, nowMs)) return@mapNotNull null
        val identity = vault.callIdentityFromLocalRows(row.recordingId)
        if (ruleRows.any { it.matches(identity) }) return@mapNotNull null
        val audio = when {
            !vault.isCallAudioAvailable(row.recordingId, nowMs) -> SkippedAudio.EXPIRED
            Instant.ofEpochMilli(session.audio_expires_at).atZone(zone).toLocalDate() == today -> SkippedAudio.TODAY
            else -> SkippedAudio.KEPT
        }
        SkippedCallUi(
            recordingId = row.recordingId,
            source = identity.source,
            name = identity.name,
            startedAtMs = session.started_at,
            durationMs = session.duration_ms,
            audioExpiresAtMs = session.audio_expires_at,
            audio = audio,
            rescuing = row.rescueRequestedAtMs != null && audio != SkippedAudio.EXPIRED,
            phone = identity.phoneNorm.takeIf { identity.name == null },
            reason = skipReason(vault.callJudgement(row.recordingId)),
            savedContact = vault.isSavedContact(identity),
            canBeRule = identity.canBeRule,
        )
    }.sortedByDescending { it.startedAtMs }
    val rules = ruleRows.map {
        SkipRuleUi(it.ruleId, it.source, it.name, it.phoneNorm.takeIf { _ -> it.name == null }, it.createdAtMs, it.localAlias)
    }
    return SkippedCallsUi(calls, rules, nowMs, online)
}
