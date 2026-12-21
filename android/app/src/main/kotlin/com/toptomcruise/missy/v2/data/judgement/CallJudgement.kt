package com.toptomcruise.missy.v2.data.judgement

/**
 * 票 #233 第一支：每通助手交來的通話只在本機留下一筆判斷結果類別與時間。
 * 雲端回的三種結果照抄契約；沒有送模型的狀況各記成明確的失敗類別，不當成私人。
 */
enum class CallJudgementOutcome {
    CONTACT,
    BUSINESS,
    PERSONAL,
    UNCERTAIN,
    FAILED,
    TIMEOUT,
    QUOTA,
    SERVER_CONFIG,
    NETWORK,
    INVALID_AUDIO,
}

data class CallJudgementRecord(
    val recordingId: String,
    val result: CallJudgementOutcome?,
    val judgedAtMs: Long?,
    val manualPrivateAtMs: Long?,
)
