package com.toptomcruise.missy.v2.data.judgement

/**
 * 票 #339：模型判成私人的通話要怎麼辦。兩種模式共用同一段判斷；不做設定畫面，只改 [CURRENT]（Tom 定：一開始就略過）。
 * 使用者自己選的「以後都略過」與「這是私人通話」不受這個常數影響。
 */
enum class CallSkipMode {
    /** 略過：不上傳、不產逐字稿與草稿，首頁最下面列出來。 */
    SKIP,

    /** 只標記：照常整理，草稿上寫「可能是私人」。 */
    MARK_ONLY,
    ;

    companion object {
        val CURRENT: CallSkipMode = SKIP
    }
}

/** 「以後都略過」的「同一來源」：電話來電與去電算同一個來源。 */
enum class CallSourceKind {
    PHONE,
    LINE,
    CLOUD_PBX,
    GOOGLE_MEET,
    UNKNOWN,
}

/** 一通交來的通話在本機的識別；號碼與名稱只存在這支手機。 */
data class CallIdentity(
    val recordingId: String,
    val source: CallSourceKind,
    val phoneNorm: String?,
    val name: String?,
    /** 電話的來電／去電；救回手動標私人的通話時把本機標籤補回去。 */
    val direction: String? = null,
) {
    /**
     * 沒有號碼也沒有名稱就認不出「這個人」，不能勾以後都略過。
     * 公司電話與 Meet 的名稱是沒核實過的通知原文（票 #351），只拿來顯示，也不能勾。
     */
    val canBeRule: Boolean
        get() = source != CallSourceKind.CLOUD_PBX && source != CallSourceKind.GOOGLE_MEET &&
            (phoneNorm != null || name != null)
}

/** 名單只顯示稱呼；有名稱、電話號碼，兩者都沒有才是未知來電（不附時間）。 */
const val UNKNOWN_CALLER = "未知來電"

const val SKIP_RULE_UNDO_PREFIX = "skip-rule:"

data class SkipRule(
    val ruleId: String,
    val source: CallSourceKind,
    val phoneNorm: String?,
    val name: String?,
    val createdAtMs: Long,
    /** 票 #477：同名規則只有這支手機看得到的稱呼；比對仍用 [name]。 */
    val localAlias: String? = null,
) {
    val displayLabel: String
        get() = when {
            name != null -> localAlias?.let { "$name（$it）" } ?: name
            phoneNorm != null -> phoneNorm
            else -> UNKNOWN_CALLER
        }

    /** 有號碼的規則只認整碼（同名不同人不略過）；沒號碼的認同一來源＋完整名稱。 */
    fun matches(identity: CallIdentity): Boolean =
        if (phoneNorm != null) {
            identity.phoneNorm == phoneNorm
        } else {
            name != null && identity.source == source && identity.name == name
        }

    fun sameKey(other: SkipRule): Boolean =
        if (phoneNorm != null) phoneNorm == other.phoneNorm else name != null && source == other.source && name == other.name
}

data class SkipRuleChange(val ruleId: String, val label: String, val token: String)

sealed interface SkipRuleAddResult {
    data class Added(val change: SkipRuleChange) : SkipRuleAddResult
    data class Already(val label: String) : SkipRuleAddResult
    data class LabelTaken(val label: String) : SkipRuleAddResult
    data object Ineligible : SkipRuleAddResult
}

data class SkippedCall(
    val recordingId: String,
    val skippedAtMs: Long,
    /** 使用者按過「這是業務通話」、還沒等到雲端回覆。 */
    val rescueRequestedAtMs: Long?,
)
