package com.toptomcruise.missy.v2.ui

import com.toptomcruise.missy.v2.data.judgement.CallSourceKind
import com.toptomcruise.missy.v2.data.state.PrivateCallPromptUi
import com.toptomcruise.missy.v2.data.state.SkipRuleUi
import com.toptomcruise.missy.v2.data.state.SkippedAudio
import com.toptomcruise.missy.v2.data.state.SkippedCallUi
import com.toptomcruise.missy.v2.data.state.SkippedCallsUi

/** 票 #339：略過清單一張卡；字面已照手機時區算好，不含號碼與通話內容。 */
data class SkippedCallView(
    val recordingId: String,
    val sourceLabel: String,
    val name: String,
    val timeLabel: String,
    val retentionLabel: String,
    val audio: SkippedAudio = SkippedAudio.KEPT,
    /** 已按「這是業務通話」、雲端還沒回覆。 */
    val rescuing: Boolean = false,
)

data class SkipRuleView(val ruleId: String, val sourceLabel: String, val name: String)

data class SkippedView(
    val calls: List<SkippedCallView> = emptyList(),
    val rules: List<SkipRuleView> = emptyList(),
    val online: Boolean = true,
)

/** 「這是私人通話？」提示。 */
data class PrivatePromptView(
    val draftId: String,
    val name: String,
    val sourceLabel: String,
    val detail: String,
    val savedContact: Boolean = false,
    val canBeRule: Boolean = true,
    /** 只有目錄狀態會預先勾好。 */
    val alwaysSkip: Boolean = false,
)

private const val UNKNOWN_CALLER = "未知來電"

internal fun callSourceLabel(source: CallSourceKind): String = when (source) {
    CallSourceKind.PHONE -> "電話"
    CallSourceKind.LINE -> "LINE 通話"
    CallSourceKind.CLOUD_PBX -> "公司電話 M+"
    CallSourceKind.GOOGLE_MEET -> "Google Meet"
    CallSourceKind.UNKNOWN -> "通話"
}

/** 「今天 15:42・12 分鐘」；不到一分鐘寫 1 分鐘。 */
private fun callTimeLabel(startedAtMs: Long, durationMs: Long, nowMs: Long): String =
    "${T1Format.started(startedAtMs, nowMs)}・${T1Format.durationShort(durationMs.coerceAtLeast(60_000))}"

private fun retentionLabel(call: SkippedCallUi): String {
    val day = T1Format.date(call.audioExpiresAtMs)
    return when (call.audio) {
        SkippedAudio.KEPT -> "錄音保留到 $day"
        SkippedAudio.TODAY -> "錄音保留到今天（$day）"
        SkippedAudio.EXPIRED -> "錄音已到期（$day）"
    }
}

/** 票 #350：有名稱寫名稱；沒名稱寫號碼；都沒有才寫未知來電，加上加入時間分辨。 */
private fun ruleName(rule: SkipRuleUi, nowMs: Long): String =
    rule.name ?: rule.phone ?: "$UNKNOWN_CALLER（${T1Format.started(rule.createdAtMs, nowMs)}）"

internal fun SkippedCallsUi.toView(): SkippedView = SkippedView(
    calls = calls.map {
        SkippedCallView(
            recordingId = it.recordingId,
            sourceLabel = callSourceLabel(it.source),
            name = it.name ?: UNKNOWN_CALLER,
            timeLabel = callTimeLabel(it.startedAtMs, it.durationMs, nowMs),
            retentionLabel = retentionLabel(it),
            audio = it.audio,
            rescuing = it.rescuing,
        )
    },
    rules = rules.map { SkipRuleView(it.ruleId, callSourceLabel(it.source), ruleName(it, nowMs)) },
    online = online,
)

internal fun PrivateCallPromptUi.toView(nowMs: Long): PrivatePromptView = PrivatePromptView(
    draftId = draftId,
    name = name ?: UNKNOWN_CALLER,
    sourceLabel = callSourceLabel(source),
    detail = "${callSourceLabel(source)}・${callTimeLabel(startedAtMs, durationMs, nowMs)}",
    savedContact = savedContact,
    canBeRule = canBeRule,
)

/** 標成私人後的快訊；勾了以後都略過就帶上對象。 */
internal fun privateMarkedMessage(prompt: PrivatePromptView?, alwaysSkip: Boolean): String = when {
    !alwaysSkip -> "已標成私人通話"
    prompt == null || prompt.name == UNKNOWN_CALLER -> "已標成私人，以後都略過這個人"
    else -> "已標成私人，以後都略過${prompt.name}"
}
