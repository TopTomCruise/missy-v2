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
    /** 票 #339：符合「以後都略過」，沒問模型。 */
    SKIP_RULE,
    /** 票 #339：使用者按「這是業務通話」救回，之後不再判斷。 */
    RESCUED,
    /** 票 #385：實際錄到 [SHORT_CALL_MAX_MS] 以內，沒問模型就略過。 */
    TOO_SHORT,
}

/** 票 #385：實際錄到這麼長（含）以內的通話不進整理，已存聯絡人也一樣。 */
const val SHORT_CALL_MAX_MS = 65_000L

data class CallJudgementRecord(
    val recordingId: String,
    val result: CallJudgementOutcome?,
    val judgedAtMs: Long?,
    val manualPrivateAtMs: Long?,
)
