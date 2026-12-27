package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import com.toptomcruise.missy.v2.data.judgement.UNKNOWN_CALLER
import com.toptomcruise.missy.v2.data.state.DraftDeletePromptUi
import com.toptomcruise.missy.v2.data.state.SkipReason
import com.toptomcruise.missy.v2.data.state.SkipRuleUi
import com.toptomcruise.missy.v2.data.state.SkippedAudio
import com.toptomcruise.missy.v2.data.state.SkippedCallUi
import com.toptomcruise.missy.v2.data.state.SkippedCallsUi
import com.toptomcruise.missy.v2.designsystem.NO_BREAK_SPACE
import com.toptomcruise.missy.v2.designsystem.metaLine
import com.toptomcruise.missy.v2.designsystem.numberWithUnit
import java.util.Locale

enum class SkipIdentityKind { NAME, PHONE, UNKNOWN }

/** 票 #339：略過清單一張卡；字面已照手機時區算好，不含摘要與逐字稿。 */
data class SkippedCallView(
    val recordingId: String,
    val sourceLabel: String,
    /** 票 #477：有名稱用名稱，沒名稱但有可核實號碼用號碼，兩者都沒有才未知來電。 */
    val name: String,
    val timeLabel: String,
    val retentionLabel: String,
    val audio: SkippedAudio = SkippedAudio.KEPT,
    /** 已按「這是業務通話」、雲端還沒回覆。 */
    val rescuing: Boolean = false,
    val reason: SkipReason = SkipReason.UNKNOWN,
    val kind: SkipIdentityKind = SkipIdentityKind.NAME,
    val savedContact: Boolean = false,
    val canBeRule: Boolean = true,
) {
    val reasonLabel: String get() = skipReasonLabel(reason)
    val canAlwaysSkip: Boolean get() = canBeRule && !savedContact
}

/** 票 #477：規則列只有身分與取消鍵，不帶來源、時間、長度、原因、到期、錄音或摘要。 */
data class SkipRuleView(
    val ruleId: String,
    val label: String,
    val kind: SkipIdentityKind = SkipIdentityKind.NAME,
    val baseName: String? = null,
    val alias: String? = null,
)

data class SkippedView(
    val calls: List<SkippedCallView> = emptyList(),
    val rules: List<SkipRuleView> = emptyList(),
    val online: Boolean = true,
)

/** 票 #484：統一草稿刪除確認面板。 */
data class DraftDeletePromptView(
    val draftId: String,
    val name: String,
    val sourceLabel: String,
    val detail: String,
    val isCall: Boolean = true,
    val savedContact: Boolean = false,
    val canAlwaysSkip: Boolean = true,
    /** 只有目錄狀態會預先勾好；正式流程預設不勾。 */
    val alwaysSkip: Boolean = false,
)

internal fun callSourceLabel(source: CallSourceKind): String = when (source) {
    CallSourceKind.PHONE -> "電話"
    CallSourceKind.LINE -> "LINE 通話"
    CallSourceKind.CLOUD_PBX -> "公司電話 M+"
    CallSourceKind.GOOGLE_MEET -> "Google Meet"
    CallSourceKind.UNKNOWN -> "通話"
}

/** 票 #477：實際錄到的分秒，如「52 秒」「1 分 05 秒」「25 分 00 秒」。 */
internal fun callDurationLabel(durationMs: Long): String {
    val total = (durationMs.coerceAtLeast(0) / 1000).toInt()
    val minutes = total / 60
    val seconds = total % 60
    return if (minutes == 0) {
        numberWithUnit(seconds, "秒")
    } else {
        "${numberWithUnit(minutes, "分")}${NO_BREAK_SPACE}${String.format(Locale.TAIWAN, "%02d", seconds)}${NO_BREAK_SPACE}秒"
    }
}

internal fun skipReasonLabel(reason: SkipReason): String = when (reason) {
    SkipReason.SHORT -> "因短通話略過（${numberWithUnit(65, "秒")}以內）"
    SkipReason.MODEL_PRIVATE -> "超過 ${numberWithUnit(65, "秒")}，開頭 ${numberWithUnit(3, "分鐘")}由模型判斷是私人通話"
    SkipReason.UNKNOWN -> "沒有留下略過的原因"
}

private fun callTimeLabel(startedAtMs: Long, durationMs: Long, nowMs: Long): String =
    metaLine(listOf(T1Format.started(startedAtMs, nowMs), "通話 ${callDurationLabel(durationMs)}"))

private fun retentionLabel(call: SkippedCallUi): String {
    val day = T1Format.date(call.audioExpiresAtMs)
    return when (call.audio) {
        SkippedAudio.KEPT -> "錄音保留到 $day"
        SkippedAudio.TODAY -> "錄音保留到今天（$day）"
        SkippedAudio.EXPIRED -> "錄音已到期（$day）"
    }
}

/** 票 #350／#477：有名稱只顯示名稱；沒名稱顯示電話號碼；都沒有才未知來電（不附時間）。 */
private fun ruleLabel(rule: SkipRuleUi): String = when {
    rule.name != null -> rule.localAlias?.let { "${rule.name}（$it）" } ?: rule.name
    rule.phone != null -> rule.phone
    else -> UNKNOWN_CALLER
}

private fun ruleKind(rule: SkipRuleUi): SkipIdentityKind = when {
    rule.name != null -> SkipIdentityKind.NAME
    rule.phone != null -> SkipIdentityKind.PHONE
    else -> SkipIdentityKind.UNKNOWN
}

private fun callIdentity(call: SkippedCallUi): String = call.name ?: call.phone ?: UNKNOWN_CALLER

private fun callKind(call: SkippedCallUi): SkipIdentityKind = when {
    call.name != null -> SkipIdentityKind.NAME
    call.phone != null -> SkipIdentityKind.PHONE
    else -> SkipIdentityKind.UNKNOWN
}

internal fun SkippedCallsUi.toView(): SkippedView = SkippedView(
    calls = calls.map {
        SkippedCallView(
            recordingId = it.recordingId,
            sourceLabel = callSourceLabel(it.source),
            name = callIdentity(it),
            timeLabel = callTimeLabel(it.startedAtMs, it.durationMs, nowMs),
            retentionLabel = retentionLabel(it),
            audio = it.audio,
            rescuing = it.rescuing,
            reason = it.reason,
            kind = callKind(it),
            savedContact = it.savedContact,
            canBeRule = it.canBeRule,
        )
    },
    rules = rules.map {
        SkipRuleView(
            ruleId = it.ruleId,
            label = ruleLabel(it),
            kind = ruleKind(it),
            baseName = it.name,
            alias = it.localAlias,
        )
    },
    online = online,
)

internal fun DraftDeletePromptUi.toView(nowMs: Long): DraftDeletePromptView = DraftDeletePromptView(
    draftId = draftId,
    name = name ?: UNKNOWN_CALLER,
    sourceLabel = callSourceLabel(source),
    detail = metaLine(listOf(callSourceLabel(source), callTimeLabel(startedAtMs, durationMs, nowMs))),
    isCall = isCall,
    savedContact = savedContact,
    canAlwaysSkip = canAlwaysSkip,
)

/** 刪除草稿後的快訊；勾了以後都略過就帶上對象。 */
internal fun draftDeletedMessage(prompt: DraftDeletePromptView?, alwaysSkip: Boolean): String = when {
    !alwaysSkip || prompt == null || !prompt.canAlwaysSkip -> "已刪除草稿"
    prompt.name == UNKNOWN_CALLER -> "已刪除草稿，以後都略過這個對象"
    else -> "已刪除草稿，以後都略過${prompt.name}"
}
